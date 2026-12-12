package newfogl.forgeroom;

import cpw.mods.modlauncher.ArgumentHandler;
import cpw.mods.modlauncher.Environment;
import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.ModuleLayerHandler;
import cpw.mods.modlauncher.TransformingClassLoader;

/**
 * ForgeRoomContext - Forge 房间"准备阶段"产出的官方对象集合
 *
 * 文档依据：11 号文档 3.11 节、5.1.1 节（交付顺序第 3~5 项）
 *
 * 用途：
 *   · 由 ForgeRoomLoader.prepareRoom() 返回，承载官方 ModLauncher 在房间化路径下
 *     已经建好的对象：Launcher、Environment、PLUGIN/GAME 层、LaunchPluginHandler、
 *     以及官方 buildTransformingClassLoader 产出的 TransformingClassLoader
 *   · 调用方据此接线 ForgeEnvironment / ForgeModuleLayerManager，并把共享父设为
 *     TCL 的 fallback，随后由 NewFog 拉起主类（不再走 launchService.launch）
 *
 * 说明：
 *   · 所有字段都是"准备阶段已完成"的产物；本类不做任何驱动逻辑
 */
public final class ForgeRoomContext {

    private final Launcher launcher;
    private final ArgumentHandler argumentHandler;
    private final Environment environment;
    private final ModuleLayerHandler moduleLayerHandler;
    private final LaunchPluginHandler launchPlugins;
    private final TransformingClassLoader transformingClassLoader;
    private final ModuleLayer gameLayer;
    private final Object launchService;

    public ForgeRoomContext(Launcher launcher,
                            ArgumentHandler argumentHandler,
                            Environment environment,
                            ModuleLayerHandler moduleLayerHandler,
                            LaunchPluginHandler launchPlugins,
                            TransformingClassLoader transformingClassLoader,
                            ModuleLayer gameLayer,
                            Object launchService) {
        this.launcher = launcher;
        this.argumentHandler = argumentHandler;
        this.environment = environment;
        this.moduleLayerHandler = moduleLayerHandler;
        this.launchPlugins = launchPlugins;
        this.transformingClassLoader = transformingClassLoader;
        this.gameLayer = gameLayer;
        this.launchService = launchService;
    }

    public Launcher launcher() {
        return launcher;
    }

    public ArgumentHandler argumentHandler() {
        return argumentHandler;
    }

    public Environment environment() {
        return environment;
    }

    public ModuleLayerHandler moduleLayerHandler() {
        return moduleLayerHandler;
    }

    public LaunchPluginHandler launchPlugins() {
        return launchPlugins;
    }

    public TransformingClassLoader transformingClassLoader() {
        return transformingClassLoader;
    }

    public ModuleLayer gameLayer() {
        return gameLayer;
    }

    public Object launchService() {
        return launchService;
    }
}
