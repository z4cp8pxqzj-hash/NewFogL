package com.newfogl.loader.sandbox;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

/**
 * NewFogSandboxClassLoader - 沙盒类加载器
 *
 * 文档依据：03 号文档（mod加载器开发文档）10.2 节
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *   · 加载器（Java 21）只负责规划沙盒，写进 newfog-rules.json
 *   · 游戏进程（Java 17）启动后读 JSON，为每个沙盒创建本类
 *   · 加载器侧不会调用本类，但代码写在这里，等游戏进程侧直接用
 *
 * 职责：
 *   · 隔离不同加载器的模组类
 *   · 核心类（net.minecraft.*）父优先，其他类子优先
 *
 * 沙盒层级（父 → 子）：
 *   App ClassLoader
 *       ↑
 *   MC 原版类加载器
 *       ↑
 *   Loader 核心类加载器
 *       ↑
 *   【沙盒隔离墙】
 *       ↑
 *   前置库类加载器
 *       ↑
 *   模组类加载器（本类）
 *
 * 命名规则：
 *   NewFogSandboxClassLoader-Forge-1
 *   NewFogSandboxClassLoader-NeoForge-1
 *   NewFogSandboxClassLoader-Fabric-1
 */
public class NewFogSandboxClassLoader extends URLClassLoader {

    /** 父优先的包前缀（核心类，不能隔离） */
    private static final String[] PARENT_FIRST_PREFIXES = {
            "java.",
            "javax.",
            "sun.",
            "jdk.",
            "net.minecraft.",
            "net.minecraftforge.",
            "net.neoforged.",
            // 只把加载器 API 桩交给父加载器；fabric-api 的 net.fabricmc.fabric.*
            // 必须留在沙盒里子优先，否则 mods 里的 fabric-api jar 永远加载不到
            "net.fabricmc.api.",
            "net.fabricmc.loader.api.",
            "org.spongepowered.asm."
    };

    private final String sandboxName;
    private final List<String> loadedClasses;

    public NewFogSandboxClassLoader(String sandboxName,
                                    URL[] urls,
                                    ClassLoader parent) {
        super(urls, parent);
        this.sandboxName = sandboxName;
        this.loadedClasses = new ArrayList<>();
    }

    public String getSandboxName() {
        return sandboxName;
    }

    /**
     * 本沙盒自己加载的类列表（调试用）
     */
    public List<String> getLoadedClasses() {
        return loadedClasses;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {

        synchronized (getClassLoadingLock(name)) {

            // 1. 已经加载过 → 直接返回
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                if (resolve) resolveClass(loaded);
                return loaded;
            }

            // 2. 核心类 → 父优先，保证全局唯一
            if (isParentFirst(name)) {
                return super.loadClass(name, resolve);
            }

            // 3. 其他类 → 子优先，本沙盒先找
            try {
                Class<?> c = findClass(name);
                loadedClasses.add(name);
                if (resolve) resolveClass(c);
                return c;
            } catch (ClassNotFoundException e) {
                // 4. 本沙盒没有 → 交给父加载器
                return super.loadClass(name, resolve);
            }
        }
    }

    /**
     * 判断某个类名是否应该父优先
     */
    private boolean isParentFirst(String className) {
        for (String prefix : PARENT_FIRST_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return sandboxName;
    }
}