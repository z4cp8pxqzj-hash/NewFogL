package newfogl.forgeroom;

import java.io.IOException;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * ForgeRoomLoader - 用官方 ModLauncher + FML 驱动 Forge 房间
 *
 * 文档依据：11 号文档 2.7 节（启动链独占）、5.1.1 节（官方链房间化）
 *
 * 路线（自建 BOOT 模块层 + 全程反射）：
 *   · 官方核心 jar 只作为 module path，自建 BOOT ModuleLayer；
 *     从该层类加载器反射 cpw.mods.modlauncher.Launcher，反射 new Launcher()
 *   · ModuleLayerHandler 构造时把 BOOT 层记作"ModuleLayerHandler 所在的层"，
 *     因此 Launcher 必须来自真实模块层，否则 getLayer(BOOT) 为空，
 *     LaunchServiceHandler 会因找不到 ILaunchHandlerService 抛 No value present
 *   · 官方类全部通过反射操作：本类由系统类加载器加载，不 import 任何
 *     cpw.mods.modlauncher.* / net.minecraftforge.* 类型，避免与层内类形成
 *     两份同名类型（交接文档"最大的坑"）
 *   · 自建层时把显式模块的包全部 open：modlauncher 内部大量包私有类/成员
 *     需要反射访问，而官方 modlauncher 模块只 exports 不 opens
 *
 * 不负责：
 *   · 把官方 jar 预置进游戏进程 -cp（改由 module path 提供，GameProcessLauncher 接线）
 *   · 原版主类的拉起（由 GameBootstrap 用官方客户端主类触发）
 *   · 原版类变换管线接线（AT 已在预转换合成 jar 里，coremod/launch plugin 后续接）
 */
public final class ForgeRoomLoader {

    /** 参数键：Forge 版本号 */
    public static final String FORGE_VERSION = "forgeVersion";
    /** 参数键：Minecraft 版本号 */
    public static final String MC_VERSION = "mcVersion";
    /** 参数键：原版（Forge 基座）jar 绝对路径 */
    public static final String VANILLA_JAR = "vanillaJar";
    /** 参数键：模组目录（FML 从这里扫描模组） */
    public static final String MODS_DIR = "modsDir";
    /** 参数键：游戏目录 */
    public static final String GAME_DIR = "gameDir";
    /** 参数键：maven 库目录（官方 LibraryFinder 从这里解析 client-srg/extra 等 jar） */
    public static final String LIBRARIES_DIR = "librariesDir";
    /** 参数键：启动参数（含 modlauncher / forgeclient / --gameDir 等） */
    public static final String ARGS = "args";
    /** 参数键：BOOT 模块层用的官方 jar 列表（String[] 或 List<String>）；缺省从 librariesDir 扫描 */
    public static final String MODULE_PATH = "modulePath";

    private static final String PREFIX = "[NewFog/Forge] ";

    /** 自动扫描 module path 时的官方 artifact 名（按文件名前缀 <artifact>-<版本>.jar 匹配） */
    private static final String[] MODULE_ARTIFACTS = {
            "modlauncher", "securejarhandler", "bootstraplauncher",
            "fmlloader", "fmlcore", "coremods", "accesstransformers",
            "eventbus", "forgespi",
            "javafmllanguage", "lowcodelanguage", "mclanguage",
            "JarJarFileSystems", "JarJarMetadata", "JarJarSelector",
            "unsafe", "srgutils", "mergetool", "antlr4-runtime",
            "maven-artifact", "typetools", "terminalconsoleappender",
            "jline-reader", "jline-terminal", "nashorn-core",
            "jopt-simple", "log4j-api", "log4j-core",
            "asm", "asm-tree", "asm-commons", "asm-util", "asm-analysis",
            "guava", "failureaccess", "gson"
    };

    private ForgeRoomLoader() {
    }

    /** 自建 BOOT 层产物（纯 JDK 类型 + 反射句柄） */
    private static final class Boot {
        final ModuleLayer layer;
        final ClassLoader loader;
        final Class<?> launcherClass;
        final Class<?> layerEnum;
        final Object layerGame;
        final Object layerPlugin;

