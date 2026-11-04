package com.newfogl.loader.bootstrap;

import com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader;
import com.newfogl.loader.sandbox.NewFogSharedClassLoader;
import com.newfogl.loader.util.Json;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.IOException;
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
    private static final String PLAN_PREFIX = "--newfogl-plan=";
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
        String planFile = null;
        List<String> gameArgs = new ArrayList<>();

        for (String arg : args) {
            if (arg == null) {
                continue;
            }
            if (arg.startsWith(MODS_PREFIX)) {
                modsDir = arg.substring(MODS_PREFIX.length());
            } else if (arg.startsWith(PLAN_PREFIX)) {
                planFile = arg.substring(PLAN_PREFIX.length());
            } else {
                gameArgs.add(arg);
            }
        }

        try {
            launchGame(modsDir, planFile, gameArgs);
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
     * 一个房间：一个兄弟环境类加载器要装的东西
     *
     * libs 是加载器自己的库（安装产物里的 libraries），mods 是这个房间的模组。
     * 两者都进同一个环境类加载器，加载器库排在前面。
     */
    private static final class Room {

        /** 加载器键：forge / neoforge / fabric / newfog */
        final String key;
        /** 类加载器名 */
        final String name;
        /** 加载器私有库 */
        final List<Path> libs;
        /** 模组 jar */
        final List<Path> mods;

        Room(String key, String name, List<Path> libs, List<Path> mods) {
            this.key = key;
            this.name = name;
            this.libs = libs;
            this.mods = mods;
        }

        /**
         * 类路径：加载器库在前，模组在后，去重
         *
         * @return jar 路径列表
         */
        List<Path> classpath() {
            List<Path> all = new ArrayList<>(libs);
            for (Path mod : mods) {
                if (!all.contains(mod)) {
                    all.add(mod);
                }
            }
            return all;
        }
    }

    /**
     * 沙盒计划：共享层路径加房间列表
     */
    private static final class Plan {

        /** 共享层类路径 */
        final List<Path> sharedLibs;
        /** 房间列表 */
        final List<Room> rooms;

        Plan(List<Path> sharedLibs, List<Room> rooms) {
            this.sharedLibs = sharedLibs;
            this.rooms = rooms;
        }

        boolean isEmpty() {
            return rooms.isEmpty();
        }
    }

    /**
     * 建立共享父与兄弟环境、发现模组并进入原版主类
     *
     * @param modsDir  部署区根目录，计划文件缺失时用来兜底扫描
     * @param planFile 沙盒计划文件路径，可为空
     * @param gameArgs 游戏参数
     * @throws Throwable 游戏主类抛出的任何异常都原样上抛
     */
    private static void launchGame(String modsDir, String planFile, List<String> gameArgs) throws Throwable {
        Plan plan = readPlan(planFile);
        if (plan.isEmpty()) {
            plan = planFromDirs(modsDir);
        }

        // 无模组时保持系统类加载器；有模组时换成共享父
        ClassLoader gameLoader = ClassLoader.getSystemClassLoader();

        if (plan.isEmpty()) {
            System.out.println(PREFIX + "部署区没有模组，直接启动游戏");
        } else {
            // 先把所有房间扫一遍：模组入口里可能查 FabricLoader，
            // 在任何一个入口被实例化之前，模组清单必须已经注入
            List<List<ModDiscovery.DiscoveredMod>> discovered = new ArrayList<>();
            List<ModContainer> containers = new ArrayList<>();

            for (Room room : plan.rooms) {
                List<ModDiscovery.DiscoveredMod> mods = ModDiscovery.scan(room.mods);
                discovered.add(mods);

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
                    "NewFogSharedClassLoader-1", toUrls(plan.sharedLibs), gameLoader);
            gameLoader = shared;

            System.out.println(PREFIX + "共享父已建立，房间 " + plan.rooms.size()
                    + " 个，共享层 jar " + plan.sharedLibs.size() + " 个");

            for (int i = 0; i < plan.rooms.size(); i++) {
                Room room = plan.rooms.get(i);

                // 每家一个环境，parent 都是共享父，彼此不可见
                NewFogEnvironmentClassLoader environment =
                        new NewFogEnvironmentClassLoader(
                                room.name, toUrls(room.classpath()), shared);

                System.out.println(PREFIX + "沙盒 " + room.name
                        + " 装载 " + room.mods.size() + " 个模组、"
                        + room.libs.size() + " 个加载器库");

                // 模组静态代码可能用上下文类加载器找资源，初始化前切到本环境
                ClassLoader previous = environment.applyContextClassLoader();
                try {
                    ModDiscovery.initMods(room.name, environment, discovered.get(i));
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
     * 读取加载器侧写好的沙盒计划
     *
     * 计划文件约定见 launcher/SandboxPlanWriter：sharedLibs 加 rooms，
     * 每个房间给出 libs 与 mods 的绝对路径。
     * 文件缺失或解析失败时返回空计划，由调用方退回按目录扫描。
     *
     * @param planFile 计划文件路径，可为空
     * @return 计划；读不到时为空计划
     */
    private static Plan readPlan(String planFile) {
        if (planFile == null || planFile.isEmpty()) {
            return new Plan(List.of(), List.of());
        }

        Path file = Path.of(planFile);
        if (!Files.isRegularFile(file)) {
            System.out.println(PREFIX + "沙盒计划不存在: " + planFile + "，退回按目录扫描");
            return new Plan(List.of(), List.of());
        }

        try {
            Map<String, Object> root = Json.parseObject(file);
            List<Path> sharedLibs = readPaths(Json.array(root, "sharedLibs"));

            List<Room> rooms = new ArrayList<>();
            for (Object item : Json.array(root, "rooms")) {
                Map<String, Object> node = Json.asObject(item);
                if (node.isEmpty()) {
                    continue;
                }

                String key = Json.string(node, "loader", "newfog");
                String name = Json.string(node, "classLoaderName", "");
                if (name.isEmpty()) {
                    name = sandboxName(key);
                }

                List<Path> libs = readPaths(Json.array(node, "libs"));
                List<Path> mods = readPaths(Json.array(node, "mods"));
                if (libs.isEmpty() && mods.isEmpty()) {
                    continue;
                }
                rooms.add(new Room(key, name, libs, mods));
            }

            System.out.println(PREFIX + "读取沙盒计划 " + file.getFileName()
                    + "：房间 " + rooms.size() + " 个");
            return new Plan(sharedLibs, rooms);

        } catch (IOException | RuntimeException e) {
            // 计划坏了不能让游戏起不来，退回部署区目录扫描即可
            System.out.println(PREFIX + "读取沙盒计划失败: " + e.getMessage() + "，退回按目录扫描");
            return new Plan(List.of(), List.of());
        }
    }

    /**
     * JSON 数组转路径列表
     *
     * 只保留真实存在的文件：模组被删掉后旧计划里还留着路径，
     * 直接进类路径会得到一个指向空气的 URL
     *
     * @param array JSON 数组
     * @return 路径列表
     */
    private static List<Path> readPaths(List<Object> array) {
        List<Path> result = new ArrayList<>();
        for (Object item : array) {
            if (!(item instanceof String)) {
                continue;
            }
            String text = (String) item;
            if (text.isEmpty()) {
                continue;
            }
            Path path = Path.of(text);
            if (Files.isRegularFile(path)) {
                result.add(path);
            }
        }
        return result;
    }

    /**
     * 计划文件缺失时的兜底：按部署区子目录自己划房间
     *
     * @param modsDir 部署区根目录
     * @return 计划；没有模组时为空计划
     */
    private static Plan planFromDirs(String modsDir) {
        List<Room> rooms = new ArrayList<>();
        for (Map.Entry<String, List<Path>> entry : collectSandboxes(modsDir).entrySet()) {
            rooms.add(new Room(entry.getKey(), sandboxName(entry.getKey()),
                    List.of(), entry.getValue()));
        }
        return new Plan(List.of(), rooms);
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
