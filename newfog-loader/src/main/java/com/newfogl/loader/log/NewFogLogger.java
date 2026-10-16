package com.newfogl.loader.log;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * NewFogLogger - 日志系统主类
 *
 * 文档依据：03 号文档（mod加载器开发文档）13.1、13.2 节
 *
 * 职责：
 *   · 格式化日志行：[时间戳] [级别] [模块] 消息
 *   · 同时输出到控制台和文件
 *   · 控制台只输出加载器和游戏日志（在 ConsoleModules 白名单里）
 *
 * 格式：
 *   · 时间戳：yyyy-MM-dd HH:mm:ss（精确到秒）
 *   · 级别：DEBUG / INFO / WARN / ERROR / FATAL
 *   · 模块：Scanner / PreFlight / Resolver / Arbiter / Deploy / Launcher / Game
 *
 * 规则：
 *   · DEBUG 默认开启
 *   · 所有日志写入文件
 *   · 控制台只输出 ConsoleModules 里的模块
 */
public class NewFogLogger {

    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path logFile;
    private final PrintWriter writer;
    private boolean debugEnabled = true;

    public NewFogLogger(Path logFile) throws IOException {
        this.logFile = logFile;

        // 首次写入前检查是否需要轮转
        LogRotator.rotateIfNeeded(logFile);

        // 确保父目录存在
        Path parent = logFile.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }

        // 以追加方式打开，UTF-8 编码
        this.writer = new PrintWriter(
                Files.newBufferedWriter(
                        logFile,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND
                ),
                true  // 自动 flush
        );
    }

    public void setDebugEnabled(boolean enabled) {
        this.debugEnabled = enabled;
    }

    public void debug(LogModule module, String message) {
        if (!debugEnabled) return;
        write(LogLevel.DEBUG, module, message);
    }

    public void info(LogModule module, String message) {
        write(LogLevel.INFO, module, message);
    }

    public void warn(LogModule module, String message) {
        write(LogLevel.WARN, module, message);
    }

    public void error(LogModule module, String message) {
        write(LogLevel.ERROR, module, message);
    }

    public void fatal(LogModule module, String message) {
        write(LogLevel.FATAL, module, message);
    }

    public void close() {
        if (writer != null) {
            writer.close();
        }
    }

    /**
     * 内部方法：格式化并输出一行日志
     */
    private void write(LogLevel level, LogModule module, String message) {
        String line = "[" + LocalDateTime.now().format(FMT) + "] "
                + "[" + level.name() + "] "
                + "[" + module.getName() + "] "
                + message;

        // 写入文件
        writer.println(line);

        // 输出到控制台（只输出 ConsoleModules 白名单里的模块）
        if (isConsoleModule(module)) {
            System.out.println(line);
        }
    }

    /**
     * 判断某个模块的日志是否要输出到控制台
     *
     * 文档依据：03 号文档 13.1 节
     * 控制台只输出加载器和游戏日志
     */
    private boolean isConsoleModule(LogModule module) {
        switch (module) {
            case Scanner:
            case PreFlight:
            case Resolver:
            case Arbiter:
            case Deploy:
            case Launcher:
            case Game:
                return true;
            default:
                return false;
        }
    }
}