package com.newfogl.loader.installer;

import com.newfogl.loader.version.RuntimeCatalog;

/**
 * InstallerCatalog - 三大加载器安装器清单
 *
 * 职责：
 *   · 根据 RuntimeCatalog（newfogl-runtime.json）里的游戏与加载器版本，
 *     推导安装器的文件名、下载地址与安装产物命名
 *   · 提供"安装器应放在哪个目录"的约定
 *
 * 说明：
 *   · 版本字段不再硬编码，统一来自 RuntimeCatalog；未提供时回退到默认值
 *   · URL / SHA-1 只对内置默认版本有效：玩家把版本改成非默认值时，
 *     SHA-1 无法预知，留空表示跳过校验，由本地文件或官方源决定
 *   · NeoForge 官方 Maven 在部分网络下不可达，额外提供 BMCLAPI 镜像地址
 *   · SHA-1 用于校验本地安装器文件，避免下载被篡改或文件残缺
 */
public final class InstallerCatalog {

    /**
     * M01-004 修复：删除本类的私有默认版本副本，统一引用
     * RuntimeCatalog 的唯一来源常量——两处各持一份字面值时，
     * 改版本只改一侧会造成 SHA-1 门控误判或清单与回退值不一致
     */
    private static final String DEFAULT_GAME = RuntimeCatalog.DEFAULT_GAME_VERSION;
    private static final String DEFAULT_FORGE = RuntimeCatalog.DEFAULT_FORGE;
    private static final String DEFAULT_NEOFORGE = RuntimeCatalog.DEFAULT_NEOFORGE;

    /** Fabric 安装器是独立工具，文件名不随加载器版本变化 */
    private static final String FABRIC_INSTALLER_VERSION = "1.1.2";
    private static final String FABRIC_INSTALLER_FILE =
            "fabric-installer-" + FABRIC_INSTALLER_VERSION + ".jar";
    private static final String FABRIC_INSTALLER_URL =
            "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"
                    + FABRIC_INSTALLER_VERSION + "/" + FABRIC_INSTALLER_FILE;

    private static final String FORGE_SHA1 = "585dd6071897becaed3b09bff4c3d9559e0cbc75";
    private static final String NEOFORGE_SHA1 = "0c00955fbd7aa6cc5f4c2ba005038be79b298605";
    private static final String FABRIC_SHA1 = "74685b5a0178c4dabd4be741a276d35c59b5ec96";

    /**
     * 单个安装器描述
     */
    public static final class Spec {
        public final LoaderKind kind;
        public final String     mcVersion;
        public final String     loaderVersion;
        public final String     fileName;
        public final String     url;
        public final String     mirrorUrl;
        public final String     sha1;
        public final String     versionIdHint;
        public final String     versionToken;

        Spec(LoaderKind kind,
             String mcVersion,
             String loaderVersion,
             String fileName,
             String url,
             String mirrorUrl,
             String sha1,
             String versionIdHint,
             String versionToken) {
            this.kind = kind;
            this.mcVersion = mcVersion;
            this.loaderVersion = loaderVersion;
            this.fileName = fileName;
            this.url = url;
            this.mirrorUrl = mirrorUrl;
            this.sha1 = sha1;
            this.versionIdHint = versionIdHint;
            this.versionToken = versionToken;
        }
    }

    private InstallerCatalog() {
    }

    /**
     * 取某个加载器的安装器描述（使用内置默认版本）
     *
     * @param kind 加载器类型
     * @return 描述；不支持的加载器返回 null
     */
    public static Spec spec(LoaderKind kind) {
        return spec(kind, RuntimeCatalog.defaults("未提供运行时清单"));
    }

    /**
     * 取某个加载器的安装器描述
     *
     * @param kind    加载器类型
     * @param runtime 运行时清单；为空时回退默认值
     * @return 描述；不支持的加载器返回 null
     */
    public static Spec spec(LoaderKind kind, RuntimeCatalog runtime) {
        if (kind == null) return null;

        final RuntimeCatalog catalog = runtime != null
                ? runtime
                : RuntimeCatalog.defaults("运行时清单为空");

        switch (kind) {
            case FORGE:    return forge(catalog);
            case NEOFORGE: return neoforge(catalog);
            case FABRIC:   return fabric(catalog);
            default:       return null;
        }
    }

    /**
     * Forge：文件名与地址都由 游戏版本-加载器版本 拼出
     */
    private static Spec forge(RuntimeCatalog catalog) {
        final String mc = catalog.gameVersion();
        final String version = catalog.forgeVersion();
        final String artifact = mc + "-" + version;
        final String fileName = "forge-" + artifact + "-installer.jar";

        final boolean builtin = DEFAULT_GAME.equals(mc) && DEFAULT_FORGE.equals(version);

        return new Spec(
                LoaderKind.FORGE,
                mc,
                version,
                fileName,
                "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + artifact + "/" + fileName,
                "https://bmclapi2.bangbang93.com/maven/net/minecraftforge/forge/"
                        + artifact + "/" + fileName,
                builtin ? FORGE_SHA1 : "",
                artifact,
                version);
    }

    /**
     * NeoForge 1.20.1 的安装器产物沿用 Forge 命名，下载文件名却是 forge- 前缀
     */
    private static Spec neoforge(RuntimeCatalog catalog) {
        final String mc = catalog.gameVersion();
        final String version = catalog.neoforgeVersion();
        final String artifact = mc + "-" + version;
        final String fileName = "neoforge-" + artifact + "-installer.jar";
        final String remoteName = "forge-" + artifact + "-installer.jar";

        final boolean builtin = DEFAULT_GAME.equals(mc)
                && DEFAULT_NEOFORGE.equals(version);

        return new Spec(
                LoaderKind.NEOFORGE,
                mc,
                version,
                fileName,
                "https://maven.neoforged.net/releases/net/neoforged/forge/"
                        + artifact + "/" + remoteName,
                "https://bmclapi2.bangbang93.com/maven/net/neoforged/forge/"
                        + artifact + "/" + remoteName,
                builtin ? NEOFORGE_SHA1 : "",
                mc + "-forge-" + version,
                version);
    }

    /**
     * Fabric：加载器版本传给安装器参数，安装器文件本身与版本无关
     */
    private static Spec fabric(RuntimeCatalog catalog) {
        final String mc = catalog.gameVersion();
        final String version = catalog.fabricVersion();

        return new Spec(
                LoaderKind.FABRIC,
                mc,
                version,
                FABRIC_INSTALLER_FILE,
                FABRIC_INSTALLER_URL,
                "",
                // 安装器文件与加载器版本无关，任何版本都能用同一份 SHA-1
                FABRIC_SHA1,
                "fabric-loader-" + version + "-" + mc,
                "fabric-loader");
    }

    /**
     * 安装器默认存放目录
     *
     * @param mcDir .minecraft 根目录
     * @return {mcDir}\NewFogL\installers
     */
    public static String installerDirHint(String mcDir) {
        return mcDir + "\\NewFogL\\installers";
    }
}
