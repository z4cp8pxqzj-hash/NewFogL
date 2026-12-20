package com.newfogl.loader.launcher;

import com.newfogl.loader.Main;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * ExternalLauncher - 给主流启动器调用的兼容入口
 *
 * 文档依据：02 号接口文档 2.1 / 2.2 节（启动器调用加载器）、
 *           11 号文档 3.11 节（入口按最大兼容性）
 *
 * 职责：
 *   · 接收主流启动器按 Minecraft 标准传的参数（--username、--uuid、--gameDir 等）
 *   · 把标准参数换算成 NewFog 自己的具名参数，再交给 Main 走同一条管线
 *   · 缺省路径按"实例 = gameDir、.minecraft 根 = versions 的父目录"推导
 *
 * 不负责：
 *   · 扫描、部署、安装与拉起游戏（全部沿用 LoaderPipeline）
 *   · 生成版本 json（由 VersionJsonWriter 负责）
 *   · 下载游戏或安装加载器（属于启动器与 InstallStage 的职责）
 *
 * 约定：
 *   · NewFog 专属参数统一用 --newfog- 前缀，避免和 Minecraft 标准参数冲突
 *   · 标准参数里由本加载器重新生成的部分（窗口、资源目录等）不再透传，
 *     用户名、UUID 与访问令牌换算成加载器自己的参数，其余参数原样交给游戏
 *   · 访问令牌必须继续传给加载器：它是正版会话的唯一凭据，
 *     丢掉之后游戏只能按离线身份启动，皮肤不会显示
 *   · 版本 json 里只需要声明 "--newfog-instance <实例>"，其余路径由这里推导
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ExternalLauncher {

    /** 纯数字版本号，如 1.20.1；用来区分"游戏版本"和"实例名" */
    private static final Pattern GAME_VERSION = Pattern.compile("\\d+\\.\\d+(\\.\\d+)?");

    /** 启动器目录里表示游戏根的名字 */
    private static final String DOT_MINECRAFT = ".minecraft";

    /** 推导不出实例名时的兜底 */
    private static final String DEFAULT_INSTANCE = "NewFogL";

    private ExternalLauncher() {
    }

    /**
     * 入口：把外部参数换算后交给 Main
     *
     * @param args 启动器传入的全部参数
     */
    public static void main(String[] args) {
        String[] converted;
        try {
            converted = convert(args);
        } catch (IllegalArgumentException e) {
            System.err.println("[ERROR] [Launcher] " + e.getMessage());
            System.exit(6);
            return;
        }
        // Main 内部会结束进程，返回后不再执行
        Main.main(converted);
    }

    /**
     * 把标准 Minecraft 参数换算成 NewFog 的具名参数
     *
     * 文档依据：02 号接口文档 2.2 节（参数定义）、2.2.1 节（路径规则）
     *
     * @param args 启动器传入的全部参数
     * @return 可以直接交给 Main 的参数数组
     * @throws IllegalArgumentException 参数缺少取值时
     */
    static String[] convert(String[] args) {
        String instance = null;
        String mcDir = null;
        String modsDir = null;
        String cacheDir = null;
        String versionsDir = null;
        String configPath = null;
        String logFile = null;
        String gameJava = null;
        String username = null;
        String uuid = null;
        String accessToken = null;
        String userType = null;
        String gameDir = null;
        String version = null;
        boolean disableMultiplayer = false;
        List<String> passthrough = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            switch (token) {
                case "--newfog-instance":
                    instance = valueOf(args, i++, token);
                    break;
                case "--newfog-mc-dir":
                    mcDir = valueOf(args, i++, token);
                    break;
                case "--newfog-mods":
                    modsDir = valueOf(args, i++, token);
                    break;
                case "--newfog-cache":
                    cacheDir = valueOf(args, i++, token);
                    break;
                case "--newfog-versions":
                    versionsDir = valueOf(args, i++, token);
                    break;
                case "--newfog-config":
                    configPath = valueOf(args, i++, token);
                    break;
                case "--newfog-log":
                    logFile = valueOf(args, i++, token);
                    break;
                case "--newfog-game-java":
                    gameJava = valueOf(args, i++, token);
                    break;
                case "--newfog-disable-multiplayer":
                    disableMultiplayer = true;
                    break;
                case "--username":
                    username = valueOf(args, i++, token);
                    break;
                case "--uuid":
                    uuid = valueOf(args, i++, token);
                    break;
                // 正版会话凭据：交给加载器重新生成游戏参数，不能丢
                case "--accessToken":
                    accessToken = valueOf(args, i++, token);
                    break;
                case "--userType":
                    userType = valueOf(args, i++, token);
                    break;
                case "--version":
                    version = valueOf(args, i++, token);
                    break;
                case "--gameDir":
                    gameDir = valueOf(args, i++, token);
                    break;
                // 由加载器重新生成，不能透传给游戏
                case "--versionType":
                case "--assetsDir":
                case "--assetIndex":
                case "--clientId":
                case "--xuid":
                case "--userProperties":
                    valueOf(args, i++, token);
                    break;
                default:
                    passthrough.add(token);
                    break;
            }
        }

        Path game = absolute(gameDir == null || gameDir.isEmpty() ? "." : gameDir);
        String resolvedInstance = resolveInstance(instance, version, game);
        Path resolvedMc = mcDir == null || mcDir.isEmpty()
                ? deriveMcDir(game) : absolute(mcDir);
        Path resolvedVersions = versionsDir == null || versionsDir.isEmpty()
                ? game : absolute(versionsDir);
        Path resolvedMods = modsDir == null || modsDir.isEmpty()
                ? game.resolve("mods") : absolute(modsDir);
        Path resolvedCache = cacheDir == null || cacheDir.isEmpty()
                ? resolvedMc.resolve("NewFogL").resolve("cache").resolve(resolvedInstance)
                : absolute(cacheDir);
        Path resolvedConfig = configPath == null || configPath.isEmpty()
                ? resolvedVersions.resolve("instance.json") : absolute(configPath);
        Path resolvedLog = logFile == null || logFile.isEmpty()
                ? resolvedMc.resolve("NewFogL").resolve("logs")
                        .resolve(resolvedInstance).resolve("runtime.log")
                : absolute(logFile);

        List<String> converted = new ArrayList<>();
        addPair(converted, "--instance", resolvedInstance);
        addPair(converted, "--mods-dir", resolvedMods.toString());
        addPair(converted, "--cache-dir", resolvedCache.toString());
        addPair(converted, "--versions-dir", resolvedVersions.toString());
        addPair(converted, "--config", resolvedConfig.toString());
        addPair(converted, "--log-file", resolvedLog.toString());
        addPair(converted, "--mc-dir", resolvedMc.toString());
        if (username != null && !username.isEmpty()) {
            addPair(converted, "--player-name", username);
        }
        if (uuid != null && !uuid.isEmpty()) {
            addPair(converted, "--uuid", uuid);
        }
        if (accessToken != null && !accessToken.isEmpty()) {
            addPair(converted, "--access-token", accessToken);
            if (userType != null && !userType.isEmpty()) {
                addPair(converted, "--user-type", userType);
            }
        }
        // 主流启动器不会把"游戏用哪个 Java"传给主类；默认沿用启动器选中、
        // 此刻正在运行加载器的这个 JVM，避免硬编码 runtime\jre-17 不存在
        String resolvedJava = gameJava == null || gameJava.isEmpty()
                ? currentJava() : gameJava;
        addPair(converted, "--game-java", resolvedJava);
        if (disableMultiplayer) {
            converted.add("--disable-multiplayer");
        }
        converted.addAll(passthrough);
        return converted.toArray(new String[0]);
    }

    /**
     * 取参数值，缺失时抛出参数错误
     *
     * @param args  参数数组
     * @param index 当前参数下标
     * @param token 参数名
     * @return 参数值
     */
    private static String valueOf(String[] args, int index, String token) {
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException("参数缺少取值: " + token);
        }
        // M04-023 修复：下一个令牌仍是旗标说明漏了取值，
        // 按参数错误中止，不再把旗标名吞成值
        String value = args[index + 1];
        if (value.startsWith("--")) {
            throw new IllegalArgumentException(
                    "参数缺少取值: " + token + "（下一个是参数名 " + value + "）");
        }
        return value;
    }

    /**
     * 推导实例名
     *
     * 顺序：显式参数 → 非纯数字的 --version → gameDir 目录名 → NewFogL
     *
     * @param explicit 显式实例名
     * @param version  --version 的值
     * @param gameDir  游戏目录
     * @return 实例名
     */
    private static String resolveInstance(String explicit, String version, Path gameDir) {
        if (explicit != null && !explicit.isEmpty()) {
            return explicit;
        }
        if (version != null && !version.isEmpty() && !GAME_VERSION.matcher(version).matches()) {
            return version;
        }
        Path name = gameDir.getFileName();
        if (name != null) {
            String text = name.toString();
            if (!DOT_MINECRAFT.equalsIgnoreCase(text) && !text.isEmpty()) {
                return text;
            }
        }
        return DEFAULT_INSTANCE;
    }

    /**
     * 推导 .minecraft 根
     *
     * 版本隔离时 gameDir 形如 {.minecraft}\versions\{实例}，根是上两级；
     * 其余情况把 gameDir 当根。
     *
     * @param gameDir 游戏目录
     * @return .minecraft 根
     */
    private static Path deriveMcDir(Path gameDir) {
        Path parent = gameDir.getParent();
        if (parent != null && parent.getFileName() != null
                && "versions".equalsIgnoreCase(parent.getFileName().toString())) {
            Path root = parent.getParent();
            if (root != null) {
                return root;
            }
        }
        return gameDir;
    }

    /**
     * 当前 JVM 的 java 可执行文件
     *
     * @return 路径
     */
    private static String currentJava() {
        boolean windows = System.getProperty("os.name", "")
                .toLowerCase(java.util.Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin",
                windows ? "java.exe" : "java").toString();
    }

    /**
     * 转绝对路径并归一化
     *
     * @param text 路径文本
     * @return 绝对路径
     */
    private static Path absolute(String text) {
        return Path.of(text).toAbsolutePath().normalize();
    }

    /**
     * 追加一对 "参数 值"
     *
     * @param target 目标列表
     * @param name   参数名
     * @param value  参数值
     */
    private static void addPair(List<String> target, String name, String value) {
        target.add(name);
        target.add(value);
    }
}
