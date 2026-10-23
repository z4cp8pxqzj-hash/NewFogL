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
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * LoaderInstallService - 三大加载器安装器执行
 *
 * 职责：
 *   · 校验本地安装器 jar（存在性 + SHA-1）
 *   · 按加载器调用官方安装器命令，生成版本 json 与 libraries
 *   · 安装后在 versions 目录里定位生成的版本，并写安装标记
 *
 * 不负责：
 *   · 下载安装器（由启动器或用户按 InstallerCatalog 的地址准备）
 *   · 启动路径接管（还需要读取版本 json 拼接 classpath，属于后续阶段）
 *
 * 说明：
 *   · Forge / NeoForge：installer --installClient <mcDir>
 *   · Fabric：installer client -dir <mcDir> -mcversion <mc> -loader <ver> -noprofile
 *   · 安装器执行时仍可能联网补全依赖库；"离线"指安装器文件本身随包分发
 */
public final class LoaderInstallService {

    /** 安装器最长执行时间：15 分钟 */
    private static final long TIMEOUT_MINUTES = 15;

    private final NewFogLogger logger;

    /**
     * @param logger 日志实例
     */
    public LoaderInstallService(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 确保指定加载器已安装
     *
     * @param kind         加载器类型
     * @param javaPath     执行安装器的 Java（建议 jre-21）
     * @param mcDir        .minecraft 根目录
     * @param installerDir 安装器所在目录
     * @return 安装结果
     */
    public InstallResult ensureInstalled(LoaderKind kind,
                                         Path javaPath,
                                         Path mcDir,
                                         Path installerDir) {
        InstallerCatalog.Spec spec = InstallerCatalog.spec(kind);
        if (spec == null) {
            return InstallResult.failed("不支持的加载器类型: " + kind);
        }

        // 1. 已有版本 json 时直接复用
        Path existing = mcDir.resolve("versions")
                .resolve(spec.versionIdHint)
                .resolve(spec.versionIdHint + ".json");
        if (Files.exists(existing)) {
            logger.info(LogModule.Launcher,
                    spec.kind.getLabel() + " 已安装: " + spec.versionIdHint);
            return InstallResult.ok(spec.versionIdHint, existing, "已安装，跳过");
        }

        // 2. 检查 Java 与安装器
        if (javaPath == null || !Files.exists(javaPath)) {
            return InstallResult.failed("执行安装器的 Java 不存在: " + javaPath);
        }

        Path installer = installerDir.resolve(spec.fileName);
        if (!Files.exists(installer)) {
            return InstallResult.failed("找不到 " + spec.kind.getLabel()
                    + " 安装器: " + installer
                    + "\n请把安装器放到该目录，或从以下地址下载：\n"
                    + spec.url
                    + (spec.mirrorUrl.isEmpty() ? "" : "\n镜像: " + spec.mirrorUrl));
        }

        String sha1 = sha1(installer);
        if (sha1.isEmpty() || !sha1.equalsIgnoreCase(spec.sha1)) {
            return InstallResult.failed("安装器校验失败: " + installer
                    + "\n期望 SHA-1: " + spec.sha1
                    + "\n实际 SHA-1: " + (sha1.isEmpty() ? "读取失败" : sha1));
        }

        // 3. 组装命令
        List<String> cmd = new ArrayList<>();
        cmd.add(javaPath.toString());
        cmd.add("-jar");
        cmd.add(installer.toString());

        if (spec.kind == LoaderKind.FABRIC) {
            cmd.add("client");
            cmd.add("-dir");
            cmd.add(mcDir.toString());
            cmd.add("-mcversion");
            cmd.add(spec.mcVersion);
            cmd.add("-loader");
            cmd.add(spec.loaderVersion);
            cmd.add("-noprofile");
        } else {
            cmd.add("--installClient");
            cmd.add(mcDir.toString());
        }

        logger.info(LogModule.Launcher,
                "开始执行 " + spec.kind.getLabel() + " 安装器: " + installer.getFileName());
        logger.info(LogModule.Launcher,
                "目标目录: " + mcDir.toAbsolutePath() + "，游戏版本: " + spec.mcVersion);

        long startedAt = System.currentTimeMillis();
        StringBuilder tail = new StringBuilder();

        // 4. 执行并转发输出
        // 安装器由外部 Java 运行，输出编码跟随系统；Java 21 默认 UTF-8，
        // 但子进程仍用本地编码（中文 Windows 为 GBK），必须按 sun.jnu.encoding 解码
        Charset outputCharset;
        try {
            outputCharset = Charset.forName(
                    System.getProperty("sun.jnu.encoding", "GBK"));
        } catch (Exception e) {
            outputCharset = StandardCharsets.UTF_8;
        }
        ProcessBuilder builder = new ProcessBuilder(cmd);
        builder.directory(mcDir.toFile());
        builder.redirectErrorStream(true);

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

            boolean finished = process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES);
            if (!finished) {
                process.destroyForcibly();
                return InstallResult.failed(spec.kind.getLabel()
                        + " 安装器超时（" + TIMEOUT_MINUTES + " 分钟），已强制结束");
            }

            int exitCode = process.exitValue();
            if (exitCode != 0) {
                // 精简 JRE 缺少 java.desktop 时，安装器一启动就会报 AWT 类找不到
                if (tail.indexOf("java/awt") >= 0 || tail.indexOf("java.desktop") >= 0) {
                    return InstallResult.failed(spec.kind.getLabel()
                            + " 安装器需要完整 JDK（含 java.desktop），"
                            + "当前 Java 是精简运行环境，请改用完整 JDK 21 执行安装");
                }
                return InstallResult.failed(spec.kind.getLabel()
                        + " 安装器退出码异常: " + exitCode);
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return InstallResult.failed(spec.kind.getLabel() + " 安装器被中断");
        } catch (IOException e) {
            return InstallResult.failed(spec.kind.getLabel()
                    + " 安装器执行失败: " + e.getMessage());
        }

        // 5. 定位安装产物
        Path versionJson = locateVersionJson(mcDir, spec, startedAt);
        if (versionJson == null) {
            return InstallResult.failed(spec.kind.getLabel()
                    + " 安装器退出码为 0，但 versions 目录里没有找到新版本 json");
        }

        String versionId = versionJson.getParent().getFileName().toString();

        // 6. 写标记，方便人工核对安装时间
        try {
            Path marker = mcDir.resolve("NewFogL").resolve("installers")
                    .resolve(spec.kind.getKey() + "-" + spec.loaderVersion + ".done");
            Files.createDirectories(marker.getParent());
            Files.writeString(marker,
                    "version=" + versionId + System.lineSeparator()
                            + "installedAt=" + LocalDateTime.now() + System.lineSeparator(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn(LogModule.Launcher, "安装标记写入失败: " + e.getMessage());
        }

        logger.info(LogModule.Launcher,
                spec.kind.getLabel() + " 安装完成: " + versionId);
        return InstallResult.ok(versionId, versionJson, "安装完成");
    }

    /**
     * 在 versions 目录里定位安装器生成的版本 json
     *
     * @param mcDir      .minecraft 根目录
     * @param spec       安装器描述
     * @param startedAt  安装开始时间（毫秒）
     * @return 匹配的 json；找不到返回 null
     */
    private Path locateVersionJson(Path mcDir,
                                   InstallerCatalog.Spec spec,
                                   long startedAt) {
        Path versionsDir = mcDir.resolve("versions");
        if (!Files.isDirectory(versionsDir)) return null;

        // 先按预期目录名找，最稳
        Path hint = versionsDir.resolve(spec.versionIdHint)
                .resolve(spec.versionIdHint + ".json");
        if (Files.exists(hint)) return hint;

        Path best = null;
        long bestTime = -1;

        try (Stream<Path> stream = Files.list(versionsDir)) {
            List<Path> candidates = stream
                    .filter(Files::isDirectory)
                    .collect(Collectors.toList());

            for (Path dir : candidates) {
                String name = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                // 用版本号做区分：Forge/NeoForge 的版本目录都带 forge 字样，
                // 按 token（47.4.28 / 47.1.106 / fabric-loader）匹配才不会互相认错
                if (!name.contains(spec.versionToken.toLowerCase(Locale.ROOT))) continue;

                Path json = dir.resolve(dir.getFileName().toString() + ".json");
                if (!Files.exists(json)) continue;

                // 允许 3 秒误差：安装器写文件可能早于进程完全退出
                long modified = Files.getLastModifiedTime(json).toMillis();
                if (modified + 3000 < startedAt) continue;

                if (modified > bestTime) {
                    bestTime = modified;
                    best = json;
                }
            }
        } catch (IOException e) {
            logger.warn(LogModule.Launcher,
                    "扫描 versions 目录失败: " + e.getMessage());
        }
        return best;
    }

    /**
     * 计算文件 SHA-1
     *
     * @param file 文件
     * @return 小写十六进制；失败返回空串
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
