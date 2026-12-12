package com.newfogl.loader.bootstrap;

import java.lang.reflect.Method;
import java.util.Map;

/**
 * ForgeRoomBridge - 把官方 ModLauncher + FML 装进 Forge 房间的启动桥
 *
 * 文档依据：11 号文档 2.6 节路线甲（另一家做兼容层）
 *
 * 职责：
 *   · 用反射把参数交给系统类加载器里的 ForgeRoomLoader（官方 ModLauncher 驱动）
 *
 * 关于 Forge 官方 jar 的可见性：
 *   · LaunchPluginHandler.<init> 用 ServiceLoader.load(BOOT层, ILaunchPluginService)
 *     找 accesstransformer / eventbus / runtimedistcleaner 三个启动插件
 *   · BOOT 层 = ModuleLayerHandler.class.getModule().getLayer()，当 Launcher 由系统
 *     类加载器加载时，该层就是系统 app classpath 所在的层
 *   · 因此 Forge 支持 jar 必须已在系统/应用类路径里，BOOT 层 SPI 才能发现插件
 *   · 这些 jar 已由 GameProcessLauncher.appendForgeOfficialCp 在发车前预置进游戏
 *     进程 -cp（JDK21 的 AppClassLoader 继承 BuiltinClassLoader，运行期追加
 *     addURL / Unsafe 改 ucp.path 均无效，只能靠启动时 -cp 预置），
 *     这里不再做任何运行期追加
 *
 * 不负责：
 *   · ModLauncher 的任何驱动逻辑（层构建、FML、ModLoader 全在官方实现里）
 *   · 类加载与 Mixin（由官方 TransformingClassLoader 负责变换）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ForgeRoomBridge {

    /** 转接实现类；只以字符串引用，避免系统类加载器提前链接它 */
    private static final String ADAPTER_CLASS = "newfogl.forgeroom.ForgeRoomLoader";

    private ForgeRoomBridge() {
    }

    /**
     * 房间化启动：交给系统类加载器里的 ForgeRoomLoader.startRoom，
     * 只准备官方扫描产物并接线（TCL fallback=共享父、Forge 变换管线），
     * 不 launch；主类由 NewFog 拉起（11 号文档 2.7：启动链独占）。
     *
     * @param params       参数表，键见 ForgeRoomLoader 常量
     * @param sharedParent 共享父加载器（原版类定义归属）
     * @return 官方准备产物（ForgeRoomContext，以 Object 返回避免提前链接）
     */
    public static Object startRoom(Map<String, Object> params, ClassLoader sharedParent) {
        try {
            Class<?> type = Class.forName(ADAPTER_CLASS, true,
                    ClassLoader.getSystemClassLoader());
            Method method = type.getMethod("startRoom", Map.class, ClassLoader.class);
            return method.invoke(null, params, sharedParent);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("Forge 房间启动失败", cause);
        }
    }

    /**
     * 从 ForgeRoomContext 取官方 TransformingClassLoader（作为房间类加载器）
     *
     * @param context ForgeRoomLoader.startRoom 的返回值
     * @return 官方 TransformingClassLoader
     */
    public static ClassLoader roomClassLoader(Object context) {
        if (context == null) {
            throw new IllegalStateException("Forge 房间上下文为空");
        }
        try {
            Method m = context.getClass().getMethod("transformingClassLoader");
            return (ClassLoader) m.invoke(context);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("读取 Forge 房间类加载器失败", cause);
        }
    }

    /**
     * 驱动官方 ModLoader 初始化 Forge 模组
     *
     * @param context ForgeRoomLoader.startRoom 的返回值
     */
    public static void initMods(Object context) {
        if (context == null) {
            return;
        }
        try {
            Class<?> type = Class.forName(ADAPTER_CLASS, true,
                    ClassLoader.getSystemClassLoader());
            Class<?> ctxType = Class.forName("newfogl.forgeroom.ForgeRoomContext", true,
                    ClassLoader.getSystemClassLoader());
            Method method = type.getMethod("initMods", ctxType);
            method.invoke(null, context);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("驱动 Forge ModLoader 失败", cause);
        }
    }

}
