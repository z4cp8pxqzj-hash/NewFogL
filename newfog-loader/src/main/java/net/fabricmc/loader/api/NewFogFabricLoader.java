package net.fabricmc.loader.api;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * NewFogFabricLoader - FabricLoader 接口的进程内实现
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 承载游戏目录、配置目录、模组容器与入口点这些真实状态
 *   · 由 GameBootstrap / ModDiscovery 在模组入口之前注入数据
 *
 * 不负责：
 *   · 模组发现（由 ModDiscovery 负责）
 *   · 启动生命周期（由 GameBootstrap 负责）
 *
 * 说明：
 *   · 放在 net.fabricmc.loader.api 包内，保证与接口一起由同一个
 *     父加载器提供，模组侧不会看到第二份实现
 *   · 单例只在这里创建一次
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class NewFogFabricLoader implements FabricLoader {

    /** 进程内唯一实现 */
    static final NewFogFabricLoader INSTANCE = new NewFogFabricLoader();

    /** modId → 模组容器，注入后只读 */
    private final Map<String, ModContainer> mods = new LinkedHashMap<>();

    /** 已登记的入口点，初始化前写入，初始化期读取 */
    private final List<RegisteredEntrypoint> entrypoints =
            new CopyOnWriteArrayList<>();

    private Path gameDir = Path.of(".");
    private final EnvType envType = EnvType.CLIENT;

    /** 已解析到的游戏实例；游戏构造完成后才有值 */
    private volatile Object gameInstance;

    /** 共享对象表，进程内有效 */
    private final ObjectShare objectShare = new SimpleObjectShare();

    /** 名字空间映射查询器；未安装时按"运行时即官方名"处理类名 */
    private volatile MappingResolver mappingResolver = new IdentityMappingResolver();

    private NewFogFabricLoader() {
    }

    @Override
    public Path getGameDir() {
        // 必须是绝对路径：模组会把 config、资源路径拼在它下面，
        // 返回 CWD 会让所有实例共用同一份配置
        return gameDir.toAbsolutePath().normalize();
    }

    @Override
    public File getGameDirAsFile() {
        return getGameDir().toFile();
    }

    @Override
    public File getGameDirectory() {
        return getGameDir().toFile();
    }

    @Override
    public File getConfigDirectory() {
        return getConfigDir().toFile();
    }

    @Override
    public String getRawGameVersion() {
        // 沙盒计划只跑一个游戏版本，运行时版本在部署阶段已确定
        return "1.20.1";
    }

    @Override
    public String[] getLaunchArguments(boolean hideRealArgs) {
        // 沙盒路径不保存原始启动参数；返回空数组是明确的"没有"
        return new String[0];
    }

    @Override
    public ObjectShare getObjectShare() {
        return objectShare;
    }

    @Override
    public MappingResolver getMappingResolver() {
        return mappingResolver;
    }

    @Override
    public void newfoglRegisterMappingResolver(MappingResolver resolver) {
        if (resolver != null) {
            mappingResolver = resolver;
        }
    }

    @Override
    public <T> void invokeEntrypoints(String key, Class<T> entrypointClass,
                                      Consumer<? super T> consumer) {
        if (consumer == null) {
            return;
        }
        for (T entrypoint : getEntrypoints(key, entrypointClass)) {
            consumer.accept(entrypoint);
        }
    }

    @Override
    public Path getConfigDir() {
        Path config = getGameDir().resolve("config");
        // 模组经常直接往 config 里写文件，先确保目录存在；
        // 创建失败不阻断，交给模组自己的写入异常暴露
        try {
            Files.createDirectories(config);
        } catch (IOException ignored) {
            // 只读磁盘等场景由调用方处理
        }
        return config;
    }

    @Override
    public EnvType getEnvironmentType() {
        return envType;
    }

    @Override
    public boolean isDevelopmentEnvironment() {
        return false;
    }

    @Override
    public boolean isModLoaded(String id) {
        return id != null && mods.containsKey(id);
    }

    @Override
    public Optional<ModContainer> getModContainer(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mods.get(id));
    }

    @Override
    public Collection<ModContainer> getAllMods() {
        return Collections.unmodifiableCollection(mods.values());
    }

    @Override
    public Object getGameInstance() {
        Object cached = gameInstance;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (gameInstance == null) {
                gameInstance = resolveGameInstance();
            }
            return gameInstance;
        }
    }

    @Override
    public <T> List<EntrypointContainer<T>> getEntrypointContainers(
            String key, Class<T> entrypointClass) {
        if (key == null || entrypointClass == null) {
            return List.of();
        }

        List<EntrypointContainer<T>> result = new ArrayList<>();
        for (RegisteredEntrypoint entrypoint : entrypoints) {
            if (!key.equals(entrypoint.key)) {
                continue;
            }

            final Class<?> type;
            try {
                type = Class.forName(entrypoint.className, false, entrypoint.loader);
            } catch (Throwable ignored) {
                // 类缺失或加载失败：这条入口不可用，不进入结果集
                continue;
            }
            if (!entrypointClass.isAssignableFrom(type)) {
                continue;
            }

            result.add(new EntrypointContainer<T>() {
                @Override
                public T getEntrypoint() {
                    return entrypointClass.cast(entrypoint.getOrCreate(type));
                }

                @Override
                public ModContainer getProvider() {
                    return entrypoint.provider;
                }
            });
        }
        return result;
    }

    @Override
    public <T> List<T> getEntrypoints(String key, Class<T> entrypointClass) {
        List<EntrypointContainer<T>> containers =
                getEntrypointContainers(key, entrypointClass);
        List<T> result = new ArrayList<>(containers.size());
        for (EntrypointContainer<T> container : containers) {
            result.add(container.getEntrypoint());
        }
        return result;
    }

    @Override
    public synchronized void newfoglRegister(Path gameDir,
                                             Collection<ModContainer> containers) {
        if (gameDir != null) {
            this.gameDir = gameDir;
        }
        if (containers == null) {
            return;
        }
        for (ModContainer container : containers) {
            String id = container.getMetadata().getId();
            if (id != null && !id.isEmpty()) {
                mods.put(id, container);
            }
        }
    }

    @Override
    public void newfoglRegisterEntrypoint(String key, String className,
                                          ClassLoader loader,
                                          ModContainer provider) {
        if (key == null || className == null || className.isEmpty()
                || loader == null || provider == null) {
            return;
        }
        // 同一入口只登记一次，避免重复初始化
        for (RegisteredEntrypoint existing : entrypoints) {
            if (existing.key.equals(key)
                    && existing.className.equals(className)
                    && existing.provider == provider) {
                return;
            }
        }
        entrypoints.add(new RegisteredEntrypoint(key, className, loader, provider));
    }

    @Override
    public void newfoglRegisterEntrypointInstance(String key, String className,
                                                  Object instance) {
        if (key == null || className == null || instance == null) {
            return;
        }
        for (RegisteredEntrypoint entrypoint : entrypoints) {
            if (entrypoint.key.equals(key)
                    && entrypoint.className.equals(className)) {
                entrypoint.instance = instance;
                return;
            }
        }
    }

    /**
     * 通过反射查找客户端单例
     *
     * 说明：
     *   · 不静态引用 Minecraft，避免 API 包依赖游戏类
     *   · 优先匹配官方名 getInstance 与 SRG 名 m_91087_
     *   · 游戏尚未构造时返回 null，与官方契约一致
     *
     * @return 游戏实例；找不到返回 null
     */
    private static Object resolveGameInstance() {
        ClassLoader[] candidates = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                FabricLoader.class.getClassLoader()
        };
        for (ClassLoader loader : candidates) {
            if (loader == null) {
                continue;
            }
            try {
                Class<?> minecraft = Class.forName(
                        "net.minecraft.client.Minecraft", false, loader);

                Method fallback = null;
                for (Method method : minecraft.getMethods()) {
                    if (!Modifier.isStatic(method.getModifiers())
                            || method.getParameterCount() != 0) {
                        continue;
                    }
                    if (!minecraft.isAssignableFrom(method.getReturnType())) {
                        continue;
                    }
                    String name = method.getName();
                    if ("getInstance".equals(name) || "m_91087_".equals(name)) {
                        return method.invoke(null);
                    }
                    if (fallback == null) {
                        fallback = method;
                    }
                }
                if (fallback != null) {
                    return fallback.invoke(null);
                }
            } catch (Throwable ignored) {
                // 游戏类还没出现：继续尝试下一个类加载器
            }
        }
        return null;
    }

    /**
     * 一条已登记的入口点
     */
    private static final class RegisteredEntrypoint {

        private final String key;
        private final String className;
        private final ClassLoader loader;
        private final ModContainer provider;

        /** 已初始化实例，由 ModDiscovery 回填 */
        private volatile Object instance;

        private RegisteredEntrypoint(String key, String className,
                                     ClassLoader loader, ModContainer provider) {
            this.key = key;
            this.className = className;
            this.loader = loader;
            this.provider = provider;
        }

        /**
         * 取入口实例
         *
         * 优先返回已初始化对象；尚未创建时按需实例化并缓存，
         * 保证 getEntrypoints 多次调用拿到同一个对象。
         *
         * @param type 入口类型
         * @return 入口实例
         */
        private Object getOrCreate(Class<?> type) {
            Object value = instance;
            if (value != null) {
                return value;
            }
            synchronized (this) {
                if (instance == null) {
                    try {
                        instance = type.getDeclaredConstructor().newInstance();
                    } catch (Throwable t) {
                        throw new IllegalStateException(
                                "入口实例化失败: " + className, t);
                    }
                }
                return instance;
            }
        }
    }

    /**
     * 共享对象表实现
     *
     * 写入时触发 whenAvailable 的等待者，触发后移除，保证只回调一次。
     */
    private static final class SimpleObjectShare implements ObjectShare {

        private final Map<String, Object> values = new ConcurrentHashMap<>();
        private final Map<String, List<BiConsumer<String, Object>>> waiters =
                new ConcurrentHashMap<>();

        @Override
        public Object get(String key) {
            return key == null ? null : values.get(key);
        }

        @Override
        public void whenAvailable(String key, BiConsumer<String, Object> consumer) {
            if (key == null || consumer == null) {
                return;
            }
            Object existing = values.get(key);
            if (existing != null) {
                consumer.accept(key, existing);
                return;
            }
            waiters.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>())
                    .add(consumer);
            // 登记与写入并发时可能错过通知，这里再确认一次
            Object raced = values.get(key);
            if (raced != null) {
                notifyWaiters(key, raced);
            }
        }

        @Override
        public Object put(String key, Object value) {
            if (key == null) {
                throw new IllegalArgumentException("ObjectShare 键不能为空");
            }
            Object previous = values.put(key, value);
            notifyWaiters(key, value);
            return previous;
        }

        @Override
        public Object putIfAbsent(String key, Object value) {
            if (key == null) {
                throw new IllegalArgumentException("ObjectShare 键不能为空");
            }
            Object previous = values.putIfAbsent(key, value);
            if (previous == null) {
                notifyWaiters(key, value);
            }
            return previous;
        }

        @Override
        public Object remove(String key) {
            return key == null ? null : values.remove(key);
        }

        /**
         * 触发某个键的等待者
         *
         * @param key   键
         * @param value 值
         */
        private void notifyWaiters(String key, Object value) {
            List<BiConsumer<String, Object>> list = waiters.remove(key);
            if (list == null) {
                return;
            }
            for (BiConsumer<String, Object> waiter : list) {
                waiter.accept(key, value);
            }
        }
    }

    /**
     * 未安装映射表时的查询器
     *
     * 类名：运行时就是官方名，所以官方/当前命名空间原样返回；
     * intermediary 名字无法翻译时明确报错，不返回猜出来的名字。
     * 成员名：当前命名空间原样返回，其它命名空间明确报错。
     */
    private static final class IdentityMappingResolver implements MappingResolver {

        private static final String CURRENT = "srg";

        @Override
        public Collection<String> getNamespaces() {
            return List.of(CURRENT, "official", "intermediary");
        }

        @Override
        public String getCurrentRuntimeNamespace() {
            return CURRENT;
        }

        @Override
        public String mapClassName(String namespace, String className) {
            if (namespace == null || CURRENT.equals(namespace) || "official".equals(namespace)
                    || "mojang".equals(namespace)) {
                return className;
            }
            throw new IllegalStateException(
                    "映射表尚未载入，无法把 " + namespace + " 类名翻到运行时: " + className);
        }

        @Override
        public String unmapClassName(String namespace, String className) {
            if (namespace == null || CURRENT.equals(namespace) || "official".equals(namespace)
                    || "mojang".equals(namespace)) {
                return className;
            }
            throw new IllegalStateException(
                    "映射表尚未载入，无法把运行时类名翻到 " + namespace + ": " + className);
        }

        @Override
        public String mapFieldName(String namespace, String owner, String name,
                                   String descriptor) {
            if (namespace == null || CURRENT.equals(namespace)) {
                return name;
            }
            throw new UnsupportedOperationException(
                    "成员名映射暂不支持: " + namespace + " " + owner + "#" + name);
        }

        @Override
        public String mapMethodName(String namespace, String owner, String name,
                                    String descriptor) {
            if (namespace == null || CURRENT.equals(namespace)) {
                return name;
            }
            throw new UnsupportedOperationException(
                    "成员名映射暂不支持: " + namespace + " " + owner + "#" + name);
        }
    }
}
