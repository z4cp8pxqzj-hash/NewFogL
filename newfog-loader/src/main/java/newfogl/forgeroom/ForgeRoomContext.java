package newfogl.forgeroom;

/**
 * ForgeRoomContext - Forge 房间"准备阶段"产出的官方对象集合
 *
 * 文档依据：11 号文档 3.11 节、5.1.1 节（交付顺序第 3~5 项）
 *
 * 用途：
 *   · 由 ForgeRoomLoader.prepareRoom() 返回，承载官方 ModLauncher 在房间化路径下
 *     已经建好的对象：Launcher、Environment、PLUGIN/GAME 层、LaunchPluginHandler、
 *     以及官方 buildTransformingClassLoader 产出的 TransformingClassLoader、
 *     已挂到共享父的 Forge 变换件管线
 *   · 调用方据此接线共享父 fallback，随后由 NewFog 拉起主类
 *
 * 说明：
 *   · 所有官方对象一律以 Object 保存、ModuleLayer 使用 JDK 类型。
 *     本类由系统类加载器加载时不能链接任何官方 jar（官方类住在自建 BOOT
 *     ModuleLayer 的类加载器里），调用方通过反射操作这些句柄
 *   · 所有字段都是"准备阶段已完成"的产物；本类不做任何驱动逻辑
 */
public final class ForgeRoomContext {

    private final Object launcher;
    private final Object argumentHandler;
    private final Object environment;
    private final Object moduleLayerHandler;
    private final Object launchPlugins;
    private final Object transformingClassLoader;
    private final ModuleLayer gameLayer;
    private final Object launchService;
    private final ClassLoader bootLoader;
    private final Object layerPlugin;
    private final Object layerGame;
    private final Object forgePipeline;

    public ForgeRoomContext(Object launcher,
                            Object argumentHandler,
                            Object environment,
                            Object moduleLayerHandler,
                            Object launchPlugins,
                            Object transformingClassLoader,
                            ModuleLayer gameLayer,
                            Object launchService,
                            ClassLoader bootLoader,
                            Object layerPlugin,
                            Object layerGame,
                            Object forgePipeline) {
        this.launcher = launcher;
        this.argumentHandler = argumentHandler;
        this.environment = environment;
        this.moduleLayerHandler = moduleLayerHandler;
        this.launchPlugins = launchPlugins;
        this.transformingClassLoader = transformingClassLoader;
        this.gameLayer = gameLayer;
        this.launchService = launchService;
        this.bootLoader = bootLoader;
        this.layerPlugin = layerPlugin;
        this.layerGame = layerGame;
        this.forgePipeline = forgePipeline;
    }

    public Object launcher() {
        return launcher;
    }

    public Object argumentHandler() {
        return argumentHandler;
    }

    public Object environment() {
        return environment;
    }

    public Object moduleLayerHandler() {
        return moduleLayerHandler;
    }

    public Object launchPlugins() {
        return launchPlugins;
    }

    public Object transformingClassLoader() {
        return transformingClassLoader;
    }

    public ModuleLayer gameLayer() {
        return gameLayer;
    }

    public Object launchService() {
        return launchService;
    }

    public ClassLoader bootLoader() {
        return bootLoader;
    }

    public Object layerPlugin() {
        return layerPlugin;
    }

    public Object layerGame() {
        return layerGame;
    }

    /**
     * Forge 变换件管线（由 BOOT 侧子加载器定义的 ForgeTransformPipeline 实例）
     *
     * 说明：只能以 Object 保存 —— 管线类直接 import 官方类型，必须在 BOOT 侧
     * 类型空间里链接；本类由系统类加载器加载，声明它的类型会链接失败
     * （11 号文档 3.11 节）
     */
    public Object forgePipeline() {
        return forgePipeline;
    }
}
