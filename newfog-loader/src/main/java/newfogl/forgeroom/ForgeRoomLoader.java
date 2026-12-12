package newfogl.forgeroom;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.ModuleLayerHandler;
import cpw.mods.modlauncher.Environment;
import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.ArgumentHandler;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.api.ITransformationService;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ForgeRoomLoader - 用官方 ModLauncher + FML 驱动 Forge 房间
 *
 * 文档依据：官方 cpw.mods.modlauncher.Launcher.run 的完整启动序列
 *
 * 职责：
 *   · 反射 new Launcher()（私有构造器，构造器第一行就 putstatic INSTANCE=this）
 *   · 复制官方 run() 的驱动序列：discoverServices → initializeTransformationServices
 *     → buildLayer(PLUGIN) → triggerScanCompletion → buildLayer(GAME)
 *     → initialiseServiceTransformers → offerScanResultsToPlugins
 *   · 构造 GAME 层的 ModuleLayer，喂给 FMLLoader.beforeStart
 *   · 用官方 ModLoader 的 gatherAndInitializeMods / loadMods / finishMods 初始化模组
 *
 * 不负责：
 *   · 把 Forge 支持 jar 追加到系统类加载器（BOOT 层 SPI 的可见性前提，见 ForgeRoomBridge）
 *   · 原版主类的拉起（由 GameBootstrap 用官方客户端主类触发）
 *   · 类加载与 Mixin（ModLauncher 自带的 TransformingClassLoader 负责变换）
 *
 * 关键架构约束：
 *   · LaunchPluginHandler.<init> 用 ServiceLoader.load(BOOT层, ILaunchPluginService)
 *     找 accesstransformer / eventbus / runtimedistcleaner 三个插件，所以这些 jar
 *     必须对 BOOT 层可见 —— 由 ForgeRoomBridge 在 new Launcher() 之前把它们追加到
 *     系统类加载器，否则 ServiceLoader 找不到插件，FML.onInitialLoad 会校验失败
 *   · FML 内部大量 getstatic Launcher.INSTANCE + blackboard()，构造 Launcher 时
 *     INSTANCE 已自动赋值
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ForgeRoomLoader {

    /** 参数键：Forge 版本号 */
    public static final String FORGE_VERSION = "forgeVersion";
    /** 参数键：Minecraft 版本号 */
    public static final String MC_VERSION = "mcVersion";
    /** 参数键：原版（Forge 基座）jar 绝对路径，加入 GAME 层 */
    public static final String VANILLA_JAR = "vanillaJar";
    /** 参数键：模组目录（FML 从这里扫描模组） */
    public static final String MODS_DIR = "modsDir";
    /** 参数键：游戏目录 */
    public static final String GAME_DIR = "gameDir";
    /** 参数键：maven 库目录（官方 LibraryFinder 从这里解析 client-srg/extra 等 jar） */
    public static final String LIBRARIES_DIR = "librariesDir";
    /** 参数键：启动参数（含 modlauncher / forgeclient / --gameDir 等） */
    public static final String ARGS = "args";

    private static final String PREFIX = "[NewFog/Forge] ";

    private ForgeRoomLoader() {
    }

    /**
     * 房间化准备：只做到"官方扫描 + GAME 层 + TransformingClassLoader"，
     * 不调用 launchService.launch，也不 beforeStart；返回产物供调用方接线。
     *
     * GAME 层只装模组 jar，不加原版基座（原版类交共享父），
     * 因此本方法产出的 TCL 需要调用方 setFallbackClassLoader(共享父)。
     *
     * @param params 参数表，见本类常量
     * @return 准备阶段产出的官方对象
     */
    public static ForgeRoomContext prepareRoom(Map<String, Object> params) {
        require(params, MC_VERSION);
        require(params, VANILLA_JAR);
        String modsDir = params.get(MODS_DIR) instanceof String
                ? (String) params.get(MODS_DIR) : null;
        String gameDir = params.get(GAME_DIR) instanceof String
                ? (String) params.get(GAME_DIR) : null;
        String librariesDir = params.get(LIBRARIES_DIR) instanceof String
                ? (String) params.get(LIBRARIES_DIR) : null;
        String[] args = params.get(ARGS) instanceof String[]
                ? (String[]) params.get(ARGS) : new String[0];

        if (librariesDir != null) {
            System.setProperty("libraryDirectory", librariesDir);
        }
        ensureOfficialClientJars(librariesDir, args);
        args = withArg(args, "--modsFolder", modsDir);
        args = withArg(args, "--gameDir", gameDir);

        Launcher launcher = newLauncher();
        ArgumentHandler argumentHandler = field(launcher, "argumentHandler", ArgumentHandler.class);
        Object servicesHandler = field(launcher, "transformationServicesHandler", Object.class);
        Environment environment = field(launcher, "environment", Environment.class);
        Object nameMapping = field(launcher, "nameMappingServiceHandler", Object.class);
        ModuleLayerHandler moduleLayerHandler =
                field(launcher, "moduleLayerHandler", ModuleLayerHandler.class);
        LaunchPluginHandler launchPlugins =
                field(launcher, "launchPlugins", LaunchPluginHandler.class);

        Object discoveryData = call(argumentHandler, "setArgs", Object.class, (Object) args);
        call(servicesHandler, "discoverServices", void.class, discoveryData);

        @SuppressWarnings("unchecked")
        List<ITransformationService.Resource> initResources =
                (List<ITransformationService.Resource>) call(
                        servicesHandler, "initializeTransformationServices",
                        List.class, argumentHandler, environment, nameMapping);

        Map<IModuleLayerManager.Layer, List<ITransformationService.Resource>> byLayer =
                initResources.stream().collect(Collectors.groupingBy(
                        r -> r.target() == null ? IModuleLayerManager.Layer.GAME : r.target()));
        List<ITransformationService.Resource> pluginResources =
                byLayer.getOrDefault(IModuleLayerManager.Layer.PLUGIN, List.of());
        addToLayer(moduleLayerHandler, IModuleLayerManager.Layer.PLUGIN, pluginResources);
        call(moduleLayerHandler, "buildLayer", void.class, IModuleLayerManager.Layer.PLUGIN);

        @SuppressWarnings("unchecked")
        List<ITransformationService.Resource> completeResources =
                (List<ITransformationService.Resource>) call(
                        servicesHandler, "triggerScanCompletion", List.class, moduleLayerHandler);
        Map<IModuleLayerManager.Layer, List<ITransformationService.Resource>> gameLayerGroup =
                completeResources.stream().collect(Collectors.groupingBy(
                        r -> r.target() == null ? IModuleLayerManager.Layer.GAME : r.target()));
        List<ITransformationService.Resource> gameResources =
                gameLayerGroup.getOrDefault(IModuleLayerManager.Layer.GAME, List.of());

        // 房间化：GAME 层只装模组 jar，不加原版基座（原版交共享父 + 变换管线）
        addToLayer(moduleLayerHandler, IModuleLayerManager.Layer.GAME, gameResources);
        call(moduleLayerHandler, "buildLayer", void.class, IModuleLayerManager.Layer.GAME);

        call(servicesHandler, "initialiseServiceTransformers", void.class);
        List<SecureJar> allJars = new ArrayList<>();
        for (ITransformationService.Resource res : pluginResources) {
            res.resources().forEach(allJars::add);
        }
        for (ITransformationService.Resource res : gameResources) {
            res.resources().forEach(allJars::add);
        }
        call(launchPlugins, "offerScanResultsToPlugins", void.class, allJars);

        Object launchService = field(launcher, "launchService", Object.class);
        call(launchService, "validateLaunchTarget", void.class, argumentHandler);
        Object builder = call(launchService, "identifyTransformationTargets",
                Object.class, argumentHandler);
        Object tcl = call(servicesHandler, "buildTransformingClassLoader",
                Object.class, launchPlugins, builder, environment, moduleLayerHandler);

        java.util.Optional<?> gameLayerOpt =
                (java.util.Optional<?>) call(moduleLayerHandler, "getLayer",
                        java.util.Optional.class, IModuleLayerManager.Layer.GAME);
        ModuleLayer gameLayer = (ModuleLayer) gameLayerOpt.orElseThrow(
                () -> new IllegalStateException("GAME 层不存在，无法接线 Forge 房间"));

        return new ForgeRoomContext(launcher, argumentHandler, environment, moduleLayerHandler,
                launchPlugins, (cpw.mods.modlauncher.TransformingClassLoader) tcl,
                gameLayer, launchService);
    }

    /**
     * 房间化启动：准备官方扫描产物 → 接线共享父 fallback 与 Forge 变换管线 →
     * FMLLoader.beforeStart，然后返回。不 launch、不阻塞到游戏退出，
     * 主类由 NewFog 拉起（11 号文档 2.7：启动链由 NewFog 独占）。
     *
     * @param params       参数表
     * @param sharedParent 共享父加载器（原版类定义归属，TCL 的 fallback）
     * @param pipelineSink 接收构建好的 Forge 变换管线（调用方注入共享父）；可为空
     * @return 准备阶段产物（含官方 TCL / GAME 层）
     */
    /**
     * 房间化启动：准备官方扫描产物 → 接线共享父 fallback 与 Forge 变换管线 →
     * FMLLoader.beforeStart，然后返回。不 launch、不阻塞到游戏退出，
     * 主类由 NewFog 拉起（11 号文档 2.7：启动链由 NewFog 独占）。
     *
     * @param params       参数表
     * @param sharedParent 共享父加载器（原版类定义归属，TCL 的 fallback）
     * @return 准备阶段产物（含官方 TCL / GAME 层）
     */
    public static ForgeRoomContext startRoom(Map<String, Object> params, ClassLoader sharedParent) {
        ForgeRoomContext ctx = prepareRoom(params);
        cpw.mods.modlauncher.TransformingClassLoader tcl = ctx.transformingClassLoader();
        // 原版类不在 GAME 层，TCL 的 fallback 落到共享父
        tcl.setFallbackClassLoader(sharedParent);

        // 收集官方 launch plugin（AT / DistCleaner 等），接进共享父的变换管线
        List<cpw.mods.modlauncher.serviceapi.ILaunchPluginService> plugins =
                extractLaunchPlugins(ctx.launchPlugins());
        ForgeTransformPipeline pipeline = new ForgeTransformPipeline(true, plugins);
        // coremod 产物（CoreModEngine 在官方扫描阶段已产出）：接入管线
        pipeline.setCoremodTransformers(extractCoremodTransformers());
        try {
            Method m = sharedParent.getClass().getMethod(
                    "setForgePipeline", ForgeTransformPipeline.class);
            m.invoke(sharedParent, pipeline);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("注入 Forge 变换管线到共享父失败", e);
        }

        // FML 进入 beforeStart：初始化模组加载状态，之后由 NewFog 拉起主类
        net.minecraftforge.fml.loading.FMLLoader.beforeStart(ctx.gameLayer());
        Thread.currentThread().setContextClassLoader(tcl);
        return ctx;
    }

    /**
     * 驱动官方 FML 的 ModLoader 完成 @Mod 的收集、构造与载入。
     *
     * 说明：按官方 1.20.1 的三段式（gatherAndInitializeMods / loadMods / finishMods）
     * 反射调用。不同 Forge 版本签名可能不同，找不到同名方法时明确报错，
     * 需按实际 Forge 版本适配，不静默跳过。
     *
     * @param ctx 房间准备产物（含官方 TCL 与 GAME 层）
     */
    public static void initMods(ForgeRoomContext ctx) {
        // 按官方 1.20.1 真实签名驱动 ModLoader：
        //   gatherAndInitializeMods / loadMods / finishMods
        //     (ModWorkManager.DrivenExecutor, Executor, Runnable)
        net.minecraftforge.fml.ModWorkManager.DrivenExecutor sync =
                net.minecraftforge.fml.ModWorkManager.syncExecutor();
        java.util.concurrent.Executor parallel =
                net.minecraftforge.fml.ModWorkManager.parallelExecutor();
        Runnable noop = () -> { };
        net.minecraftforge.fml.ModLoader.get().gatherAndInitializeMods(sync, parallel, noop);
        net.minecraftforge.fml.ModLoader.get().loadMods(sync, parallel, noop);
        net.minecraftforge.fml.ModLoader.get().finishMods(sync, parallel, noop);
        System.out.println(PREFIX + "官方 ModLoader 已完成 Forge 模组初始化");
    }

    /**
     * 取官方扫描阶段产出的 coremod 变换器
     *
     * 官方 {@code FMLLoader.getCoreModProvider()} 返回 {@code ICoreModProvider}，
     * 其 {@code getCoreModTransformers()} 就是 coremod 产出的 ITransformer 列表。
     *
     * @return coremod 变换器；未初始化或无 coremod 时返回空列表
     */
    private static List<cpw.mods.modlauncher.api.ITransformer<?>> extractCoremodTransformers() {
        net.minecraftforge.forgespi.coremod.ICoreModProvider provider =
                net.minecraftforge.fml.loading.FMLLoader.getCoreModProvider();
        if (provider == null) {
            return List.of();
        }
        List<cpw.mods.modlauncher.api.ITransformer<?>> out = provider.getCoreModTransformers();
        return out == null ? List.of() : out;
    }

    /**
     * 从官方 LaunchPluginHandler 中取出已发现的 launch plugin 服务
     *
     * @param handler 官方 LaunchPluginHandler
     * @return 服务列表（AT / DistCleaner 等）；取不到时抛出，不静默降级
     */
    @SuppressWarnings("unchecked")
    private static List<cpw.mods.modlauncher.serviceapi.ILaunchPluginService> extractLaunchPlugins(
            LaunchPluginHandler handler) {
        try {
            Field f = LaunchPluginHandler.class.getDeclaredField("plugins");
            f.setAccessible(true);
            Object v = f.get(handler);
            if (v instanceof Map<?, ?>) {
                List<cpw.mods.modlauncher.serviceapi.ILaunchPluginService> out = new ArrayList<>();
                for (Object o : ((Map<?, ?>) v).values()) {
                    if (o instanceof cpw.mods.modlauncher.serviceapi.ILaunchPluginService) {
                        out.add((cpw.mods.modlauncher.serviceapi.ILaunchPluginService) o);
                    }
                }
                return out;
            }
            return List.of();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取官方 LaunchPluginHandler.plugins 失败", e);
        }
    }

    /**
     * 反射 new Launcher()：私有构造器
     */
    private static Launcher newLauncher() {
        try {
            Constructor<Launcher> ctor = Launcher.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("反射构造 Launcher 失败", e);
        }
    }

    /**
     * 读私有字段
     */
    @SuppressWarnings("unchecked")
    private static <T> T field(Object owner, String name, Class<T> type) {
        try {
            Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 Launcher 私有字段失败: " + name, e);
        }
    }

    /**
     * 调用包私有/私有方法（含数组类型参数的重载规避）
     */
    private static Object call(Object owner, String name, Class<?> returnType, Object... args) {
        try {
            Method m = owner.getClass().getDeclaredMethod(name, paramTypes(args));
            m.setAccessible(true);
            return m.invoke(owner, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("调用 ModLauncher 内部方法失败: " + name, e);
        }
    }

    private static Class<?>[] paramTypes(Object... args) {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof String[]) {
                types[i] = String[].class;
            } else if (a instanceof IModuleLayerManager.Layer) {
                types[i] = IModuleLayerManager.Layer.class;
            } else if (a instanceof List<?>) {
                types[i] = List.class;
            } else if (a instanceof IModuleLayerManager) {
                types[i] = IModuleLayerManager.class;
            } else if (a == null) {
                types[i] = Object.class;
            } else {
                types[i] = a.getClass();
            }
        }
        return types;
    }

    /**
     * 把一组 Resource 的 jar 加进指定层
     */
    private static void addToLayer(ModuleLayerHandler handler, IModuleLayerManager.Layer layer,
                                   List<ITransformationService.Resource> resources) {
        try {
            Method add = ModuleLayerHandler.class.getDeclaredMethod("addToLayer",
                    IModuleLayerManager.Layer.class, SecureJar.class);
            add.setAccessible(true);
            for (ITransformationService.Resource res : resources) {
                for (SecureJar jar : res.resources()) {
                    add.invoke(handler, layer, jar);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("addToLayer 失败", e);
        }
    }

    private static String require(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalStateException("Forge 房间参数缺失: " + key);
        }
        return (String) value;
    }

    /**
     * 把 "--键=值" 形式的参数补进参数数组；已有同键则跳过
     *
     * @param args 原参数数组
     * @param key  键，含前缀 "--"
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
     * @param args         启动参数（含 --mcpVersion / --mcVersion）
     */
    private static void ensureOfficialClientJars(String librariesDir, String[] args) {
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

        // 从部署里找现成的 srg/extra jar，找到就复制到官方坐标
        copyFirstMatching(librariesDir, "-srg.jar", srgTarget);
        copyFirstMatching(librariesDir, "-extra.jar", extraTarget);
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

    private static String argValue(String[] args, String key, String def) {
        String prefix = key + "=";
        for (String a : args) {
            if (a != null && a.startsWith(prefix)) {
                String v = a.substring(prefix.length());
                if (!v.isEmpty()) {
                    return v;
                }
            }
        }
        return def;
    }
}
