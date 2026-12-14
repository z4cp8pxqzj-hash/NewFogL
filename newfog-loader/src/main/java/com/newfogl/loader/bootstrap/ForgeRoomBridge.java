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
 *   · 官方 jar 只作 module path，由回到 ForgeRoomLoader 用自建 BOOT ModuleLayer
 *     定义（模块描述符重建成 open 模块），不挂在系统类加载器上
 *   · 启动器通过 -Dnewfogl.forgeModulePath 传入模块路径，游戏 -cp 中不含它们，
 *     避免同一份类既在 BOOT 层又在 app 类路径而产生类型身份冲突
 *
 * 不负责：
 *   · ModLauncher 的任何驱动逻辑（层构建、FML、ModLoader 全在官方实现里）
 *   · Mixin（统一由 NewFog 的 MixinEngine 接管，官方 Mixin 服务被屏蔽）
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
     * 提前解析转接实现类
     *
     * 让"Forge 官方链不可用"在进入房间接线前就暴露，而不是等到 Mixin
     * 登记完才炸。
     */
    public static void ensureReady() {
        try {
            Class.forName(ADAPTER_CLASS, true, ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("找不到 Forge 房间转接实现: " + ADAPTER_CLASS, e);
        }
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
