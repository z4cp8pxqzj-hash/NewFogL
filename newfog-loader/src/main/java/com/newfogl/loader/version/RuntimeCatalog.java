package com.newfogl.loader.version;

import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * RuntimeCatalog - 运行时版本清单
 *
 * 文档依据：05 号文档（命名规范）、11 号文档 3.8 节（一条运行链只允许一个命名空间）
 *
 * 职责：
 *   · 从 {mcDir}\NewFogL\newfogl-runtime.json 读取游戏版本、Java 主版本、三家加载器版本
 *   · 配置缺失或非法时回退到内置默认值，并记录原因
 *
 * 不负责：
 *   · 修改现有常量（InstallerCatalog / Constants.h 仍按原样工作）
 *   · 下载或安装加载器（由各安装阶段负责）
 *
 * 说明：
 *   · 本类只做"读 + 校验"，不改变当前 1.20.1 链路的行为
 *   · 默认值与 InstallerCatalog、C++ Constants.h 保持一致；
 *     后续替换硬编码时，以本类为唯一入口
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RuntimeCatalog {

    /**
     * 配置文件名
     *
     * 注意：Windows 文件名大小写不敏感，绝不能与全局配置 NewFogL-config.json
     * 构成同目录碰撞，因此命名上刻意避开 "config" 字样。
     */
    public static final String FILE_NAME = "newfogl-runtime.json";
    /** 配置所在子目录，位于 .minecraft 根下 */
    private static final String CONFIG_DIR = "NewFogL";
    /** 当前支持的配置结构版本 */
    private static final int SCHEMA_VERSION = 1;

    /**
     * 默认游戏 / 加载器版本（M01-004 修复：升为 public 唯一来源，
     * InstallerCatalog 等消费方直接引用，不再各持私有副本）
     */
    public static final String DEFAULT_GAME_VERSION = "1.20.1";
    private static final int DEFAULT_LOADER_JAVA = 21;
    private static final int DEFAULT_GAME_JAVA = 17;
    private static final int DEFAULT_INSTALLER_JAVA = 21;
    public static final String DEFAULT_FORGE = "47.4.28";
    public static final String DEFAULT_NEOFORGE = "47.1.106";
    private static final String DEFAULT_FABRIC = "0.20.1";

    private final String gameVersion;
    private final int loaderJava;
    private final int gameJava;
    private final int installerJava;
    private final String forgeVersion;
    private final String neoforgeVersion;
    private final String fabricVersion;
    private final boolean loaded;
    private final String note;

    private RuntimeCatalog(String gameVersion, int loaderJava, int gameJava, int installerJava,
                           String forgeVersion, String neoforgeVersion, String fabricVersion,
                           boolean loaded, String note) {
        this.gameVersion = gameVersion;
        this.loaderJava = loaderJava;
        this.gameJava = gameJava;
        this.installerJava = installerJava;
        this.forgeVersion = forgeVersion;
        this.neoforgeVersion = neoforgeVersion;
        this.fabricVersion = fabricVersion;
        this.loaded = loaded;
        this.note = note;
    }

    /**
     * 从 .minecraft 根读取配置
     *
     * @param mcDir .minecraft 根；为空时返回默认值
     * @return 清单，永不为 null
     */
    public static RuntimeCatalog load(Path mcDir) {
        Path file = mcDir == null ? null
                : mcDir.resolve(CONFIG_DIR).resolve(FILE_NAME);
        if (file == null || !Files.isRegularFile(file)) {
            return defaults("配置文件不存在: " + file);
        }
        try {
            Map<String, Object> root = Json.parseObject(file);
            int schema = Json.integer(root, "schemaVersion", SCHEMA_VERSION);
            if (schema != SCHEMA_VERSION) {
                return defaults("不支持的 schemaVersion: " + schema);
            }
            // M01-006 修复：数值与版本串逐字段校验，非法值回退默认并记录，
            // 不再静默下发到安装器 / 管线后爆出难定位的问题
            java.util.List<String> fieldNotes = new java.util.ArrayList<>();
            String gameVersion = versionOr(
                    Json.string(root, "gameVersion", DEFAULT_GAME_VERSION),
                    DEFAULT_GAME_VERSION, "gameVersion", fieldNotes);
            int loaderJava = javaOr(
                    Json.integer(root, "loaderJava", DEFAULT_LOADER_JAVA),
                    DEFAULT_LOADER_JAVA, "loaderJava", fieldNotes);
            int gameJava = javaOr(
                    Json.integer(root, "gameJava", DEFAULT_GAME_JAVA),
                    DEFAULT_GAME_JAVA, "gameJava", fieldNotes);
            int installerJava = javaOr(
                    Json.integer(root, "installerJava", DEFAULT_INSTALLER_JAVA),
                    DEFAULT_INSTALLER_JAVA, "installerJava", fieldNotes);
            String forgeVersion = versionOr(
                    Json.string(root, "forgeVersion", DEFAULT_FORGE),
                    DEFAULT_FORGE, "forgeVersion", fieldNotes);
            String neoforgeVersion = versionOr(
                    Json.string(root, "neoforgeVersion", DEFAULT_NEOFORGE),
                    DEFAULT_NEOFORGE, "neoforgeVersion", fieldNotes);
            String fabricVersion = versionOr(
                    Json.string(root, "fabricVersion", DEFAULT_FABRIC),
                    DEFAULT_FABRIC, "fabricVersion", fieldNotes);
            String note = fieldNotes.isEmpty() ? ""
                    : "字段回退: " + String.join("; ", fieldNotes);
            return new RuntimeCatalog(gameVersion, loaderJava, gameJava, installerJava,
                    forgeVersion, neoforgeVersion, fabricVersion,
                    true, note);
        } catch (IOException | RuntimeException e) {
            // 配置坏了不能拖垮启动：回退默认值并记录原因，由调用方决定是否提示
            return defaults("配置读取失败: " + e.getMessage());
        }
    }

    /**
     * 版本串校验：空白视为非法，回退默认
     *
     * @param raw      文件里的原始值
     * @param fallback 默认值
     * @param field    字段名（记录用）
     * @param notes    回退记录输出
     * @return 合法值或默认值
     */
    private static String versionOr(String raw, String fallback,
                                     String field, java.util.List<String> notes) {
        if (raw == null || raw.trim().isEmpty()) {
            notes.add(field + " 为空，用默认 " + fallback);
            return fallback;
        }
        return raw;
    }

    /**
     * Java 主版本校验：合法区间 8..64，越界回退默认
     *
     * @param raw      文件里的原始值
     * @param fallback 默认值
     * @param field    字段名（记录用）
     * @param notes    回退记录输出
     * @return 合法值或默认值
     */
    private static int javaOr(int raw, int fallback,
                               String field, java.util.List<String> notes) {
        if (raw < 8 || raw > 64) {
            notes.add(field + "=" + raw + " 越界(8..64)，用默认 " + fallback);
            return fallback;
        }
        return raw;
    }

    /**
     * 内置默认值
     *
     * @param note 回退原因
     * @return 默认清单
     */
    public static RuntimeCatalog defaults(String note) {
        return new RuntimeCatalog(DEFAULT_GAME_VERSION, DEFAULT_LOADER_JAVA,
                DEFAULT_GAME_JAVA, DEFAULT_INSTALLER_JAVA,
                DEFAULT_FORGE, DEFAULT_NEOFORGE, DEFAULT_FABRIC,
                false, note == null ? "" : note);
    }

    public String gameVersion() { return gameVersion; }
    public int loaderJava() { return loaderJava; }
    public int gameJava() { return gameJava; }
    public int installerJava() { return installerJava; }
    public String forgeVersion() { return forgeVersion; }
    public String neoforgeVersion() { return neoforgeVersion; }
    public String fabricVersion() { return fabricVersion; }

    /** 是否成功从文件读取 */
    public boolean isLoaded() { return loaded; }

    /** 回退原因；成功读取时为空串 */
    public String note() { return note; }

    /**
     * 单行摘要，供启动日志核对
     *
     * @return 形如 1.20.1 / Java 21+17+21 / forge 47.4.28 ...
     */
    public String summary() {
        return gameVersion() + " / Java " + loaderJava() + '+' + gameJava()
                + '+' + installerJava() + " / forge " + forgeVersion()
                + " / neoforge " + neoforgeVersion()
                + " / fabric " + fabricVersion()
                + (loaded ? "" : "（默认值：" + note() + "）");
    }
}
