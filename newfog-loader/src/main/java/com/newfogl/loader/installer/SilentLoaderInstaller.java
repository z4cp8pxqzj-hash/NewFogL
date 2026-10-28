package com.newfogl.loader.installer;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * SilentLoaderInstaller - 三大加载器静默安装
 *
 * 文档依据：03 号文档第十一部分（安装器）、12.3 节（启动路径接管）
 *
 * 职责：
 *   · 在临时目录里静默执行官方安装器
 *   · 校验临时目录里确实生成了版本 json
 *   · 把版本目录搬进 NewFogL/loaders（不写进 versions），库按缺失补全
 *   · 成功后删除临时目录，失败时保留以便排查
 *
 * 不负责：
 *   · 下载与释放安装器（由启动器按 InstallerCatalog 准备）
 *   · 版本 json 合并与启动命令构建（由 VersionJsonMerger / LaunchCommandBuilder 负责）
 *
 * 依赖：
 *   · InstallerCatalog - 安装器版本、文件名、SHA-1
 *   · InstallResult    - 统一结果
 *   · NewFogLogger     - 日志
 *
 * 被依赖：
 *   · InstallStage - 加载器管线的安装阶段
 */
public final class SilentLoaderInstaller {

    /** 安装器最长执行时间：15 分钟 */
    private static final long TIMEOUT_MINUTES = 15;
    /** 原版版本号，安装器需要它作为父版本 */
    private static final String VANILLA_VERSION = "1.20.1";

    private final NewFogLogger logger;

