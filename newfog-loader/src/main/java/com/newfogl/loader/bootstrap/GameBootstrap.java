package com.newfogl.loader.bootstrap;

import com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader;
import com.newfogl.loader.sandbox.NewFogSharedClassLoader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GameBootstrap - 游戏进程内的引导入口
 *
 * 文档依据：03 号文档 11.2 节（沙盒隔离）、12.3 节（拉起游戏）、04 号文档 13.8 节（环境缺失处理）
 *
 * 职责：
 *   · 在游戏主类之前运行，按部署区的加载器子目录建立多个环境类加载器
 *   · 只建一个 NewFogSharedClassLoader，每个加载器子目录一个环境，父加载器相同
 *   · 建好环境后交给 ModDiscovery 发现并初始化模组，初始化前切换上下文类加载器
 *   · 设置线程上下文类加载器，再反射调用原版主类
 *   · 运行环境缺类时输出固定标记，供启动器捕获后引导用户换完整 JDK
 *
 * 不负责：
 *   · 扫描、预检、依赖排序与部署（由加载器侧各阶段完成）
 *   · 模组清单解析与入口调用（由 bootstrap\ModDiscovery 负责）
 *   · 日志文件（本进程的 stdout 会被启动器转发进日志）
 *
 * 说明：
 *   · 本类必须由系统类加载器加载，因此它自身不能出现在部署区
 *   · 原版与 libraries 仍由系统类加载器提供，模组通过父委派解析到它们
 *   · 参数约定：--newfogl-mods=<部署区根目录>，其余参数原样交给游戏
 *
 * 部署区布局（由 ModDeployer 决定）：
 *   {部署区根}/
 *       forge/*.jar
 *       neoforge/*.jar
 *       fabric/*.jar
 *       newfog/*.jar
 *   根目录直接放 jar 时（旧版布局）按单个 newfog 沙盒处理
 *
 * 类加载结构（箭头是 parent 方向）：
 *   系统类加载器  ←  NewFog 共享父加载器
 *                        ↑          ↑          ↑          ↑
 *                      Forge     NeoForge    Fabric     NewFog
 *   三家环境是兄弟，彼此不可见；核心类父优先，模组私有类子优先
 *
 * 标记协议：
 *   · 只有 JDK 类缺失、模块缺失、字节码版本不兼容、标准字符集缺失
 *     才输出 "[NEWFOG_ENV] <类别> <详情>"
 *   · 模组自身缺前置、入口类不存在等属于模组问题，只打普通日志，
 *     不能冒充运行环境缺失
 *   · 启动器只认行首 "[NEWFOG_ENV]"，不扫描裸异常名
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class GameBootstrap {

    private static final String MODS_PREFIX = "--newfogl-mods=";
    private static final String PREFIX = "[NewFog] ";
    private static final String ENV_TAG = "[NEWFOG_ENV] ";

    /** 沙盒父链顺序：靠前的沙盒是后面沙盒的父 */
    private static final String[] SANDBOX_ORDER = {"forge", "neoforge", "fabric", "newfog"};

    /** 原版主类，必须由系统类加载器解析，避免被沙盒遮蔽 */
    private static final String MAIN_CLASS = "net.minecraft.client.main.Main";

    private GameBootstrap() {
    }

    public static void main(String[] args) throws Throwable {
        String modsDir = null;
        List<String> gameArgs = new ArrayList<>();

        for (String arg : args) {
            if (arg != null && arg.startsWith(MODS_PREFIX)) {
                modsDir = arg.substring(MODS_PREFIX.length());
            } else {
                gameArgs.add(arg);
            }
        }

        try {
            launchGame(modsDir, gameArgs);
        } catch (Throwable t) {
            String envKind = envErrorKind(t);
            if (envKind != null) {
                System.out.println(ENV_TAG + envKind + " " + describe(t));
                System.out.flush();
            }
            throw t;
        }
    }

    /**
     * 建立共享父与兄弟环境、发现模组并进入原版主类
     *
     * @param modsDir  部署区根目录
     * @param gameArgs 游戏参数
     * @throws Throwable 游戏主类抛出的任何异常都原样上抛
     */
    private static void launchGame(String modsDir, List<String> gameArgs) throws Throwable {
        Map<String, List<Path>> sandboxes = collectSandboxes(modsDir);

        // 无模组时保持系统类加载器；有模组时换成共享父
        ClassLoader gameLoader = ClassLoader.getSystemClassLoader();

        if (sandboxes.isEmpty()) {
            System.out.println(PREFIX + "部署区没有模组，直接启动游戏");
        } else {
            // 先把所有沙盒扫一遍：模组入口里可能查 FabricLoader，
            // 在任何一个入口被实例化之前，模组清单必须已经注入
            Map<String, List<ModDiscovery.DiscoveredMod>> discovered = new LinkedHashMap<>();
            List<ModContainer> containers = new ArrayList<>();

            for (Map.Entry<String, List<Path>> entry : sandboxes.entrySet()) {
                List<ModDiscovery.DiscoveredMod> mods = ModDiscovery.scan(entry.getValue());
                discovered.put(entry.getKey(), mods);

                for (ModDiscovery.DiscoveredMod mod : mods) {
                    if (mod.modId != null && !mod.modId.isEmpty()) {
                        containers.add(ShimMods.container(mod.modId, mod.version, null));
                    }
                }
            }

            FabricLoader.getInstance().newfoglRegister(gameDirOf(gameArgs), containers);

            // 共享父只建一个：原版类、共享接口和后续转换后的类都由它定义。
            // 第一阶段共享层类路径为空，共享类仍由系统类加载器提供。
            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "NewFogSharedClassLoader-1", new URL[0], gameLoader);
            gameLoader = shared;

            for (Map.Entry<String, List<Path>> entry : sandboxes.entrySet()) {
                String name = sandboxName(entry.getKey());
                List<Path> jars = entry.getValue();

                // 每家一个环境，parent 都是共享父，彼此不可见
                NewFogEnvironmentClassLoader environment =
                        new NewFogEnvironmentClassLoader(
                                name, toUrls(jars), shared);

                System.out.println(PREFIX + "沙盒 " + name
                        + " 装载 " + jars.size() + " 个模组");

                // 模组静态代码可能用上下文类加载器找资源，初始化前切到本环境
                ClassLoader previous = environment.applyContextClassLoader();
                try {
                    ModDiscovery.initMods(name, environment,
                            discovered.get(entry.getKey()));
                } finally {
                    NewFogEnvironmentClassLoader.restoreContextClassLoader(previous);
                }
            }

            // 主线程后续取上下文类加载器时落到共享父，不再指向某一家环境
            Thread.currentThread().setContextClassLoader(shared);
        }

        // 通过共享父解析原版主类；无模组时仍是系统类加载器
        Class<?> mainClass = Class.forName(MAIN_CLASS, true, gameLoader);
        mainClass.getMethod("main", String[].class)
                .invoke(null, (Object) gameArgs.toArray(new String[0]));
    }

    /**
     * 从游戏参数里取 --gameDir
     *
     * @param gameArgs 游戏参数
     * @return 游戏根目录；参数缺失时返回当前工作目录
     */
    private static Path gameDirOf(List<String> gameArgs) {
        for (int i = 0; i + 1 < gameArgs.size(); i++) {
            if ("--gameDir".equals(gameArgs.get(i))) {
                return Path.of(gameArgs.get(i + 1));
            }
        }
        return Path.of(".");
    }

    /**
     * 按部署区的加载器子目录收集沙盒
     *
     * 只收集真实存在的子目录，空目录不进链，避免造出空沙盒。
     * 根目录直接放 jar 时（旧版部署区）按单个 newfog 沙盒处理。
     *
     * @param modsDir 部署区根目录
     * @return 加载器子目录名 → jar 路径列表；无模组时返回空 Map
     */
    private static Map<String, List<Path>> collectSandboxes(String modsDir) {
        Map<String, List<Path>> sandboxes = new LinkedHashMap<>();

        if (modsDir == null || modsDir.isEmpty()) {
            return sandboxes;
        }

        Path root = Path.of(modsDir);
        if (!Files.isDirectory(root)) {
            System.out.println(PREFIX + "部署区不存在: " + modsDir);
            return sandboxes;
        }

        for (String loader : SANDBOX_ORDER) {
            Path dir = root.resolve(loader);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            List<Path> jars = listJars(dir);
            if (!jars.isEmpty()) {
                sandboxes.put(loader, jars);
            }
        }

        if (sandboxes.isEmpty()) {
            List<Path> jars = listJars(root);
            if (!jars.isEmpty()) {
                sandboxes.put("newfog", jars);
            }
        }

        return sandboxes;
    }

    /**
     * 列出目录里的模组 jar
     *
     * @param dir 目录
     * @return jar 路径列表；目录读取失败返回空列表
     */
    private static List<Path> listJars(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (Exception e) {
            System.out.println(PREFIX + "读取部署区失败: " + dir + "，" + e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * jar 路径转 URL 数组
     *
     * @param jars jar 路径
     * @return URL 数组
     */
    private static URL[] toUrls(List<Path> jars) {
        List<URL> urls = new ArrayList<>();
        for (Path jar : jars) {
            try {
                urls.add(jar.toUri().toURL());
            } catch (Exception e) {
                System.out.println(PREFIX + "模组路径无效: " + jar);
            }
        }
        return urls.toArray(new URL[0]);
    }

    /**
     * 加载器子目录名 → 沙盒类加载器名
     *
     * 与 SandboxPlanner 的命名保持一致，便于日志对照
     *
     * @param loaderDir 子目录名
     * @return 沙盒名称
     */
    private static String sandboxName(String loaderDir) {
        switch (loaderDir) {
            case "forge":
                return "NewFogSandboxClassLoader-Forge-1";
            case "neoforge":
                return "NewFogSandboxClassLoader-NeoForge-1";
            case "fabric":
                return "NewFogSandboxClassLoader-Fabric-1";
            default:
                return "NewFogSandboxClassLoader-NewFog-1";
        }
    }

    /**
     * 判断异常链是否属于运行环境问题，并给出类别
     *
     * 典型场景：内置精简 JRE 缺模块、JDK 版本过低、标准字符集缺失
     *
     * 注意：
     *   · 只有缺失的类属于 JDK 命名空间时才算环境问题
     *   · 模组缺前置、模组入口类不存在同样是 ClassNotFoundException，
     *     但那是模组问题，不能发 [NEWFOG_ENV]
     *
     * @param throwable 待检查的异常
     * @return 环境问题类别；不属于环境问题时返回 null
     */
    private static String envErrorKind(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof InvocationTargetException) {
                current = current.getCause();
                continue;
            }

            String name = current.getClass().getName();
            if (name.equals("java.lang.UnsupportedClassVersionError")) {
                return "UNSUPPORTED_VERSION";
            }
            if (name.equals("java.lang.module.FindException")) {
                return "MISSING_MODULE";
            }
            if (name.equals("java.nio.charset.UnsupportedCharsetException")) {
                return "BROKEN_CHARSET";
            }
            if (name.equals("java.lang.NoClassDefFoundError")
                    || name.equals("java.lang.ClassNotFoundException")) {
                if (missingJdkClass(current.getMessage())) {
                    return "MISSING_CLASS";
                }
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * 判断缺失的类是否属于 JDK 命名空间
     *
     * @param message 异常消息，可能是 com/foo/Bar 或 com.foo.Bar
     * @return 属于 java / javax / jdk / sun / com.sun 时返回 true
     */
    private static boolean missingJdkClass(String message) {
        if (message == null) return false;

        String text = message.trim();
        if (text.isEmpty()) return false;

        // 类初始化失败通常是模组静态代码抛异常，不能算环境缺失
        if (text.startsWith("Could not initialize class ")) return false;

        // NoClassDefFoundError 可能带前缀，例如 "wrong name: ..."，
        // 这里只取第一个空格之后的内容；取错时宁可漏报，
        // 也不能把模组缺前置误判成运行环境缺失
        int space = text.indexOf(' ');
        if (space >= 0) text = text.substring(space + 1).trim();

        int colon = text.indexOf(':');
        if (colon >= 0) text = text.substring(0, colon).trim();

        text = text.replace('/', '.');

        return text.startsWith("java.")
                || text.startsWith("javax.")
                || text.startsWith("jdk.")
                || text.startsWith("sun.")
                || text.startsWith("com.sun.");
    }

    /**
     * 拼一句可读的缺失描述
     *
     * @param throwable 异常
     * @return "类名: 消息" 形式
     */
    private static String describe(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current.getCause() != null && depth < 8; depth++) {
            current = current.getCause();
        }

        String message = current.getMessage();
        String text = current.getClass().getName();
        if (message != null && !message.isEmpty()) {
            text += ": " + message;
        }
        return text;
    }
}
