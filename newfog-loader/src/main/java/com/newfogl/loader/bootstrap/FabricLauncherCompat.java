package com.newfogl.loader.bootstrap;

import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.jar.Manifest;

/**
 * FabricLauncherCompat - 给房间补一个最小可用的 FabricLauncher
 *
 * 文档依据：11 号文档 2.6 节路线甲（另一家做兼容层：入口、事件、接口翻译）、
 *           3.1 节（Fabric 运行时放房间层）
 *
 * 职责：
 *   · 把 FabricLauncherBase 的静态启动器指向一个只服务本房间的实现
 *   · 实现 CustomSkinLoader 这类引导 jar 用到的三个接口：
 *     addToClassPath / getResourceAsStream / getManifest
 *
 * 不负责：
 *   · Knot 的启动管线（我们不做官方 Fabric 宿主）
 *   · 映射重写（由 NewFogClassRemapper 与预转换负责）
 *
 * 为什么需要它：
 *   · CustomSkinLoader 的 Mixin 插件在选中时会调用
 *     FabricLauncherBase.getLauncher().addToClassPath(公共 jar)，
 *     官方 Fabric 里由 Knot 提供；我们的房间里这个静态字段是 null，
 *     插件直接 NPE，配置被 Mixin 跳过，皮肤补丁整份失效
 *   · 用动态代理而不是新写一个类：真实接口与 FabricLauncherBase 都在
 *     各房间自己的 fabric-loader jar 里，父加载器看不见，也不能替换
 *
 * 说明：
 *   · 只在房间类加载器能解析 fabric-loader 时挂载，解析不到就跳过
 *   · 代理方法尽量贴近 Fabric 语义，未实现的返回安全的空值
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class FabricLauncherCompat {

    /** 启动器基类，静态方法 setLauncher 是公开的 */
    private static final String BASE_CLASS =
            "net.fabricmc.loader.impl.launch.FabricLauncherBase";
    /** 启动器接口 */
    private static final String LAUNCHER_INTERFACE =
            "net.fabricmc.loader.impl.launch.FabricLauncher";
    /** 环境类型枚举 */
    private static final String ENV_TYPE = "net.fabricmc.api.EnvType";

    private FabricLauncherCompat() {
    }

    /**
     * 给一个房间挂载启动器兼容层
     *
     * @param env      房间类加载器
     * @param roomJars 房间类路径，供 getClassPath 返回
     * @param required 这个房间是否必须挂上（有 Fabric 模组的房间为 true）
     * @return 挂载成功返回 true；房间没有 fabric-loader 时返回 false
     * @throws IllegalStateException 必须挂载的房间挂载失败
     */
    static boolean install(ClassLoader env, List<Path> roomJars, boolean required) {
        return install(env, env, roomJars, required);
    }

    /**
     * 挂载启动器兼容层（可指定类解析器与目标房间）
     *
     * 必须分别指定：Mixin 用 MixinClassLoader 定义插件类，插件看到的
     * FabricLauncherBase 是那个加载器里的副本；而 addToClassPath 要落到
     * 真正的模组房间。两者不是同一个加载器。
     *
     * @param resolver 用来解析 fabric-loader 类型的加载器
     * @param roomEnv  addToClassPath 的目标房间
     * @param roomJars 房间类路径
     * @param required 是否必须成功
     * @return 挂载成功返回 true；没有 fabric-loader 返回 false
     */
    static boolean install(ClassLoader resolver, ClassLoader roomEnv,
                           List<Path> roomJars, boolean required) {
        if (resolver == null || roomEnv == null) {
            return false;
        }
        try {
            Class<?> base = Class.forName(BASE_CLASS, false, resolver);
            Class<?> launcherInterface = Class.forName(LAUNCHER_INTERFACE, false, resolver);
            // 同一个 FabricLauncherBase 可能挂两次：先给房间挂，再给 Mixin 聚合加载器挂。
            // 官方实现禁止第二次 setLauncher（Duplicate setLauncher call!），
            // 而房间那份代理本来就指向正确的模组房间，直接复用
            if (getLauncher(base) != null) {
                return true;
            }
            Object launcher = Proxy.newProxyInstance(resolver,
                    new Class<?>[]{launcherInterface},
                    new Handler(roomEnv, roomJars == null ? List.of() : roomJars));
            setLauncher(base, launcherInterface, launcher);
            return true;
        } catch (ClassNotFoundException e) {
            // 这个房间没装 fabric-loader，不需要兼容层，不影响功能
            return false;
        } catch (Throwable t) {
            // 装了 fabric-loader 却挂不上：有 Fabric 模组的房间必然失效，直接炸；
            // 其它房间（如 Forge 房间里的旧版 fabric-loader）用不到它，只告警
            if (required) {
                throw new IllegalStateException("Fabric 启动器兼容层挂载失败: " + resolver, t);
            }
            System.out.println("[NewFog] 警告: 加载器 " + resolver
                    + " 的 Fabric 启动器兼容层未挂载（该加载器没有 Fabric 引导模组）: " + t);
            return false;
        }
    }

    /**
     * 设置 FabricLauncherBase 的静态启动器
     *
     * 不同 fabric-loader 版本可见性不同：新版是 public，旧版是包私有，
     * 因此先找公开方法，找不到再找声明方法。
     *
     * @param base       FabricLauncherBase 类
     * @param itf        启动器接口
     * @param launcher   代理实例
     * @throws ReflectiveOperationException 设置失败
     */
    private static void setLauncher(Class<?> base, Class<?> itf, Object launcher)
            throws ReflectiveOperationException {
        Method method;
        try {
            method = base.getMethod("setLauncher", itf);
        } catch (NoSuchMethodException e) {
            method = base.getDeclaredMethod("setLauncher", itf);
            method.setAccessible(true);
        }
        method.invoke(null, launcher);
    }

    /**
     * 读 FabricLauncherBase 当前的启动器
     *
     * @param base FabricLauncherBase 类
     * @return 已设置的启动器；没有返回 null
     * @throws ReflectiveOperationException 读取失败
     */
    private static Object getLauncher(Class<?> base) throws ReflectiveOperationException {
        Method method = base.getMethod("getLauncher");
        return method.invoke(null);
    }

    /**
     * 代理实现
     */
    private static final class Handler implements InvocationHandler {

        private final ClassLoader env;
        private final List<Path> roomJars;

        Handler(ClassLoader env, List<Path> roomJars) {
            this.env = env;
            this.roomJars = roomJars;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "addToClassPath": {
                    if (args != null && args.length > 0 && args[0] instanceof Path) {
                        addJar((Path) args[0]);
                    }
                    return null;
                }
                case "getResourceAsStream": {
                    if (args != null && args.length > 0 && args[0] instanceof String) {
                        return env.getResourceAsStream((String) args[0]);
                    }
                    return null;
                }
                case "getManifest": {
                    if (args != null && args.length > 0 && args[0] instanceof Path) {
                        return readManifest((Path) args[0]);
                    }
                    return null;
                }
                case "getTargetClassLoader":
                    return env;
                case "loadIntoTarget": {
                    if (args != null && args.length > 0 && args[0] instanceof String) {
                        return Class.forName((String) args[0], false, env);
                    }
                    return null;
                }
                case "getClassByteArray": {
                    if (args != null && args.length > 0 && args[0] instanceof String) {
                        String name = ((String) args[0]).replace('.', '/') + ".class";
                        try (InputStream in = env.getResourceAsStream(name)) {
                            return in == null ? null : in.readAllBytes();
                        }
                    }
                    return null;
                }
                case "getClassPath":
                    return roomJars;
                case "getEnvironmentType": {
                    // M07-006：恒为 CLIENT，服务端房间未支持；
                    // 出现服务端链路时改由计划环境字段注入
                    Class<?> type = Class.forName(ENV_TYPE, true, env);
                    return Enum.valueOf(type.asSubclass(Enum.class), "CLIENT");
                }
                case "isClassLoaded":
                case "isDevelopment":
                    return Boolean.FALSE;
                case "getEntrypoint":
                    return "newfog";
                case "setAllowedPrefixes":
                case "setValidParentClassPath":
                    return null;
                default:
                    // 其余接口本地没有语义，返回类型安全的空值
                    return defaultValue(method.getReturnType());
            }
        }

        /**
         * 往房间类路径追加一个 jar
         *
         * @param jar jar 路径
         */
        private void addJar(Path jar) {
            if (env instanceof com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader) {
                ((com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader) env)
                        .addRuntimeJar(jar);
                return;
            }
            throw new IllegalStateException("启动器兼容层绑定的不是 NewFog 房间: " + env);
        }

        /**
         * 读一个 jar 的清单
         *
         * @param jar jar 路径
         * @return 清单；读不到返回 null
         */
        private Manifest readManifest(Path jar) {
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar.toFile())) {
                java.util.zip.ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
                if (entry == null) {
                    return null;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    return new Manifest(in);
                }
            } catch (Exception e) {
                // 清单读不到会让调用方的命名空间判断失真，直接炸
                throw new IllegalStateException("读取 jar 清单失败: " + jar, e);
            }
        }

        /**
         * 按返回类型给安全空值
         *
         * @param type 返回类型
         * @return 空值
         */
        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) {
                if (type == List.class || type == Collection.class) {
                    return List.of();
                }
                return null;
            }
            if (type == boolean.class) {
                return Boolean.FALSE;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0d;
            }
            if (type == float.class) {
                return 0f;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            return '\0';
        }
    }

    /**
     * 房间类加载器是否有 fabric-loader
     *
     * @param env 房间类加载器
     * @return 有返回 true
     */
    static boolean available(ClassLoader env) {
        if (env == null) {
            return false;
        }
        try {
            Class.forName(BASE_CLASS, false, env);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
