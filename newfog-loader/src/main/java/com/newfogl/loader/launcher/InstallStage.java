package com.newfogl.loader.launcher;

import com.newfogl.loader.installer.InstallResult;
import com.newfogl.loader.installer.InstallerCatalog;
import com.newfogl.loader.installer.LoaderKind;
import com.newfogl.loader.installer.SilentLoaderInstaller;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * InstallStage - 外部加载器静默安装阶段
 *
 * 文档依据：03 号文档第十一部分（安装器）、02 号接口文档 3 节（退出码）
 *
 * 职责：
 *   · 读取 instance.json 的 loader / loaderVersion
 *   · newfog 或空加载器直接放行
 *   · forge / neoforge / fabric 调用 SilentLoaderInstaller 静默安装
 *   · 返回安装后的版本 id 与版本 json，供启动路径接管使用
 *
 * 不负责：
 *   · 安装产物合并细节（由 SilentLoaderInstaller 负责）
 *   · 版本 json 合并与启动命令构建（由 VersionJsonMerger / LaunchCommandBuilder 负责）
 *
 * 依赖：
 *   · SilentLoaderInstaller - 临时目录安装与合并
 *   · InstallerCatalog       - 离线包与安装器目录约定
 *
 * 被依赖：
 *   · LoaderPipeline - 部署之后、拉起游戏之前调用
 *
 * 目录约定：
 *   · 离线包   {mcDir}\NewFogL\offline\<loader>-1.20.1-offline.zip
 *   · 安装器   {mcDir}\NewFogL\installers\<文件名>
 *   · 安装用 Java 优先 {mcDir}\runtime\jre-21\bin\java.exe
 */
public final class InstallStage {

    /** 原版版本号 */
    private static final String MC_VERSION = "1.20.1";
    /** 离线包目录名 */
    private static final String OFFLINE_DIR = "offline";
    /** 安装器目录名 */
    private static final String INSTALLER_DIR = "installers";

    private InstallStage() {
    }

    /**
     * 安装结果
     */
    public static final class Result {
        /** 是否安装了外部加载器 */
        public final boolean installed;
        /** 版本目录名，未安装时为 null */
        public final String versionId;
        /** 版本 json 路径，未安装时为 null */
        public final Path versionJson;

        private Result(boolean installed, String versionId, Path versionJson) {
            this.installed = installed;
            this.versionId = versionId;
            this.versionJson = versionJson;
        }

        /**
         * 构造放行结果
         *
         * @return 未安装外部加载器的结果
         */
        public static Result skipped() {
            return new Result(false, null, null);
        }

        /**
         * 构造安装成功结果
         *
         * @param versionId   版本目录名
         * @param versionJson 版本 json
         * @return 安装结果
         */
        public static Result installed(String versionId, Path versionJson) {
            return new Result(true, versionId, versionJson);
        }
    }

    /** 安装失败 */
    public static final class InstallException extends Exception {
        public InstallException(String message) {
            super(message);
        }
    }

    /**
     * 执行安装阶段
     *
     * @param context 加载器上下文
     * @return 安装结果
     * @throws InstallException 安装失败
     */
    public static Result install(LoaderContext context) throws InstallException {
        String loaderName = readConfig(context, "loader", "");
        LoaderKind kind = LoaderKind.fromString(loaderName);

        // 空值、newfog、vanilla 都表示走 NewFog 自有沙盒，不装外部加载器
        if (kind == null) {
            context.logger.info(LogModule.Launcher,
                    "实例加载器: " + (loaderName.isEmpty() ? "newfog（默认）" : loaderName)
                            + "，跳过外部加载器安装");
            return Result.skipped();
        }

        Path mcDir = context.paths.mcDir;
        Path installerDir = mcDir.resolve("NewFogL").resolve(INSTALLER_DIR);
        Path offlinePack = mcDir.resolve("NewFogL").resolve(OFFLINE_DIR)
                .resolve(kind.getKey() + "-" + MC_VERSION + "-offline.zip");

        context.logger.info(LogModule.Launcher,
                "实例加载器: " + kind.getLabel()
                        + "，离线包: " + (Files.exists(offlinePack) ? offlinePack : "无"));

        String loaderVersion = readConfig(context, "loaderVersion", "");
        InstallerCatalog.Spec spec = InstallerCatalog.spec(kind);
        if (spec != null && !loaderVersion.isEmpty()
                && !loaderVersion.equalsIgnoreCase(spec.loaderVersion)) {
            context.logger.warn(LogModule.Launcher,
                    "实例声明的加载器版本 " + loaderVersion
                            + " 与内置安装器版本 " + spec.loaderVersion + " 不一致，按内置版本安装");
        }

        SilentLoaderInstaller installer = new SilentLoaderInstaller(context.logger);
        InstallResult result = installer.install(
                kind,
                resolveInstallJava(context, mcDir),
                mcDir,
                installerDir,
                offlinePack);

         if (!result.success) {
            throw new InstallException(result.message);
        }

        validateProduct(kind, result);
        context.logger.info(LogModule.Launcher,
                kind.getLabel() + " 安装阶段完成: " + result.versionId);
        return Result.installed(result.versionId, result.versionJson);
    }