    /**
     * @param logger 日志实例
     */
    public SilentLoaderInstaller(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 静默安装指定加载器
     *
     * @param kind         加载器类型
     * @param javaPath     执行安装器的 Java 21，不能为 null
     * @param mcDir        .minecraft 根目录
     * @param installerDir 安装器所在目录
     * @return 安装结果
     */
    public InstallResult install(LoaderKind kind,
                                 Path javaPath,
                                 Path mcDir,
                                 Path installerDir) {
        InstallerCatalog.Spec spec = InstallerCatalog.spec(kind);
        if (spec == null) {
            return InstallResult.failed("不支持的加载器类型: " + kind);
        }

        if (javaPath == null || !Files.isRegularFile(javaPath)) {
            return InstallResult.failed("未找到可用于运行安装器的 Java 21");
        }

        Path marker = mcDir.resolve("NewFogL")
                .resolve("installers")
                .resolve(spec.kind.getKey() + "-" + spec.loaderVersion + ".done");

        // 安装产物放在启动器自己的目录里，不混进 versions。
        // 放 versions 时，目录名带着游戏版本号，很容易被当成实验版本删掉，
        // 删掉后整条启动链就断了
        Path store = loaderStore(mcDir, spec);

        Path installed = readInstalledJson(marker, store);
        if (installed != null) {
            logger.info(LogModule.Launcher,
                    spec.kind.getLabel() + " 已安装，复用: " + installed.getParent().getFileName());
            return InstallResult.ok(installed.getParent().getFileName().toString(),
                    installed, "已安装，跳过");
        }

        Path tempDir = mcDir.resolve("NewFogL")
                .resolve("temp")
                .resolve("installer")
                .resolve(spec.kind.getKey() + "-" + spec.loaderVersion
                        + "-" + System.currentTimeMillis());

        String source;
        try {
            Files.createDirectories(tempDir);

            source = "installer";
            String error = runInstaller(spec, javaPath, installerDir, mcDir, tempDir);
            if (error != null) {
                logger.error(LogModule.Launcher, error);
                return InstallResult.failed(error + "\n临时目录保留: " + tempDir);
            }

            Path tempJson = findVersionJson(tempDir, spec);
            if (tempJson == null) {
                String message = spec.kind.getLabel()
                        + " 安装产物里没有找到版本 json\n临时目录保留: " + tempDir;
                logger.error(LogModule.Launcher, message);
                return InstallResult.failed(message);
            }

            String versionId = tempJson.getParent().getFileName().toString();

            mergeVersion(tempJson.getParent(), store);
            int copiedLibraries = mergeLibraries(tempDir, mcDir);

            Path mergedJson = store.resolve(versionId).resolve(versionId + ".json");
            if (!Files.exists(mergedJson)) {
                String message = "合并后仍未找到版本 json: " + mergedJson
                        + "\n临时目录保留: " + tempDir;
                logger.error(LogModule.Launcher, message);
                return InstallResult.failed(message);
            }

            writeMarker(marker, versionId, source);
            deleteTree(tempDir);

            String detail = "安装完成，libraries 新增 " + copiedLibraries + " 个文件";
            logger.info(LogModule.Launcher,
                    spec.kind.getLabel() + " " + detail + "，版本目录: " + versionId);
            return InstallResult.ok(versionId, mergedJson, detail);

        } catch (IOException e) {
            String message = spec.kind.getLabel() + " 静默安装失败: " + e.getMessage()
                    + "\n临时目录保留: " + tempDir;
            logger.error(LogModule.Launcher, message);
            return InstallResult.failed(message);
        }
    }

    // ------------------------------------------------------------------
    // 安装器执行
    // ------------------------------------------------------------------

    /**
     * 在临时目录里执行官方安装器
     *
     * @param spec         安装器描述
     * @param javaPath     执行安装器的 Java
     * @param installerDir 安装器目录
     * @param mcDir        真实 .minecraft 根，仅用于复制原版骨架
     * @param tempDir      临时目标目录
     * @return 失败原因；成功返回 null
     */
    private String runInstaller(InstallerCatalog.Spec spec,
                                Path javaPath,
                                Path installerDir,
                                Path mcDir,
                                Path tempDir) {
        if (javaPath == null || !Files.exists(javaPath)) {
            return "执行安装器的 Java 不存在: " + javaPath;
        }

        Path installer = installerDir.resolve(spec.fileName);
        if (!Files.exists(installer)) {
            return "找不到 " + spec.kind.getLabel() + " 安装器: " + installer
                    + "\n请把安装器放到该目录：\n" + spec.url;
        }

        String sha1 = sha1(installer);
        if (!spec.sha1.equalsIgnoreCase(sha1)) {
            return "安装器校验失败: " + installer
                    + "\n期望 SHA-1: " + spec.sha1
                    + "\n实际 SHA-1: " + (sha1.isEmpty() ? "读取失败" : sha1);
        }

        try {
            if (!prepareVanillaSkeleton(tempDir, mcDir)) {
                return "找不到原版 " + VANILLA_VERSION + " 版本文件，无法执行安装器";
            }
        } catch (IOException e) {
            return "准备安装器前置文件失败: " + e.getMessage();
        }

        List<String> command = new ArrayList<>();
        command.add(javaPath.toString());
        command.add("-jar");
        command.add(installer.toString());

        if (spec.kind == LoaderKind.FABRIC) {
            command.add("client");
            command.add("-dir");
            command.add(tempDir.toString());
            command.add("-mcversion");
            command.add(spec.mcVersion);
            command.add("-loader");
            command.add(spec.loaderVersion);
            command.add("-noprofile");
        } else {
            command.add("--installClient");
            command.add(tempDir.toString());
        }

        logger.info(LogModule.Launcher,
                "执行 " + spec.kind.getLabel() + " 安装器，目标临时目录: " + tempDir);

        Charset outputCharset;
        try {
            outputCharset = Charset.forName(System.getProperty("sun.jnu.encoding", "GBK"));
        } catch (Exception e) {
            outputCharset = StandardCharsets.UTF_8;
        }

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(tempDir.toFile());
        builder.redirectErrorStream(true);

        StringBuilder tail = new StringBuilder();
        try {
            Process process = builder.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), outputCharset))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    logger.info(LogModule.Launcher, "[Installer] " + line);
                    tail.append(line).append('\n');
                    if (tail.length() > 4000) {
                        tail.delete(0, tail.length() - 4000);
                    }
                }
            }

            if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                return spec.kind.getLabel() + " 安装器超时（" + TIMEOUT_MINUTES + " 分钟）";
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                if (tail.indexOf("java/awt") >= 0 || tail.indexOf("java.desktop") >= 0) {
                    return spec.kind.getLabel()
                            + " 安装器需要完整 JDK（含 java.desktop），当前是精简运行环境";
                }
                return spec.kind.getLabel() + " 安装器退出码异常: " + exitCode;
            }
            return null;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return spec.kind.getLabel() + " 安装器被中断";
        } catch (IOException e) {
            return spec.kind.getLabel() + " 安装器执行失败: " + e.getMessage();
        }
    }

    /**
     * 给安装器准备最小可用环境
     *
     * Forge 安装器要读 launcher_profiles.json，Fabric 安装器要读原版 version json，
     * 两者缺一个就会直接退出，所以临时目录里必须先摆好这两样。
     *
     * @param tempDir 临时目录
     * @param mcDir   真实 .minecraft 根
     * @return 原版文件齐备返回 true
     * @throws IOException 复制失败
     */
    private boolean prepareVanillaSkeleton(Path tempDir, Path mcDir) throws IOException {
        Path sourceDir = findVanillaDir(mcDir);
        if (sourceDir == null) {
            return false;
        }
        Path sourceJson = sourceDir.resolve(VANILLA_VERSION + ".json");

        Path targetDir = tempDir.resolve("versions").resolve(VANILLA_VERSION);
        Files.createDirectories(targetDir);
        Files.copy(sourceJson, targetDir.resolve(VANILLA_VERSION + ".json"),
                StandardCopyOption.REPLACE_EXISTING);

        Path sourceJar = sourceDir.resolve(VANILLA_VERSION + ".jar");
        if (Files.exists(sourceJar)) {
            Files.copy(sourceJar, targetDir.resolve(VANILLA_VERSION + ".jar"),
                    StandardCopyOption.REPLACE_EXISTING);
        }

        Path profiles = tempDir.resolve("launcher_profiles.json");
        Files.writeString(profiles,
                "{\"profiles\":{},\"settings\":{},\"version\":3}",
                StandardCharsets.UTF_8);
        return true;
    }

    /**
     * 找一份可用的原版版本目录
     *
     * 标准布局是 versions/1.20.1，但导入的实例会把原版文件放在自己的版本目录里，
     * 例如 versions/实例名/1.20.1.json。这里按运行时实际存在的文件判断，
     * 不写死目录名，避免导入的实例一律装不上。
     *
     * 优先级：
     *   1. versions/1.20.1/1.20.1.json
     *   2. versions 下任意含 1.20.1.json 的子目录
     *
     * @param mcDir 真实 .minecraft 根
     * @return 原版版本目录；找不到返回 null
     * @throws IOException 列目录失败
     */
    private Path findVanillaDir(Path mcDir) throws IOException {
        Path standard = mcDir.resolve("versions").resolve(VANILLA_VERSION);
        if (Files.exists(standard.resolve(VANILLA_VERSION + ".json"))) {
            return standard;
        }

        Path versionsDir = mcDir.resolve("versions");
        if (!Files.isDirectory(versionsDir)) {
            return null;
        }

        try (Stream<Path> stream = Files.list(versionsDir)) {
            List<Path> dirs = stream.filter(Files::isDirectory).collect(Collectors.toList());
            for (Path dir : dirs) {
                String name = dir.getFileName().toString();
                // 跳过合并过程中的临时目录
                if (name.contains(".tmp-")) {
                    continue;
                }
                if (Files.exists(dir.resolve(VANILLA_VERSION + ".json"))) {
                    return dir;
                }
            }
        }
        return null;
    }

    /**
     * 加载器安装产物的存放目录
     *
     * 位置：NewFogL/loaders/加载器/游戏版本
     * 放在这里而不是 versions，是为了让 versions 目录只保留真正的游戏版本，
     * 避免安装产物被误认为可以删除的实验版本。
     *
     * @param mcDir 真实 .minecraft 根
     * @param spec  安装器描述
     * @return 存放根目录
     */
    private Path loaderStore(Path mcDir, InstallerCatalog.Spec spec) {
        return mcDir.resolve("NewFogL")
                .resolve("loaders")
                .resolve(spec.kind.getKey())
                .resolve(spec.mcVersion);
    }

    // ------------------------------------------------------------------
    // 合并到真实目录
    // ------------------------------------------------------------------

    /**
     * 把临时版本目录整体搬到存放根目录
     *
     * 先复制到同级 .tmp 目录，再删旧目录、改名，避免复制一半断电后
     * 留下一个缺文件的版本目录。
     *
     * @param sourceVersionDir 临时目录里的版本目录
     * @param storeRoot        安装产物存放根目录
     * @throws IOException 复制或改名失败
     */
    private void mergeVersion(Path sourceVersionDir, Path storeRoot) throws IOException {
        String versionId = sourceVersionDir.getFileName().toString();
        Files.createDirectories(storeRoot);

        Path target = storeRoot.resolve(versionId);
        Path staging = storeRoot.resolve(versionId + ".tmp-" + System.nanoTime());

        copyTree(sourceVersionDir, staging);
        if (Files.exists(target)) {
            deleteTree(target);
        }
        Files.move(staging, target);
    }

    /**
     * 把临时 libraries 补进真实 libraries
     *
     * 只补缺失或大小不同的文件，已有且大小一致的直接跳过。
     * 安装产物里的库有上万个文件，全量复制太慢，这一步能省掉绝大部分。
     *
     * @param tempDir 临时目录
     * @param mcDir   真实 .minecraft 根
     * @return 实际复制的文件数
     * @throws IOException 复制失败
     */
    private int mergeLibraries(Path tempDir, Path mcDir) throws IOException {
        Path source = tempDir.resolve("libraries");
        if (!Files.isDirectory(source)) {
            return 0;
        }

        Path targetRoot = mcDir.resolve("libraries");
        int copied = 0;

        List<Path> files;
        try (Stream<Path> stream = Files.walk(source)) {
            files = stream.filter(Files::isRegularFile).collect(Collectors.toList());
        }

        for (Path file : files) {
            Path target = targetRoot.resolve(source.relativize(file).toString());
            if (Files.exists(target) && Files.size(target) == Files.size(file)) {
                continue;
            }
            Files.createDirectories(target.getParent());
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            copied++;
        }
        return copied;
    }

    // ------------------------------------------------------------------
    // 文件与目录工具
    // ------------------------------------------------------------------

    /**
     * 在临时目录里找安装器生成的版本 json
     *
     * @param tempDir 临时目录
     * @param spec    安装器描述
     * @return 版本 json；找不到返回 null
     * @throws IOException 列目录失败
     */
    private Path findVersionJson(Path tempDir, InstallerCatalog.Spec spec) throws IOException {
        Path versionsDir = tempDir.resolve("versions");

        Path hint = versionsDir.resolve(spec.versionIdHint)
                .resolve(spec.versionIdHint + ".json");
        if (Files.exists(hint)) {
            return hint;
        }
        if (!Files.isDirectory(versionsDir)) {
            return null;
        }

        Path best = null;
        long bestTime = -1;
        try (Stream<Path> stream = Files.list(versionsDir)) {
            for (Path dir : stream.filter(Files::isDirectory).collect(Collectors.toList())) {
                String name = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!name.contains(spec.versionToken.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                Path json = dir.resolve(dir.getFileName().toString() + ".json");
                if (!Files.exists(json)) {
                    continue;
                }
                long modified = Files.getLastModifiedTime(json).toMillis();
                if (modified > bestTime) {
                    bestTime = modified;
                    best = json;
                }
            }
        }
        return best;
    }

    /**
     * 读取安装标记里记录的版本 json
     *
     * @param marker    标记文件
     * @param storeRoot 安装产物存放根目录
     * @return 版本 json；标记缺失或指向的文件不存在时返回 null
     */
    private Path readInstalledJson(Path marker, Path storeRoot) {
        if (!Files.exists(marker)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(marker, StandardCharsets.UTF_8)) {
                if (!line.startsWith("version=")) {
                    continue;
                }
                String versionId = line.substring("version=".length()).trim();
                if (versionId.isEmpty()) {
                    continue;
                }
                Path json = storeRoot.resolve(versionId).resolve(versionId + ".json");
                if (Files.exists(json)) {
                    return json;
                }
            }
        } catch (IOException e) {
            logger.warn(LogModule.Launcher, "读取安装标记失败: " + e.getMessage());
        }
        return null;
    }

    /**
     * 写安装标记
     *
     * @param marker    标记文件
     * @param versionId 版本目录名
     * @param source    安装来源
     * @throws IOException 写入失败
     */
    private void writeMarker(Path marker, String versionId, String source) throws IOException {
        Files.createDirectories(marker.getParent());
        Files.writeString(marker,
                "version=" + versionId + System.lineSeparator()
                        + "source=" + source + System.lineSeparator()
                        + "installedAt=" + LocalDateTime.now() + System.lineSeparator(),
                StandardCharsets.UTF_8);
    }

    /**
     * 递归复制目录
     *
     * @param source 源目录
     * @param target 目标目录
     * @throws IOException 复制失败
     */
    private void copyTree(Path source, Path target) throws IOException {
        List<Path> paths;
        try (Stream<Path> stream = Files.walk(source)) {
            paths = stream.collect(Collectors.toList());
        }
        for (Path path : paths) {
            Path dest = target.resolve(source.relativize(path).toString());
            if (Files.isDirectory(path)) {
                Files.createDirectories(dest);
            } else {
                Files.createDirectories(dest.getParent());
                Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * 递归删除目录
     *
     * @param root 目录
     * @throws IOException 删除失败
     */
    private void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        List<Path> paths;
        try (Stream<Path> stream = Files.walk(root)) {
            paths = stream.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        }
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }

    /**
     * 计算文件 SHA-1
     *
     * @param file 文件
     * @return 小写十六进制；读取失败返回空串
     */
    private String sha1(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (var in = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest()) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}