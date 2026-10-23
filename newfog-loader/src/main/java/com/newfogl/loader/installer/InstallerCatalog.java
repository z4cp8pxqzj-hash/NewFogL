package com.newfogl.loader.installer;

/**
 * InstallerCatalog - 三大加载器安装器清单（1.20.1）
 *
 * 职责：
 *   · 固定本项目支持的安装器版本、文件名、下载地址与 SHA-1
 *   · 提供"安装器应放在哪个目录"的约定
 *
 * 说明：
 *   · 安装器本身可离线分发；执行安装时仍可能联网补全依赖库
 *   · NeoForge 官方 Maven 在部分网络下不可达，额外提供 BMCLAPI 镜像地址
 *   · SHA-1 用于校验本地安装器文件，避免下载被篡改或文件残缺
 */
public final class InstallerCatalog {

    /** 目标游戏版本 */
    public static final String MC_VERSION = "1.20.1";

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

    private static final Spec FORGE = new Spec(
            LoaderKind.FORGE,
            MC_VERSION,
            "47.4.28",
            "forge-1.20.1-47.4.28-installer.jar",
            "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.4.28/forge-1.20.1-47.4.28-installer.jar",
            "https://bmclapi2.bangbang93.com/maven/net/minecraftforge/forge/"
                    + "1.20.1-47.4.28/forge-1.20.1-47.4.28-installer.jar",
            "585dd6071897becaed3b09bff4c3d9559e0cbc75",
            "1.20.1-forge-47.4.28",
            "47.4.28");

    private static final Spec NEOFORGE = new Spec(
            LoaderKind.NEOFORGE,
            MC_VERSION,
            "47.1.106",
            "neoforge-1.20.1-47.1.106-installer.jar",
            "https://maven.neoforged.net/releases/net/neoforged/forge/"
                    + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
            "https://bmclapi2.bangbang93.com/maven/net/neoforged/forge/"
                    + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
            "0c00955fbd7aa6cc5f4c2ba005038be79b298605",
            // NeoForge 1.20.1 安装器沿用 Forge 的版本命名，实际生成 1.20.1-forge-47.1.106
            "1.20.1-forge-47.1.106",
            "47.1.106");

    private static final Spec FABRIC = new Spec(
            LoaderKind.FABRIC,
            MC_VERSION,
            "0.20.1",
            "fabric-installer-1.1.2.jar",
            "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"
                    + "1.1.2/fabric-installer-1.1.2.jar",
            "",
            "74685b5a0178c4dabd4be741a276d35c59b5ec96",
            "fabric-loader-0.20.1-1.20.1",
            "fabric-loader");

    private InstallerCatalog() {
    }

    /**
     * 取某个加载器的安装器描述
     *
     * @param kind 加载器类型
     * @return 描述；不支持的加载器返回 null
     */
    public static Spec spec(LoaderKind kind) {
        if (kind == null) return null;
        switch (kind) {
            case FORGE:    return FORGE;
            case NEOFORGE: return NEOFORGE;
            case FABRIC:   return FABRIC;
            default:       return null;
        }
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