    /**
     * 选择执行安装器的 Java
     *
     * 安装器需要完整 JDK（含 java.desktop），所以优先用内置 jre-21；
     * 没有时依次退回启动器传入的 --game-java、路径规则里的 jre-17。
     *
     * @param context 加载器上下文
     * @param mcDir   .minecraft 根
     * @return Java 可执行文件路径；都找不到时返回 jre-21 的预期路径
     */
    private static Path resolveInstallJava(LoaderContext context, Path mcDir) {
        Path jre21 = mcDir.resolve("runtime")
                .resolve("jre-21")
                .resolve("bin")
                .resolve("java.exe");
        if (Files.exists(jre21)) {
            return jre21;
        }

        String gameJava = context.arguments.gameJava;
        if (gameJava != null && !gameJava.isEmpty() && Files.exists(Path.of(gameJava))) {
            return Path.of(gameJava);
        }

        if (Files.exists(context.paths.javaPath)) {
            return context.paths.javaPath;
        }
        return jre21;
    }

    /**
     * 从 instance.json 读取字符串字段
     *
     * 读取方式与 LaunchStage 一致，后续两处可合并成公共读取器。
     *
     * @param context  加载器上下文
     * @param key      字段名
     * @param fallback 缺省值
     * @return 字段值
     */
    private static String readConfig(LoaderContext context, String key, String fallback) {
        Path file = context.paths.configPath;
        if (file == null || !Files.exists(file)) {
            return fallback;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Matcher matcher = Pattern.compile(
                    "\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"",
                    Pattern.CASE_INSENSITIVE).matcher(text);
            if (matcher.find()) {
                return matcher.group(1).trim();
            }
        } catch (IOException ignored) {
            // 读取失败按缺省值处理
        }
        return fallback;
    }
        /**
     * 校验安装产物是否可用
     *
     * 安装器退出码为 0 不代表产物完整，这里再确认三件事：
     * 版本 json 存在、能解析、mainClass 与 libraries 都不为空。
     *
     * @param kind   加载器类型
     * @param result 安装结果
     * @throws InstallException 产物不可用
     */
    private static void validateProduct(LoaderKind kind, InstallResult result) throws InstallException {
        Path json = result.versionJson;
        if (json == null || !Files.exists(json)) {
            throw new InstallException(kind.getLabel() + " 安装产物缺少版本 json: " + json);
        }

        Map<String, Object> root;
        try {
            root = Json.parseObject(json);
        } catch (IOException | RuntimeException e) {
            throw new InstallException(kind.getLabel() + " 版本 json 解析失败: " + e.getMessage());
        }

        String mainClass = Json.string(root, "mainClass", "");
        if (mainClass.isEmpty()) {
            throw new InstallException(kind.getLabel()
                    + " 版本 json 缺少 mainClass: " + json);
        }

        int libraries = Json.array(root, "libraries").size();
        if (libraries == 0) {
            throw new InstallException(kind.getLabel()
                    + " 版本 json 没有任何 libraries: " + json);
        }
    }
}