        Boot(ModuleLayer layer, ClassLoader loader, Class<?> launcherClass,
             Class<?> layerEnum, Object layerGame, Object layerPlugin) {
            this.layer = layer;
            this.loader = loader;
            this.launcherClass = launcherClass;
            this.layerEnum = layerEnum;
            this.layerGame = layerGame;
            this.layerPlugin = layerPlugin;
        }
    }

    /**
     * 房间化准备：只做到"官方扫描 + GAME 层 + TransformingClassLoader"，
     * 不调用 launchService.launch，也不 beforeStart；返回产物供调用方接线。
     *
     * @param params 参数表，见本类常量
     * @return 准备阶段产出的官方对象（全 Object 句柄）
     */
    public static ForgeRoomContext prepareRoom(Map<String, Object> params) {
        require(params, MC_VERSION);
        require(params, VANILLA_JAR);
        String modsDir = str(params, MODS_DIR);
        String gameDir = str(params, GAME_DIR);
        String librariesDir = str(params, LIBRARIES_DIR);
        String[] args = params.get(ARGS) instanceof String[]
                ? (String[]) params.get(ARGS) : new String[0];

        if (librariesDir != null) {
            System.setProperty("libraryDirectory", librariesDir);
        }
        ensureOfficialClientJars(librariesDir, str(params, VANILLA_JAR), args);
        args = withArg(args, "--modsFolder", modsDir);
        args = withArg(args, "--gameDir", gameDir);

        Boot boot = buildBoot(resolveModulePath(params, librariesDir));

        Object launcher = newLauncher(boot.launcherClass);
        Object argumentHandler = field(launcher, "argumentHandler");
        Object servicesHandler = field(launcher, "transformationServicesHandler");
        Object environment = field(launcher, "environment");
        Object nameMapping = field(launcher, "nameMappingServiceHandler");
        Object moduleLayerHandler = field(launcher, "moduleLayerHandler");
        Object launchPlugins = field(launcher, "launchPlugins");

        Object discoveryData = call(argumentHandler, "setArgs", (Object) args);
        call(servicesHandler, "discoverServices", discoveryData);

        List<?> initResources = (List<?>) call(servicesHandler,
                "initializeTransformationServices", argumentHandler, environment, nameMapping);
        List<Object> pluginJars = new ArrayList<>();
        gatherJars(initResources, boot.layerPlugin, boot.layerGame, pluginJars);
        addToLayer(moduleLayerHandler, boot.layerPlugin, pluginJars);
        call(moduleLayerHandler, "buildLayer", boot.layerPlugin);

        List<?> completeResources = (List<?>) call(servicesHandler,
                "triggerScanCompletion", moduleLayerHandler);
        List<Object> gameJars = new ArrayList<>();
        gatherJars(completeResources, null, boot.layerGame, gameJars);
        addToLayer(moduleLayerHandler, boot.layerGame, gameJars);
        call(moduleLayerHandler, "buildLayer", boot.layerGame);

        call(servicesHandler, "initialiseServiceTransformers");

        // 官方 offerScanResultsToPlugins 需要 SecureJar 列表：插件层 + 游戏层
        List<Object> allJars = new ArrayList<>();
        allJars.addAll(pluginJars);
        allJars.addAll(gameJars);
        call(launchPlugins, "offerScanResultsToPlugins", allJars);

        Object launchService = field(launcher, "launchService");
        call(launchService, "validateLaunchTarget", argumentHandler);
        Object builder = call(launchService, "identifyTransformationTargets", argumentHandler);
        Object tcl = call(servicesHandler, "buildTransformingClassLoader",
                launchPlugins, builder, environment, moduleLayerHandler);

        Optional<?> gameLayerOpt = (Optional<?>) call(moduleLayerHandler, "getLayer", boot.layerGame);
        ModuleLayer gameLayer = (ModuleLayer) gameLayerOpt.orElseThrow(
                () -> new IllegalStateException("GAME 层不存在，无法接线 Forge 房间"));

        return new ForgeRoomContext(launcher, argumentHandler, environment, moduleLayerHandler,
                launchPlugins, tcl, gameLayer, launchService,
                boot.loader, boot.layerPlugin, boot.layerGame);
    }

