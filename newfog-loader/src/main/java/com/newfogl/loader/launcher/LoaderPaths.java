package com.newfogl.loader.launcher;

import java.nio.file.Path;

/**
 * LoaderPaths - 加载器路径推导
 *
 * 文档依据：02 号接口文档 2.2.1 节
 *
 * 职责：
 *   · 由命令行参数推导出加载器需要的一切路径
 *   · 保证不写死任何绝对路径，也不依赖进程当前目录
 *
 * 不负责：
 *   · 创建目录（由各使用方按需创建）
 *   · 校验目录是否存在（由使用方决定失败策略）
 *
 * 说明：
 *   · .minecraft 根取 versionsDir 的父目录的父目录，
 *     与启动器的目录结构 <exe>\versions\<实例名> 对应
 *   · 游戏工作目录与实例目录是同一个目录，便于存档、配置直接落位
 */
public final class LoaderPaths {

    /** mod 源目录（用户放 jar 的地方） */
    public final Path modsDir;
    /** 缓存与部署区根目录 */
    public final Path cacheDir;
    /** 实例目录（同时作为游戏工作目录） */
    public final Path versionsDir;
    /** instance.json */
    public final Path configPath;
    /** 日志文件 */
    public final Path logFile;

    /** .minecraft 根 */
    public final Path mcDir;
    /** 游戏工作目录 */
    public final Path gameDir;
    /** assets */
    public final Path assetsDir;
    /** libraries */
    public final Path librariesDir;
    /** 游戏使用的 Java 17 */
    public final Path javaPath;
    /** 启动脚本目录 */
    public final Path scriptsDir;

    /** 部署区（模组真正生效的位置） */
    public final Path deployedModsDir;
    /** 配置目录（Junction 映射的是 config，单数） */
    public final Path configDir;

    private LoaderPaths(LaunchArguments args) {
        this.modsDir = args.modsDir.toAbsolutePath().normalize();
        this.cacheDir = args.cacheDir.toAbsolutePath().normalize();
        this.versionsDir = args.versionsDir.toAbsolutePath().normalize();
        this.configPath = args.configPath.toAbsolutePath().normalize();
        this.logFile = args.logFile.toAbsolutePath().normalize();

        if (args.mcDirOverride != null) {
            // 外部启动器传入 gameDir 与 .minecraft 根不是"父目录的父目录"关系时，
            // 由调用方显式给出；自身启动器仍走下面的推导
            this.mcDir = args.mcDirOverride.toAbsolutePath().normalize();
        } else {
            Path parent = this.versionsDir.getParent();
            Path root = (parent != null) ? parent.getParent() : null;
            this.mcDir = (root != null) ? root : this.versionsDir.getParent();
        }

        this.gameDir = this.versionsDir;
        this.assetsDir = this.mcDir.resolve("assets");
        this.librariesDir = this.mcDir.resolve("libraries");
        this.javaPath = this.mcDir.resolve("runtime").resolve("jre-17")
                .resolve("bin").resolve("java.exe");
        this.scriptsDir = this.mcDir.resolve("NewFogL").resolve("scripts");

        this.deployedModsDir = this.cacheDir.resolve("mods-deployed");
        this.configDir = this.cacheDir.resolve("config");
    }

    /**
     * 由解析好的参数构造路径集合
     *
     * @param args 命令行参数
     * @return 路径集合
     */
    public static LoaderPaths from(LaunchArguments args) {
        return new LoaderPaths(args);
    }
}