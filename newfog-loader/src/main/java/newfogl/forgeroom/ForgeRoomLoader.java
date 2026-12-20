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
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import com.newfogl.loader.util.AtomicFiles;
import com.newfogl.loader.version.LoaderVersion;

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
 *
 * 原版类变换管线（11 号文档 3.11 节、5.1.1 节交付顺序第 2 项）：
 *   · prepareRoom 从 TransformationServicesHandler.transformStore 与
 *     LaunchPluginHandler.plugins 取官方变换件，构造 ForgeTransformPipeline；
 *     管线类由 BOOT 侧子加载器定义（见 buildForgePipeline）
 *   · startRoom 把管线挂到共享父（setForgePipeline），共享父定义原版类时
 *     在审批之后、Mixin 之前跑一遍官方变换件；AT 已在预转换合成 jar 里，
 *     coremod 走官方 TransformStore 通道
 */
public final class ForgeRoomLoader {

    /** 参数键：Forge 版本号 */
    public static final String FORGE_VERSION = "forgeVersion";
    /** 参数键：Minecraft 版本号 */
    public static final String MC_VERSION = "mcVersion";
    /** 参数键：原版（Forge 基座）jar 绝对路径 */
    public static final String VANILLA_JAR = "vanillaJar";
    /** 参数键：模组目录（Forge 部署区；经 newfog.forge.modsFolder 属性传给部署定位器） */
    public static final String MODS_DIR = "modsDir";
    /** 参数键：游戏目录 */
    public static final String GAME_DIR = "gameDir";
    /** 参数键：maven 库目录（官方 LibraryFinder 从这里解析 client-srg/extra 等 jar） */
    public static final String LIBRARIES_DIR = "librariesDir";
    /** 参数键：启动参数（含 modlauncher / forgeclient / --gameDir 等） */
    public static final String ARGS = "args";
    /** 参数键：BOOT 模块层用的官方 jar 列表（String[] 或 List<String>）；缺省从 librariesDir 扫描 */
    public static final String MODULE_PATH = "modulePath";

    /** 部署目录系统属性名（与 newfog-forge-adapter.jar 的 NewFogDeployLocator 对应常量保持一致） */
    private static final String DEPLOYED_MODS_PROPERTY = "newfog.forge.modsFolder";

    /** 部署定位器适配 jar 文件名（与 build-adapter.bat 的产物名、启动器内嵌名保持一致） */
    private static final String ADAPTER_JAR_NAME = "newfog-forge-adapter.jar";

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
        String mcpVersion = ensureOfficialClientJars(librariesDir, str(params, VANILLA_JAR), args);
        // 官方 VersionInfo.mcAndMCPVersion() 用的就是这个 mcp 戳（javap 核对：
        // CommonClientLaunchHandler → LibraryFinder.findPathForMaven），
        // 所以官方查找坐标必须与我们写入的坐标取同一个值；调用方若传了不一致的
        // 旧值，按 L4 报错，不让两边各用各的（11 号文档 3.8 节）
        args = withArg(args, "--mcpVersion", mcpVersion);
        // M08-007：--modsFolder 是官方参数链上无人消费的键（ModsFolderLocator
        // 的 initArguments 为空方法、固定扫 gameDir/mods，javap 反汇编核对），
        // 删掉废键；部署目录改经系统属性传给 newfog-forge-adapter.jar 里的
        // NewFogDeployLocator（官方 IModLocator，经 ServiceLoader 进官方发现链）。
        // 属性名两边各自定义常量：newfog-loader 绝不 import 适配 jar 的类，
        // 否则定位器类会同时存在于系统类路径与 BOOT 模块层（类双身份）。
        if (modsDir != null && !modsDir.isEmpty()) {
            System.setProperty(DEPLOYED_MODS_PROPERTY,
                    Path.of(modsDir).toAbsolutePath().normalize().toString());
        }
        args = withArg(args, "--gameDir", gameDir);

        Boot boot = buildBoot(appendAdapterJar(resolveModulePath(params, librariesDir)));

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