    /**
     * 房间化启动：准备官方扫描产物 → 接线共享父 fallback → FMLLoader.beforeStart，
     * 然后返回。不 launch、不阻塞到游戏退出，主类由 NewFog 拉起（11 号文档 2.7）。
     *
     * @param params       参数表
     * @param sharedParent 共享父加载器（原版类定义归属，TCL 的 fallback）
     * @return 准备阶段产物
     */
    public static ForgeRoomContext startRoom(Map<String, Object> params, ClassLoader sharedParent) {
        ForgeRoomContext ctx = prepareRoom(params);

        // 原版类不在 GAME 层，TCL 的 fallback 落到共享父
        call(ctx.transformingClassLoader(), "setFallbackClassLoader", sharedParent);

        // FML 进入 beforeStart：初始化模组加载状态，之后由 NewFog 拉起主类
        Class<?> fmlLoader = loadBootClass(ctx, "net.minecraftforge.fml.loading.FMLLoader");
        staticCall(fmlLoader, "beforeStart", ctx.gameLayer());
        Thread.currentThread().setContextClassLoader(ctx.transformingClassLoader() instanceof ClassLoader
                ? (ClassLoader) ctx.transformingClassLoader() : ctx.bootLoader());
        System.out.println(PREFIX + "官方 FML beforeStart 完成，BOOT 层已就绪");
        return ctx;
    }

    /**
     * 驱动官方 FML 的 ModLoader 完成 @Mod 的收集、构造与载入。
     *
     * 说明：按官方 1.20.1 的三段式（gatherAndInitializeMods / loadMods / finishMods）
     * 反射调用，官方类从自建 BOOT 层的加载器查找，不 import 官方类型。
     *
     * @param ctx 房间准备产物
     */
    public static void initMods(ForgeRoomContext ctx) {
        Class<?> workManager = loadBootClass(ctx, "net.minecraftforge.fml.ModWorkManager");
        Object sync = staticCall(workManager, "syncExecutor");
        Object parallel = staticCall(workManager, "parallelExecutor");
        Class<?> modLoaderClass = loadBootClass(ctx, "net.minecraftforge.fml.ModLoader");
        Object modLoader = staticCall(modLoaderClass, "get");
        Runnable noop = () -> { };
        call(modLoader, "gatherAndInitializeMods", sync, parallel, noop);
        call(modLoader, "loadMods", sync, parallel, noop);
        call(modLoader, "finishMods", sync, parallel, noop);
        System.out.println(PREFIX + "官方 ModLoader 已完成 Forge 模组初始化");
    }

