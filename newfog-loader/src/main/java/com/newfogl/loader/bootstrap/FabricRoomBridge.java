package com.newfogl.loader.bootstrap;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * FabricRoomBridge - 把官方 fabric-loader 装进 Fabric 房间的启动桥
 *
 * 文档依据：11 号文档 2.6 节路线甲（另一家做兼容层）、3.1 节（加载器放房间层）
 *
 * 职责：
 *   · 为 Fabric 房间建一个"能看到 fabric-loader 的子加载器"
 *   · 用反射把参数交给那个加载器里的 FabricRoomLoader（官方加载器驱动）
 *
 * 不负责：
 *   · 加载器的任何加载逻辑（发现、依赖解析、入口调用全在官方实现里）
 *   · 类加载与 Mixin（由房间类加载器与 Mixin 引擎负责）
 *
 * 为什么需要子加载器：
 *   · FabricRoomLoader 直接引用 net.fabricmc.loader.impl.*，这些类型住在
 *     Fabric 房间自己的 fabric-loader jar 里，系统类加载器看不见
 *   · 本文件所在的包（com.newfogl.*）是父优先，若把转接类放在这里，
 *     会被系统类加载器定义，链接时就找不到 fabric-loader 的类型
 *   · 因此转接类放在 newfogl.fabricroom 前缀下，由这里用子优先的
 *     类加载器从 newfog-loader.jar 里定义
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricRoomBridge {

    /** 转接实现类；只以字符串引用，避免系统类加载器提前链接它 */
    private static final String ADAPTER_CLASS = "newfogl.fabricroom.FabricRoomLoader";

    /** 转接类所在的前缀：这个前缀只能由子加载器定义 */
    private static final String ADAPTER_PREFIX = "newfogl.fabricroom.";

    private static final String PREFIX = "[NewFog] ";

    /** 已装载的转接类；为空表示还没准备 */
    private static Class<?> adapter;

    private FabricRoomBridge() {
    }

    /**
     * 准备官方加载器：发现模组、解析依赖、冻结入口表
     *
     * @param roomEnv 房间类加载器
     * @param params  参数表，键见 newfogl.fabricroom.FabricRoomLoader
     */
    public static void prepare(ClassLoader roomEnv, Map<String, Object> params) {
        Class<?> type = adapterClass(roomEnv);
        try {
            Method method = type.getMethod("prepare", Map.class);
            method.invoke(null, params);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("官方 Fabric 加载器准备失败", cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("官方 Fabric 加载器准备失败（反射调用）", e);
        }
        adapter = type;
    }

    /**
     * 跑一个入口阶段
     *
     * @param phase preLaunch / main / client
     */
    public static void invoke(String phase) {
        if (adapter == null) {
            throw new IllegalStateException("官方 Fabric 加载器尚未准备，无法调用入口: " + phase);
        }
        try {
            Method method = adapter.getMethod("invoke", String.class);
            method.invoke(null, phase);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("官方 Fabric 入口阶段失败: " + phase, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("官方 Fabric 入口阶段失败（反射调用）: " + phase, e);
        }
    }

    /**
     * 是否已准备
     */
    public static boolean isReady() {
        return adapter != null;
    }

    /**
     * 取得（并按需定义）转接类
     *
     * @param roomEnv 房间类加载器
     * @return 转接类
     */
    private static Class<?> adapterClass(ClassLoader roomEnv) {
        if (adapter != null) {
            return adapter;
        }
        URL location = codeSource();
        ClassLoader loader = new AdapterClassLoader(location, roomEnv);
        try {
            Class<?> type = Class.forName(ADAPTER_CLASS, true, loader);
            System.out.println(PREFIX + "Fabric 房间已切到官方加载器（转接加载器 " + loader + "）");
            return type;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("转接类不存在: " + ADAPTER_CLASS, e);
        }
    }

    /**
     * 本加载器 jar（或类目录）的位置
     *
     * @return 代码源 URL
     */
    private static URL codeSource() {
        java.security.CodeSource source = FabricRoomBridge.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalStateException("取不到 newfog-loader 的代码源，无法装载官方加载器转接类");
        }
        URL location = source.getLocation();
        try {
            Path path = Path.of(location.toURI());
            if (!Files.exists(path)) {
                throw new IllegalStateException("代码源不存在: " + path);
            }
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("代码源路径非法: " + location, e);
        }
        return location;
    }

    /**
     * 转接类加载器：只对 newfogl.fabricroom.* 子优先，其余全部交给房间
     */
    private static final class AdapterClassLoader extends URLClassLoader {

        static {
            registerAsParallelCapable();
        }

        AdapterClassLoader(URL location, ClassLoader parent) {
            super(new URL[]{location}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
                throws ClassNotFoundException {
            if (!name.startsWith(ADAPTER_PREFIX)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    loaded = findClass(name);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }

        @Override
        public String toString() {
            return "NewFogFabricAdapterLoader";
        }
    }
}
