package com.newfogl.loader.launcher;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * LaunchArguments - 加载器命令行参数
 *
 * 文档依据：02 号接口文档 2.2 节
 *
 * 职责：
 *   · 解析启动器传入的具名参数
 *   · 校验必填参数
 *   · 把无法识别的参数原样收集为"游戏参数"
 *
 * 不负责：
 *   · 路径推导（由 LoaderPaths 负责）
 *   · 日志初始化（由 Main 负责）
 *
 * 说明：
 *   · 只认白名单里的参数名，其余一律当作游戏参数，不报错
 *   · 必填缺失时抛出 IllegalArgumentException，由 Main 统一以退出码 6 结束
 */
public final class LaunchArguments {

    /** 实例名 */
    public final String instance;
    /** mod 源目录 */
    public final Path modsDir;
    /** 缓存与部署区根目录 */
    public final Path cacheDir;
    /** 实例目录根 */
    public final Path versionsDir;
    /** instance.json 完整路径 */
    public final Path configPath;
    /** 日志文件路径 */
    public final Path logFile;
    /** .minecraft 根覆盖值；为空表示按 versionsDir 推导 */
    public final Path mcDirOverride;
    /** 正版玩家名，可为空 */
    public final String playerName;
    /** 玩家 UUID，可为空 */
    public final String playerUuid;
    /** Minecraft 访问令牌；离线会话为占位值 0 */
    public final String accessToken;
    /** 用户类型：正版为 msa，离线为 legacy */
    public final String userType;
    /** 是否要求关闭多人游戏 */
    public final boolean disableMultiplayer;
    /** 游戏本体所用 java.exe，可为空 */
    public final String gameJava;
    /** 其余参数，原样传给游戏 */
    public final List<String> gameArgs;

    private LaunchArguments(String instance,
                            Path modsDir,
                            Path cacheDir,
                            Path versionsDir,
                            Path configPath,
                            Path logFile,
                            Path mcDirOverride,
                            String playerName,
                            String playerUuid,
                            String accessToken,
                            String userType,
                            boolean disableMultiplayer,
                            String gameJava,
                            List<String> gameArgs) {
        this.instance = instance;
        this.modsDir = modsDir;
        this.cacheDir = cacheDir;
        this.versionsDir = versionsDir;
        this.configPath = configPath;
        this.logFile = logFile;
        this.mcDirOverride = mcDirOverride;
        this.playerName = playerName;
        this.playerUuid = playerUuid;
        this.accessToken = accessToken;
        this.userType = userType;
        this.disableMultiplayer = disableMultiplayer;
        this.gameJava = gameJava;
        this.gameArgs = Collections.unmodifiableList(gameArgs);
    }

    /**
     * 解析命令行
     *
     * @param args 原始参数
     * @return 解析结果
     * @throws IllegalArgumentException 必填参数缺失或路径为空
     */
    public static LaunchArguments parse(String[] args) {
        String instance = null;
        String modsDir = null;
        String cacheDir = null;
        String versionsDir = null;
        String configPath = null;
        String logFile = null;
        String mcDir = null;
        String playerName = null;
        String playerUuid = null;
        String accessToken = null;
        String userType = null;
        boolean disableMultiplayer = false;
        String gameJava = null;
        List<String> gameArgs = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            String value = (i + 1 < args.length) ? args[i + 1] : null;

            // M04-023 修复：需值参数后紧跟另一个旗标说明漏了取值，
            // 按参数错误中止——否则会把旗标名吞成值、还吞掉下一个参数；
            // 取值缺失仍留给 requireValue 按原有必填口径处理
            if (isValuedToken(token) && value != null && value.startsWith("--")) {
                throw new IllegalArgumentException(
                        "参数缺少取值: " + token + "（下一个是参数名 " + value + "）");
            }

            switch (token) {
                case "--instance":
                    instance = value; i++; break;
                case "--mods-dir":
                    modsDir = value; i++; break;
                case "--cache-dir":
                    cacheDir = value; i++; break;
                case "--versions-dir":
                    versionsDir = value; i++; break;
                case "--config":
                    configPath = value; i++; break;
                case "--log-file":
                    logFile = value; i++; break;
                case "--mc-dir":
                    mcDir = value; i++; break;
                case "--player-name":
                    playerName = value; i++; break;
                case "--uuid":
                    playerUuid = value; i++; break;
                case "--access-token":
                    accessToken = value; i++; break;
                case "--user-type":
                    userType = value; i++; break;
                case "--game-java":
                    gameJava = value; i++; break;
                case "--disable-multiplayer":
                    disableMultiplayer = true; break;
                default:
                    // 未知参数不报错，按游戏参数原样保留
                    gameArgs.add(token);
                    break;
            }
        }

        requireValue("--instance", instance);
        requireValue("--mods-dir", modsDir);
        requireValue("--cache-dir", cacheDir);
        requireValue("--versions-dir", versionsDir);
        requireValue("--config", configPath);
        requireValue("--log-file", logFile);

        // 会话参数：没有真实令牌时明确按离线处理。
        // 只有令牌还不能直接算正版：0 是主流启动器的离线占位值，
        // 用它去请求会话服务器只会得到无效会话，皮肤同样不会显示
        String token = accessToken == null ? "" : accessToken.trim();
        boolean onlineSession = !token.isEmpty() && !"0".equals(token);
        if (!onlineSession) {
            token = "0";
        }
        String type = (userType == null || userType.isEmpty())
                ? (onlineSession ? "msa" : "legacy") : userType;

        return new LaunchArguments(instance,
                Path.of(modsDir),
                Path.of(cacheDir),
                Path.of(versionsDir),
                Path.of(configPath),
                Path.of(logFile),
                mcDir == null || mcDir.isEmpty() ? null : Path.of(mcDir),
                playerName == null ? "" : playerName,
                playerUuid == null ? "" : playerUuid,
                token,
                type,
                disableMultiplayer,
                gameJava == null ? "" : gameJava,
                gameArgs);
    }

    private static void requireValue(String name, String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("缺少必填参数: " + name);
        }
    }

    /**
     * 是否为需要取值的参数（M04-023）
     *
     * 与 switch 解析分支保持同步：新增需值参数时同步登记
     */
    private static boolean isValuedToken(String token) {
        switch (token) {
            case "--instance":
            case "--mods-dir":
            case "--cache-dir":
            case "--versions-dir":
            case "--config":
            case "--log-file":
            case "--mc-dir":
            case "--player-name":
            case "--uuid":
            case "--access-token":
            case "--user-type":
            case "--game-java":
                return true;
            default:
                return false;
        }
    }
}