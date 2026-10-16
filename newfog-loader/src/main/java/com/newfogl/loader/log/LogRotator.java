package com.newfogl.loader.log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * LogRotator - 日志轮转
 *
 * 文档依据：03 号文档（mod加载器开发文档）13.3 节
 *
 * 职责：
 *   · 检查日志文件是否超过大小上限
 *   · 超过时切分，保留最近 N 个历史文件
 *
 * 规则：
 *   · 单文件超过 10 MB 自动切分
 *   · 保留最近 5 个历史文件
 *   · 命名：runtime.log -> runtime-1.log -> runtime-2.log -> ...
 *   · 超出 5 个的自动删除最旧的
 */
public class LogRotator {

    private static final long MAX_SIZE = 10L * 1024 * 1024;
    private static final int MAX_HISTORY = 5;

    /**
     * 检查是否需要轮转，需要就执行
     *
     * @param logFile 日志文件路径
     */
    public static void rotateIfNeeded(Path logFile) {
        try {
            if (!Files.exists(logFile)) {
                return;
            }
            if (Files.size(logFile) < MAX_SIZE) {
                return;
            }
            rotate(logFile);
        } catch (IOException e) {
            // 轮转失败不影响程序运行
            System.err.println("日志轮转失败: " + e.getMessage());
        }
    }

    /**
     * 执行轮转
     *
     * @param logFile 日志文件路径
     */
    private static void rotate(Path logFile) throws IOException {
        Path dir = logFile.getParent();
        String baseName = getBaseName(logFile.getFileName().toString());

        // 删除最旧的历史文件
        Path oldest = dir.resolve(baseName + "-" + MAX_HISTORY + ".log");
        Files.deleteIfExists(oldest);

        // 历史文件依次后移：runtime-4.log -> runtime-5.log
        for (int i = MAX_HISTORY - 1; i >= 1; i--) {
            Path from = dir.resolve(baseName + "-" + i + ".log");
            Path to = dir.resolve(baseName + "-" + (i + 1) + ".log");
            if (Files.exists(from)) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        // 当前文件重命名为 runtime-1.log
        Path first = dir.resolve(baseName + "-1.log");
        Files.move(logFile, first, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * 从文件名里提取基础名
     * runtime.log -> runtime
     */
    private static String getBaseName(String fileName) {
        if (fileName.endsWith(".log")) {
            return fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }
}