        Object pipeline = buildForgePipeline(boot.loader, servicesHandler, launchPlugins);

        return new ForgeRoomContext(launcher, argumentHandler, environment, moduleLayerHandler,
                launchPlugins, tcl, gameLayer, launchService,
                boot.loader, boot.layerPlugin, boot.layerGame, pipeline);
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

        // 变换件管线挂到共享父：定义原版类时在审批之后、Mixin 之前执行
        // （11 号文档 3.11 节；挂不上属于接线缺失，按 L4 上抛，不静默跳过）
        if (!(sharedParent instanceof com.newfogl.loader.sandbox.NewFogSharedClassLoader)) {
            throw new IllegalStateException("Forge 变换管线要求共享父为 NewFogSharedClassLoader，实际: "
                    + (sharedParent == null ? "null" : sharedParent.getClass().getName()));
        }
        ((com.newfogl.loader.sandbox.NewFogSharedClassLoader) sharedParent)
                .setForgePipeline(ctx.forgePipeline());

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
     * 构造 Forge 变换件管线
     *
     * 文档依据：11 号文档 3.11 节、5.1.1 节（交付顺序第 2 项）
     *
     * 数据源（字段名以 modlauncher-10.0.9 javap 核对为准）：
     *   · TransformationServicesHandler.transformStore —— AT / coremod 的
     *     ITransformer 登记处（private final TransformStore）
     *   · LaunchPluginHandler.plugins —— 官方收集的全部 launch plugin
     *     （private final Map，取 values）
     *
     * 运行宿主（关键约束）：ForgeTransformPipeline 直接 import 官方类型与
     * ASM，不能由系统类加载器定义。这里以 newfog-loader.jar 自身位置建
     * URLClassLoader，parent 挂 BOOT 层加载器：newfogl.forgeroom.* 由 jar
     * 自身供给，cpw.mods.modlauncher.* 与 org.objectweb.asm.* 委派到 BOOT
     * 层 —— 管线与官方 TransformingClassLoader 处于同一类型空间，
     * 无两份类身份（与 FabricRoomBridge.AdapterClassLoader 同构）。
     * 失败按 L4 上抛，不降级。
     */
    private static Object buildForgePipeline(ClassLoader bootLoader,
                                             Object servicesHandler,
                                             Object launchPlugins) {
        Object store = field(servicesHandler, "transformStore");
        Object pluginsMap = field(launchPlugins, "plugins");
        if (!(pluginsMap instanceof Map<?, ?>)) {
            throw new IllegalStateException("官方 LaunchPluginHandler.plugins 不是 Map: "
                    + (pluginsMap == null ? "null" : pluginsMap.getClass().getName()));
        }
        List<Object> plugins = new ArrayList<>(((Map<?, ?>) pluginsMap).values());
        URL jarUrl = ForgeRoomLoader.class.getProtectionDomain().getCodeSource().getLocation();
        if (jarUrl == null) {
            throw new IllegalStateException("newfog-loader.jar 代码源为空，无法定义 Forge 管线类");
        }
        // 适配器不关闭：管线在共享父 defineClass 时才首次链接内部类
        // （如 ForgeTransformPipeline$VotingContext），关闭后这些类无法再加载
        URLClassLoader adapter = new URLClassLoader(
                "newfogl-forge-pipeline", new URL[]{jarUrl}, bootLoader);
        try {
            Class<?> pipelineClass = Class.forName(
                    "newfogl.forgeroom.ForgeTransformPipeline", true, adapter);
            Constructor<?> ctor = pipelineClass.getConstructor(store.getClass(), List.class);
            Object pipeline = ctor.newInstance(store, plugins);
            System.out.println(PREFIX + "Forge 变换件管线已构建：官方变换件源 TransformStore + launch plugin "
                    + plugins.size() + " 个（BOOT 侧子加载器定义）");
            return pipeline;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("构建 Forge 变换件管线失败", cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("构建 Forge 变换件管线失败", e);
        }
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
     * 在模块路径末尾追加部署定位器适配 jar（newfog-forge-adapter.jar）
     *
     * M08-007 的注入通道：适配 jar 里的 NewFogDeployLocator 经
     * META-INF/services 声明 IModLocator，进 BOOT 层后被官方
     * ModDiscoverer 的 ServiceLoader 聚合（SERVICE 层父层即本层，
     * modlauncher-10.0.9 反汇编核对），把部署区模组带进官方发现链。
     *
     * 说明：
     *   · 适配 jar 与 loader 本体（jar 或 classes 目录）同级分发，
     *     只进 BOOT 模块层、绝不能进应用 -cp：NewFogDeployLocator
     *     被系统类加载器再定义一份就是类双身份（11 号文档 S1 问题域）
     *   · 文件缺失按 L4 上抛（07 号文档 1.5 节判定口径）：适配 jar 是
     *     build.bat 与 RuntimeDeployer 的交付物，缺失属于我们自己的装配
     *     缺陷，不是模组侧问题。旧写法"打印警告继续"会把部署区模组
     *     静默丢掉，正是 07 号文档禁止的"降级后还能跑"假象
     *
     * @param modulePath 解析出的模块路径数组
     * @return 追加适配 jar 后的数组
     */
    private static String[] appendAdapterJar(String[] modulePath) {
        Path adapter = adapterJarOf();
        String[] out = new String[modulePath.length + 1];
        System.arraycopy(modulePath, 0, out, 0, modulePath.length);
        out[modulePath.length] = adapter.toString();
        return out;
    }

    /**
     * 定位部署定位器适配 jar
     *
     * 找到文件后核对 manifest 的 Implementation-Version 与加载器版本：
     * 两个数都来自 build.bat 这一条构建链（适配 jar 的清单版本由
     * build-adapter.bat 从 LoaderVersion.VERSION 现场生成），对不上
     * 说明用的是陈旧产物，属于我们自己的装配缺陷，按 L4 上抛
     * （07 号文档 1.5 节：L4 不降级、不跳过、不"继续跑"）。
     *
     * @return 适配 jar 绝对路径
     */
    private static Path adapterJarOf() {
        java.security.CodeSource source =
                ForgeRoomLoader.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalStateException(
                    "ForgeRoomLoader 的 code source 不可解析，无法定位适配 jar "
                            + ADAPTER_JAR_NAME + "（loader 交付缺失，L4）");
        }
        Path base;
        try {
            base = Path.of(source.getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(
                    "ForgeRoomLoader code source 路径非法: " + source.getLocation(), e);
        }
        // loader 以目录形态运行时 code source 是 classes 目录本身，
        // 以 jar 形态运行时是 jar 文件；两者的父目录都是适配 jar 的
        // 预期存放位置（build.bat 产物区 / NewFogL\core）
        Path dir = base.getParent();
        if (dir == null) {
            throw new IllegalStateException(
                    "loader 交付目录不可解析: " + base + "（适配 jar 无从定位，L4）");
        }
        Path adapter = dir.resolve(ADAPTER_JAR_NAME);
        if (!Files.isRegularFile(adapter)) {
            throw new IllegalStateException("未找到 " + ADAPTER_JAR_NAME + "，期望位置 "
                    + adapter.toAbsolutePath().normalize()
                    + "（部署定位器缺位会让部署区模组静默丢失，按 L4 中止；"
                    + "请先跑 build.bat 重建，桌面版由启动器释放）");
        }
        checkAdapterVersion(adapter);
        return adapter.toAbsolutePath().normalize();
    }

    /**
     * 校验适配 jar 与加载器的版本一致性（不一致按 L4 上抛）
     */
    private static void checkAdapterVersion(Path adapter) {
        String version;
        try (JarFile jar = new JarFile(adapter.toFile())) {
            version = jar.getManifest() == null ? null
                    : jar.getManifest().getMainAttributes()
                            .getValue(Attributes.Name.IMPLEMENTATION_VERSION);
        } catch (IOException e) {
            throw new IllegalStateException("适配 jar 清单读取失败: "
                    + adapter.toAbsolutePath().normalize(), e);
        }
        if (version == null || !version.equals(LoaderVersion.VERSION)) {
            throw new IllegalStateException("适配 jar 版本 "
                    + (version == null ? "未知" : version)
                    + " 与加载器版本 " + LoaderVersion.VERSION
                    + " 不一致，期望位置 " + adapter.toAbsolutePath().normalize()
                    + "（陈旧产物，重跑 build.bat 重建）");
        }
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
        // M08-010：按实测（本机 JDK 21 探测）逐条搬运语义——
        //   · requires(Requires) / exports(Exports) 保留 transitive / static 与
        //     qualified 目标，无需拆成裸名（拆了才会丢，旧写法没拆）；
        //   · 原 opens 不能搬进 open 模块：ModuleDescriptor.Builder.opens 直接抛
        //     "Open or automatic modules cannot declare open packages"，
        //     而 open 模块运行时所有包已对全模块 opens，覆盖面只增不减；
        //   · 真正的缺口是 packages：不显式搬时新描述符只从 exports 推出包名，
        //     未导出的包（modlauncher 内部包）在新描述符里消失，
        //     定义模块时这些类不再归属该模块。
        ModuleDescriptor.Builder b = ModuleDescriptor.newOpenModule(d.name());
        for (ModuleDescriptor.Requires r : d.requires()) {
            b.requires(r);
        }
        for (ModuleDescriptor.Exports e : d.exports()) {
            b.exports(e);
        }
        b.packages(d.packages());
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
     * 官方 CommonClientLaunchHandler 从 libraryDirectory 按 maven 坐标解析两份原版 jar。
     * 坐标拼法经 javap 反汇编核对：findPathForMaven(5 参) 直接转发
     * MavenCoordinateResolver.get，目录 = groupId 按点分段 + artifactId + version，
     * 文件名 = artifactId + "-" + version + "-" + classifier + extension，即
     *   net/minecraft/client/{mc}-{mcp}/client-{mc}-{mcp}-srg.jar
     *   net/minecraft/client/{mc}-{mcp}/client-{mc}-{mcp}-extra.jar
     *
     * M08-005 修复：mcp 戳不再用硬编码兜底，而是从已装安装产物里读
     * libraries/de/oceanlabs/mcp/mcp_config/{mc}-{mcp} 目录名推导（Forge 安装器
     * 写 mcp_config 与 client jar 用的是同一个 version，install_profile.json 里
     * MAPPINGS / MC_SLIM / MC_EXTRA 三条坐标的版本段实测完全一致）。
     * 该值同时用于官方 --mcpVersion 和我们写入的坐标，两边不可能再脱钩。
     *
     * 只认含官方命名 client-{mc}-{mcp}-srg.jar 的目录，避免把本方法历史上
     * 复制出的旧命名副本（client-srg.{mc}-{mcp}.jar）误当成安装产物。
     * 候选 0 个 / 多个按 L4 上抛并给样例，不落死值、不静默跳过（07 补充文档 1.5 节、
     * AGENTS 第四节"版本与降级纪律"）。
     *
     * @param librariesDir libraryDirectory（maven 库根），可为 null
     * @param forgedJar    Forge 补丁产物路径（启动器传入的共享层第一个 jar），可为空
     * @param args         启动参数（含 --mcpVersion / --mcVersion）
     */
    private static String ensureOfficialClientJars(String librariesDir, String forgedJar,
                                                   String[] args) {
        if (librariesDir == null) {
            throw new IllegalStateException(PREFIX + "没有 librariesDir，无法按官方坐标解析原版 jar");
        }
        String mcVersion = requireArgValue(args, "--mcVersion");
        String mcpVersion = installedMcpVersion(librariesDir, mcVersion);
        String given = optionalArgValue(args, "--mcpVersion");
        if (given != null && !given.equals(mcpVersion)) {
            throw new IllegalStateException(PREFIX + "启动参数 --mcpVersion=" + given
                    + " 与已装坐标 " + mcVersion + "-" + mcpVersion + " 不一致");
        }
        String version = mcVersion + "-" + mcpVersion;

        // 官方的两处坐标（官方命名，见上方拼法）
        Path clientRoot = Path.of(librariesDir).resolve("net")
                .resolve("minecraft").resolve("client").resolve(version);
        Path srgTarget = clientRoot.resolve("client-" + version + "-srg.jar");
        Path extraTarget = clientRoot.resolve("client-" + version + "-extra.jar");

        // 原版类只能有一条字节来源：官方 GAME 层解析的 client-srg 必须与我们
        // 共享父用的补丁产物同一份，否则同一批原版类会有两份字节，Forge 房间
        // 加载到的类不带补丁，Fabric 房间拿不到 Forge 补丁字节（11 号文档 2.2/5.1.1）
        // 补丁产物由启动器经 vanillaJar 传入（共享层第一个 jar），不在 librariesDir 里
        Path forged = forgedClientJar(forgedJar);
        if (forged != null) {
            copyOverwrite(forged, srgTarget, "补丁产物");
        } else {
            copyOfficialPair(librariesDir, version, "-srg.jar", srgTarget);
        }
        copyOfficialPair(librariesDir, version, "-extra.jar", extraTarget);
        return mcpVersion;
    }

    /**
     * 从已装安装产物推导目标 mc 版本对应的 mcp 戳（M08-005）
     *
     * 依据：Forge 安装器 install_profile.json 里 MAPPINGS / MC_SLIM / MC_EXTRA
     * 三条坐标共用同一个 "{mc}-{mcp}" 版本段，因此 mcp_config 目录名就是
     * 官方 LibraryFinder 需要的那一份版本段。
     *
     * @param librariesDir maven 库根
     * @param mcVersion    目标游戏版本
     * @return 唯一的 mcp 戳
     * @throws IllegalStateException 候选 0 个或多个（L4，不猜、不兜底）
     */
    private static String installedMcpVersion(String librariesDir, String mcVersion) {
        Path mcpRoot = Path.of(librariesDir).resolve("de")
                .resolve("oceanlabs").resolve("mcp").resolve("mcp_config");
        Path clientRoot = Path.of(librariesDir).resolve("net")
                .resolve("minecraft").resolve("client");
        String prefix = mcVersion + "-";

        Set<String> stamps = new LinkedHashSet<>();
        List<String> samples = new ArrayList<>();
        int rejected = 0;
        if (Files.isDirectory(mcpRoot)) {
            try (Stream<Path> stream = Files.list(mcpRoot)) {
                for (Path dir : stream.toList()) {
                    String name = dir.getFileName().toString();
                    if (!Files.isDirectory(dir) || !name.startsWith(prefix)) {
                        continue;
                    }
                    String stamp = name.substring(prefix.length());
                    if (stamp.isEmpty()) {
                        continue;
                    }
                    // 同一目录必须同时有官方命名的 srg jar，才算真正的安装产物
                    if (!Files.isRegularFile(clientRoot.resolve(name)
                            .resolve("client-" + name + "-srg.jar"))) {
                        rejected++;
                        if (samples.size() < 5) {
                            samples.add(name + "（没有 client-" + name + "-srg.jar）");
                        }
                        continue;
                    }
                    stamps.add(stamp);
                }
            } catch (IOException e) {
                throw new IllegalStateException(PREFIX + "扫描 mcp_config 目录失败: "
                        + mcpRoot, e);
            }
        }

        if (stamps.isEmpty()) {
            throw new IllegalStateException(PREFIX + "找不到 " + mcVersion
                    + " 的已装 mcp 坐标（" + mcpRoot + "），被排除的候选 " + rejected + " 个: "
                    + String.join(" / ", samples)
                    + "；未装 Forge 时不应启动 Forge 房间");
        }
        if (stamps.size() > 1) {
            throw new IllegalStateException(PREFIX + mcVersion + " 的 mcp 坐标有歧义，候选 "
                    + stamps.size() + " 个: " + String.join(" / ", stamps));
        }
        String stamp = stamps.iterator().next();
        System.out.println(PREFIX + "mcp 坐标由安装产物推导: " + mcVersion + "-" + stamp
                + "（被排除候选 " + rejected + " 个）");
        return stamp;
    }

    /**
     * 读启动参数里必填的键值（M08-005：不再给兜底值）
     *
     * @param args 启动参数
     * @param key  参数键，如 --mcVersion
     * @return 参数值
     * @throws IllegalStateException 键缺失（L4，坐标不能靠猜）
     */
    private static String requireArgValue(String[] args, String key) {
        if (args != null) {
            String prefix = key + "=";
            for (String a : args) {
                if (a != null && a.startsWith(prefix)) {
                    return a.substring(prefix.length());
                }
            }
        }
        throw new IllegalStateException(PREFIX + "启动参数缺少 " + key
                + "，官方坐标无法确定");
    }

    /**
     * 读启动参数里可选的键值
     *
     * @param args 启动参数
     * @param key  参数键
     * @return 参数值，未给出时返回 null
     */
    private static String optionalArgValue(String[] args, String key) {
        if (args != null) {
            String prefix = key + "=";
            for (String a : args) {
                if (a != null && a.startsWith(prefix)) {
                    return a.substring(prefix.length());
                }
            }
        }
        return null;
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
     * 覆盖复制到官方坐标
     *
     * M08-005：复制失败属于我们自己写产物失败（L4），上抛而不是打警告继续——
     * 目标写不到官方坐标，官方链必然报缺库，等于把内部错误降级成"运行时再说"。
     * M08-009：写官方坐标走"同目录临时文件 → 大小校验 → 原子移动"，
     * 避免半写入 jar 直接落在官方坐标上。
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
            copyAtomically(src, target);
            System.out.println(PREFIX + "官方客户端 jar 改用" + label + " "
                    + target.getFileName() + " ← " + src.getFileName());
        } catch (IOException e) {
            throw new IllegalStateException(PREFIX + "复制" + label + "到官方坐标失败: "
                    + target, e);
        }
    }

    /**
     * 把源 jar 原子落到目标坐标
     *
     * 复用 AtomicFiles 的"同目录临时文件 → 原子替换"写盘模式（docs/12 B3），
     * 写入后校验大小与源一致，不一致按 L4 抛错（M08-009）。
     *
     * @param src    源 jar
     * @param target 目标坐标
     * @throws IOException 读取 / 写入 / 校验失败
     */
    private static void copyAtomically(Path src, Path target) throws IOException {
        byte[] bytes = Files.readAllBytes(src);
        AtomicFiles.write(target, bytes);
        long written = Files.size(target);
        if (written != bytes.length) {
            throw new IOException("写入后大小不一致: " + target + " 期望 " + bytes.length
                    + " 实际 " + written);
        }
    }

    /**
     * 从同一份已装坐标补齐官方客户端 jar
     *
     * 只认 <versionDir>/client-<versionDir>{suffix} 这一条官方命名产物，
     * 不再"任意版本目录里找第一个匹配"——那种找法会把别的 mc 版本的 jar
     * 补进当前坐标（11 号文档 3.8 节：一条链只有一个命名空间）。
     * 缺失按 L4 上抛。
     *
     * @param librariesDir maven 库根
     * @param version      版本段 {mc}-{mcp}
     * @param suffix       文件名后缀（-srg.jar / -extra.jar）
     * @param target       官方坐标目标
     */
    private static void copyOfficialPair(String librariesDir, String version,
                                         String suffix, Path target) {
        if (Files.isRegularFile(target)) {
            return;
        }
        Path src = Path.of(librariesDir).resolve("net").resolve("minecraft")
                .resolve("client").resolve(version).resolve("client-" + version + suffix);
        if (!Files.isRegularFile(src)) {
            throw new IllegalStateException(PREFIX + "已装坐标里没有 " + src.getFileName()
                    + "（" + src.getParent() + "）");
        }
        try {
            copyAtomically(src, target);
            System.out.println(PREFIX + "补齐官方客户端 jar " + target.getFileName()
                    + " ← " + src.getFileName());
        } catch (IOException e) {
            throw new IllegalStateException(PREFIX + "补齐官方客户端 jar 失败: " + target, e);
        }
    }
}