    /**
     * 从 BOOT 层加载器加载官方类
     */
    private static Class<?> loadBootClass(ForgeRoomContext ctx, String className) {
        try {
            return Class.forName(className, true, ctx.bootLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("BOOT 层里找不到官方类: " + className, e);
        }
    }

    /**
     * 收集某一层的的 Resource 里的 SecureJar 对象
     *
     * @param resources 官方返回的 Resource 列表
     * @param target    目标层枚举；null 表示接受 target()==null 或 layerGame
     * @param layerGame GAME 层枚举
     * @param out       输出 jar 列表
     */
    private static void gatherJars(List<?> resources, Object target,
                                   Object layerGame, List<Object> out) {
        if (resources == null) {
            return;
        }
        for (Object res : resources) {
            if (res == null) {
                continue;
            }
            Object t = call(res, "target");
            boolean match;
            if (target == null) {
                match = (t == null) || t == layerGame;
            } else {
                match = (t == target);
            }
            if (!match) {
                continue;
            }
            Object list = call(res, "resources");
            if (list instanceof List<?>) {
                out.addAll((List<?>) list);
            }
        }
    }

    /**
     * 把一组 SecureJar 加进指定层（ModuleLayerHandler.addToLayer 是包私有方法，走反射）
     */
    private static void addToLayer(Object moduleLayerHandler, Object layer, List<Object> jars) {
        for (Object jar : jars) {
            if (jar == null) {
                continue;
            }
            call(moduleLayerHandler, "addToLayer", layer, jar);
        }
    }

    /**
     * 解析 BOOT 模块层需要的 jar 路径列表
     *
     * @param params       参数表
     * @param librariesDir maven 库目录，可为空
     * @return jar 绝对路径数组
     */
    private static String[] resolveModulePath(Map<String, Object> params, String librariesDir) {
        Object explicit = params.get(MODULE_PATH);
        if (explicit instanceof String[]) {
            return (String[]) explicit;
        }
        if (explicit instanceof List<?>) {
            List<String> out = new ArrayList<>();
            for (Object o : (List<?>) explicit) {
                if (o != null) {
                    out.add(o.toString());
                }
            }
            return out.toArray(new String[0]);
        }
        if (explicit instanceof String && !((String) explicit).isEmpty()) {
            return ((String) explicit).split(java.io.File.pathSeparator);
        }
        if (librariesDir == null || librariesDir.isEmpty()) {
            throw new IllegalStateException("Forge 房间缺少 modulePath / librariesDir，无法自建 BOOT 层");
        }
        List<String> found = scanModuleJars(Path.of(librariesDir));
        if (found.isEmpty()) {
            throw new IllegalStateException("librariesDir 里找不到官方 Forge 模块 jar: " + librariesDir);
        }
        return found.toArray(new String[0]);
    }

    /**
     * 从 maven 库目录扫描官方模块 jar（按 artifact 去重，同名取第一个）
     */
    private static List<String> scanModuleJars(Path librariesDir) {
        Map<String, Path> picked = new LinkedHashMap<>();
        try (Stream<Path> stream = Files.walk(librariesDir)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String fileName = path.getFileName().toString();
                if (!fileName.endsWith(".jar")) {
                    return;
                }
                String normalized = path.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (normalized.contains("/nightconfig/")) {
                    picked.putIfAbsent("nightcfg:" + fileName, path);
                    return;
                }
                for (String artifact : MODULE_ARTIFACTS) {
                    if (fileName.startsWith(artifact + "-") && fileName.length() > artifact.length() + 1
                            && Character.isDigit(fileName.charAt(artifact.length() + 1))) {
                        picked.putIfAbsent(artifact, path);
                        return;
                    }
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("扫描 librariesDir 失败: " + librariesDir, e);
        }
        List<String> out = new ArrayList<>();
        for (Path p : picked.values()) {
            out.add(p.toAbsolutePath().normalize().toString());
        }
        return out;
    }

    /**
     * 自建 BOOT ModuleLayer
     *
     * 说明：
     *   · 所有找到的模块都作为根模块 resolve，保证 ServiceLoader 的 provides 模块被解析
     *   · 用 ModuleLayer.defineModulesWithOneLoader 让 JDK 建一个模块感知的单类加载器
     *   · 官方显式模块（modlauncher 等）在原 module-info 里只有 exports 没有 opens，
     *     Java 17 强封装下反射包私有成员会被拒 → 这里重建成 open 描述符再交给层
     *
     * @param modulePath 模块 jar 路径数组
     * @return BOOT 层与反射句柄
     */
    private static Boot buildBoot(String[] modulePath) {
        List<Path> paths = new ArrayList<>();
        if (modulePath != null) {
            for (String p : modulePath) {
                if (p == null || p.isEmpty()) {
                    continue;
                }
                Path path = Path.of(p);
                if (Files.isRegularFile(path)) {
                    paths.add(path);
                }
            }
        }
        if (paths.isEmpty()) {
            throw new IllegalStateException("Forge 官方模块 jar 为空，无法自建 BOOT 层");
        }

        ModuleFinder finder = openFinder(ModuleFinder.of(paths.toArray(new Path[0])));
        Set<String> roots = new LinkedHashSet<>();
        for (ModuleReference ref : finder.findAll()) {
            roots.add(ref.descriptor().name());
        }

        Configuration cf = ModuleLayer.boot().configuration()
                .resolve(finder, ModuleFinder.of(), roots);
        ModuleLayer layer = ModuleLayer.boot().defineModulesWithOneLoader(
                cf, ClassLoader.getPlatformClassLoader());
        ClassLoader loader = layer.findLoader("cpw.mods.modlauncher");
        if (loader == null) {
            throw new IllegalStateException("BOOT 层里找不到 cpw.mods.modlauncher 模块");
        }

        Class<?> launcherClass;
        Class<?> layerEnum;
        try {
            launcherClass = Class.forName("cpw.mods.modlauncher.Launcher", true, loader);
            layerEnum = Class.forName("cpw.mods.modlauncher.api.IModuleLayerManager$Layer", true, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("BOOT 层缺少官方 ModLauncher 类", e);
        }
        Object layerGame = enumConstant(layerEnum, "GAME");
        Object layerPlugin = enumConstant(layerEnum, "PLUGIN");
        System.out.println(PREFIX + "自建 BOOT 模块层: " + roots.size() + " 个模块");
        return new Boot(layer, loader, launcherClass, layerEnum, layerGame, layerPlugin);
    }

    /**
     * 包装 ModuleFinder：把显式模块的描述符重建为 open 模块（原模块只 exports 不 opens，
     * 反射访问包私有成员在 Java 17 强封装下会被拒）
     */
    private static ModuleFinder openFinder(ModuleFinder delegate) {
        return new ModuleFinder() {
            @Override
            public Optional<ModuleReference> find(String name) {
                return delegate.find(name).map(ForgeRoomLoader::toOpenReference);
            }

            @Override
            public Set<ModuleReference> findAll() {
                Set<ModuleReference> out = new LinkedHashSet<>();
                for (ModuleReference ref : delegate.findAll()) {
                    out.add(toOpenReference(ref));
                }
                return out;
            }
        };
    }

    private static ModuleReference toOpenReference(ModuleReference ref) {
        ModuleDescriptor d = ref.descriptor();
        if (d.isAutomatic() || d.isOpen()) {
            return ref;
        }
        ModuleDescriptor.Builder b = ModuleDescriptor.newOpenModule(d.name());
        for (ModuleDescriptor.Requires r : d.requires()) {
            b.requires(r);
        }
        for (ModuleDescriptor.Exports e : d.exports()) {
            b.exports(e);
        }
        for (String u : d.uses()) {
            b.uses(u);
        }
        for (ModuleDescriptor.Provides p : d.provides()) {
            b.provides(p);
        }
        d.rawVersion().ifPresent(b::version);
        d.mainClass().ifPresent(b::mainClass);
        ModuleDescriptor open = b.build();
        return new ModuleReference(open, ref.location().orElse(null)) {
            @Override
            public ModuleReader open() throws IOException {
                return ref.open();
            }
        };
    }

    /**
     * 反射 new Launcher()：私有构造器
     */
    private static Object newLauncher(Class<?> launcherClass) {
        try {
            Constructor<?> ctor = launcherClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("反射构造 Launcher 失败", e);
        }
    }

    /**
     * 读私有字段（沿父类查找）
     */
    private static Object field(Object owner, String name) {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(owner);
            } catch (NoSuchFieldException ignored) {
                // 继续查父类
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("读取字段失败: " + owner.getClass().getName() + "." + name, e);
            }
        }
        throw new IllegalStateException("找不到字段: " + owner.getClass().getName() + "." + name);
    }

    /**
     * 调用实例方法（按参数值做可赋值匹配，兼容包私有/父类方法）
     */
    private static Object call(Object owner, String name, Object... args) {
        Method m = findMethod(owner.getClass(), name, args);
        try {
            m.setAccessible(true);
            return m.invoke(owner, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("调用失败: " + owner.getClass().getName() + "." + name, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("调用失败: " + owner.getClass().getName() + "." + name, e);
        }
    }

    /**
     * 调用静态方法
     */
    private static Object staticCall(Class<?> type, String name, Object... args) {
        Method m = findMethod(type, name, args);
        if (!Modifier.isStatic(m.getModifiers())) {
            throw new IllegalStateException("不是静态方法: " + type.getName() + "." + name);
        }
        try {
            m.setAccessible(true);
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("调用失败: " + type.getName() + "." + name, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("调用失败: " + type.getName() + "." + name, e);
        }
    }

    /**
     * 按方法名 + 参数可赋值匹配查找方法（先本类再父类，最后公开方法/接口默认方法）
     */
    private static Method findMethod(Class<?> type, String name, Object... args) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (name.equals(m.getName()) && paramsMatch(m, args)) {
                    return m;
                }
            }
        }
        try {
            for (Method m : type.getMethods()) {
                if (name.equals(m.getName()) && paramsMatch(m, args)) {
                    return m;
                }
            }
        } catch (RuntimeException ignored) {
            // 找不到就落到下面报错
        }
        throw new IllegalStateException("找不到方法: " + type.getName() + "." + name
                + "（参数 " + args.length + " 个）");
    }

    private static boolean paramsMatch(Method m, Object[] args) {
        Class<?>[] ps = m.getParameterTypes();
        if (ps.length != args.length) {
            return false;
        }
        for (int i = 0; i < ps.length; i++) {
            if (!paramMatches(ps[i], args[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean paramMatches(Class<?> param, Object arg) {
        if (arg == null) {
            return !param.isPrimitive();
        }
        if (param.isPrimitive()) {
            if (param == int.class) return arg instanceof Integer;
            if (param == long.class) return arg instanceof Long;
            if (param == boolean.class) return arg instanceof Boolean;
            if (param == byte.class) return arg instanceof Byte;
            if (param == short.class) return arg instanceof Short;
            if (param == char.class) return arg instanceof Character;
            if (param == float.class) return arg instanceof Float;
            if (param == double.class) return arg instanceof Double;
            return false;
        }
        return param.isAssignableFrom(arg.getClass());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumConstant(Class<?> enumClass, String name) {
        return Enum.valueOf((Class<? extends Enum>) enumClass, name);
    }

    private static String require(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalStateException("Forge 房间参数缺失: " + key);
        }
        return (String) value;
    }

    private static String str(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value instanceof String ? (String) value : null;
    }

    /**
     * 把 "--键=值" 形式的参数补进参数数组；已有同键则跳过
     *
     * @param args  原参数数组
     * @param key   键，含前缀 "--"
     * @param value 值；为 null 时原样返回 args
     */
    private static String[] withArg(String[] args, String key, String value) {
        if (value == null) {
            return args;
        }
        String prefix = key + "=";
        for (String a : args) {
            if (a != null && a.startsWith(prefix)) {
                return args;
            }
        }
        String[] out = new String[args.length + 1];
        System.arraycopy(args, 0, out, 0, args.length);
        out[args.length] = prefix + value;
        return out;
    }

    /**
     * 官方 CommonClientLaunchHandler 从 libraryDirectory 按坐标解析两份原版 jar：
     *   net/minecraft/client/{mc}-{mcp}/client-srg.{mc}-{mcp}.jar
     *   net/minecraft/client/{mc}-{mcp}/client-extra.{mc}-{mcp}.jar
     * 部署里现有 srg/extra jar 的版本戳（如 .114412）和官方查找的 mcp 戳
     * （--mcpVersion，如 .082706）不一致，会找不到 jar。这里把现有的
     * srg/extra jar 复制一份到官方坐标，让官方链按官方路径解析到。
     *
     * 找不到任何现成 srg/extra jar 时静默跳过——反正官方链本来就会报缺库，
     * 由启动日志暴露，不在这层掩盖。
     *
     * @param librariesDir libraryDirectory（maven 库根），可为 null
     * @param forgedJar    Forge 补丁产物路径（启动器传入的共享层第一个 jar），可为空
     * @param args         启动参数（含 --mcpVersion / --mcVersion）
     */
    private static void ensureOfficialClientJars(String librariesDir, String forgedJar,
                                                 String[] args) {
        if (librariesDir == null) {
            return;
        }
        String mcVersion = argValue(args, "--mcVersion", "1.20.1");
        String mcpVersion = argValue(args, "--mcpVersion", "20230612.082706");
        String version = mcVersion + "-" + mcpVersion;

        // 官方的两处坐标
        Path clientRoot = Path.of(librariesDir).resolve("net")
                .resolve("minecraft").resolve("client").resolve(version);
        Path srgTarget = clientRoot.resolve("client-srg." + version + ".jar");
        Path extraTarget = clientRoot.resolve("client-extra." + version + ".jar");

        // 原版类只能有一条字节来源：官方 GAME 层解析的 client-srg 必须与我们
        // 共享父用的补丁产物同一份，否则同一批原版类会有两份字节，Forge 房间
        // 加载到的类不带补丁，Fabric 房间拿不到 Forge 补丁字节（11 号文档 2.2/5.1.1）
        // 补丁产物由启动器经 vanillaJar 传入（共享层第一个 jar），不在 librariesDir 里
        Path forged = forgedClientJar(forgedJar);
        if (forged != null) {
            copyOverwrite(forged, srgTarget, "补丁产物");
        } else {
            copyFirstMatching(librariesDir, "-srg.jar", srgTarget);
        }
        copyFirstMatching(librariesDir, "-extra.jar", extraTarget);
    }

    private static String argValue(String[] args, String key, String fallback) {
        if (args != null) {
            String prefix = key + "=";
            for (String a : args) {
                if (a != null && a.startsWith(prefix)) {
                    return a.substring(prefix.length());
                }
            }
        }
        return fallback;
    }

    /**
     * 取启动器传入的 Forge 补丁产物路径
     *
     * 共享层第一个 jar 就是预转换阶段合成的补丁产物；不是真实文件时返回 null，
     * 由调用方回落到从 librariesDir 找 -srg.jar。
     *
     * @param forgedJar 启动器传入的路径，可为 null/空
     * @return 存在的补丁产物路径，否则 null
     */
    private static Path forgedClientJar(String forgedJar) {
        if (forgedJar == null || forgedJar.isEmpty()) {
            return null;
        }
        Path path = Path.of(forgedJar);
        return Files.isRegularFile(path) ? path : null;
    }

    /**
     * 覆盖复制，目标已存在且内容一致时跳过
     *
     * @param src   源 jar
     * @param target 官方坐标目标
     * @param label  日志标签
     */
    private static void copyOverwrite(Path src, Path target, String label) {
        try {
            if (Files.isRegularFile(target) && Files.size(target) == Files.size(src)) {
                return;
            }
            Files.createDirectories(target.getParent());
            Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
            System.out.println(PREFIX + "官方客户端 jar 改用" + label + " "
                    + target.getFileName() + " ← " + src.getFileName());
        } catch (IOException e) {
            System.out.println(PREFIX + "警告: 复制" + label + "失败: " + target.getFileName()
                    + " (" + e.getMessage() + ")");
        }
    }

    private static void copyFirstMatching(String librariesDir, String suffix, Path target) {
        if (Files.isRegularFile(target)) {
            return;
        }
        Path clientRoot = Path.of(librariesDir).resolve("net")
                .resolve("minecraft").resolve("client");
        if (!Files.isDirectory(clientRoot)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(clientRoot, 3)) {
            Path src = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(suffix))
                    .sorted()
                    .findFirst()
                    .orElse(null);
            if (src == null) {
                return;
            }
            Files.createDirectories(target.getParent());
            Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
            System.out.println(PREFIX + "补齐官方客户端 jar " + target.getFileName()
                    + " ← " + src.getFileName());
        } catch (IOException e) {
            System.out.println(PREFIX + "警告: 补齐官方客户端 jar 失败: " + target.getFileName()
                    + " (" + e.getMessage() + ")");
        }
    }
}
