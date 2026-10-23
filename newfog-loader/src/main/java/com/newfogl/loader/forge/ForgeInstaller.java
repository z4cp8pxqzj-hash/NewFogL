package com.newfogl.loader.forge;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

/**
 * ForgeInstaller - 一次性执行 Forge 官方安装器
 *
 * 职责：
 *   · 在实例首次接入 Forge 时执行 installer --installClient
 *   · 生成官方版本 json 与 libraries，供后续启动路径接管
 *   · 安装成功后写标记文件，避免每次都重复执行
 *
 * 不负责：
 *   · 启动参数解析（由 ForgeVersionReader / ForgeLaunchPlan 负责）
 *   · 网络下载本身（由官方安装器内部完成）
 *
 * 依赖：
 *   · NewFogLogger - 日志
 *
 * 被依赖：
 *   · Main - Forge 单加载器启动链的第一步
 *
 * 文档依据：03 号文档（mod加载器开发文档）第十部分
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ForgeInstaller {

    private final NewFogLogger logger;

    /**
     * @param logger 日志实例
     */
    public ForgeInstaller(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 确保 Forge 已安装
     *
     * 判断依据是“标记文件存在且版本 json 存在”，两者缺一就重新执行安装器
     *
     * @param javaPath     Java 可执行文件（Java 17 或 21 均可）
     * @param installerJar Forge 安装器 jar
     * @param mcDir        .minecraft 根目录
     * @param versionId    版本目录名，如 1.20.1-forge-47.4.28
     * @param markerFile   安装标记文件
     * @return 安装成功或已安装返回 true
     */
    public boolean ensureInstalled(Path javaPath,
                                   Path installerJar,
                                   Path mcDir,
                                   String versionId,
                                   Path markerFile) {
        Path versionJson = mcDir.resolve("versions")
                                .resolve(versionId)
                                .resolve(versionId + ".json");

        if (Files.exists(markerFile) && Files.exists(versionJson)) {
            logger.info(LogModule.Launcher, "Forge 已安装，跳过安装器: " + versionId);
            return true;
        }

        if (!Files.exists(javaPath)) {
            logger.error(LogModule.Launcher, "Java 不存在，无法执行 Forge 安装器: " + javaPath);
            return false;
        }
        if (!Files.exists(installerJar)) {
            logger.error(LogModule.Launcher, "找不到 Forge 安装器: " + installerJar);
            return false;
        }

        logger.info(LogModule.Launcher, "开始执行 Forge 安装器: " + installerJar);
        logger.info(LogModule.Launcher,
                "版本: " + versionId + "，目标目录: " + mcDir.toAbsolutePath());

        ProcessBuilder builder = new ProcessBuilder(
                javaPath.toString(),
                "-jar",
                installerJar.toString(),
                "--installClient",
                mcDir.toString());
        builder.directory(mcDir.toFile());
        builder.redirectErrorStream(true);

        try {
            Process process = builder.start();

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        logger.info(LogModule.Launcher, "[ForgeInstaller] " + line);
                    }
                }
            }

            int exitCode = process.waitFor();
            if (exitCode != 0) {
                logger.error(LogModule.Launcher,
                        "Forge 安装器退出码异常: " + exitCode);
                return false;
            }

            if (!Files.exists(versionJson)) {
                logger.error(LogModule.Launcher,
                        "安装器退出码为 0，但未找到版本文件: " + versionJson);
                return false;
            }

            Files.createDirectories(markerFile.getParent());
            Files.writeString(markerFile,
                    "version=" + versionId + System.lineSeparator()
                            + "installedAt=" + LocalDateTime.now() + System.lineSeparator(),
                    StandardCharsets.UTF_8);

            logger.info(LogModule.Launcher, "Forge 安装完成: " + versionId);
            return true;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.error(LogModule.Launcher, "Forge 安装器被中断");
            return false;
        } catch (IOException e) {
            logger.error(LogModule.Launcher,
                    "Forge 安装器执行失败: " + e.getMessage());
            return false;
        }
    }
}