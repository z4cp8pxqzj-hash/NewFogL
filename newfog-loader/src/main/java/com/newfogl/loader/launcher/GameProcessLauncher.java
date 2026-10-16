package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GameProcessLauncher - 游戏进程拉起
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.3 节
 *
 * 职责：
 *   · 用 ProcessBuilder 拉起 Java 17 游戏进程
 *   · 转发游戏 stdout/stderr 到日志（Game 模块）
 *   · 等待进程退出，返回退出码
 *
 * 不负责：
 *   · 生成脚本（由 ScriptGenerator 负责）
 *   · 组装 JVM 参数（由 JvmArgsBuilder 负责）
 *   · 崩溃分析（由启动器侧 guardian 负责）
 *
 * 说明：
 *   · 加载器自身运行在 Java 21
 *   · 通过 javaPath 参数指定 Java 17 拉起游戏
 *   · 加载器进程存活到游戏退出，然后把退出码返回给 C++ 启动器
 *
 * 被依赖：
 *   · Main - 阶段10 拉起游戏
 */
public class GameProcessLauncher {

    /**
     * 拉起游戏进程
     *
     * @param javaPath   Java 17 可执行文件路径
     * @param gameDir    游戏目录
     * @param assetsDir  资源目录
     * @param jvmArgs    JVM 参数（已组装）
     * @param logger     日志
     * @return 游戏进程退出码，失败返回 -1
     */
    public static int launch(Path javaPath,
                             Path gameDir,
                             Path assetsDir,
                             List<String> jvmArgs,
                             NewFogLogger logger) {

        // 1. 检查关键路径
        if (javaPath == null || !Files.exists(javaPath)) {
            logger.error(LogModule.Game, "Java 可执行文件不存在: " + javaPath);
            return -1;
        }
        if (gameDir == null || !Files.exists(gameDir)) {
            logger.error(LogModule.Game, "游戏目录不存在: " + gameDir);
            return -1;
        }

        // 2. 组装命令行
        List<String> cmd = new ArrayList<>();
        cmd.add(javaPath.toAbsolutePath().toString());

        if (jvmArgs != null) {
            cmd.addAll(jvmArgs);
        }

        cmd.add("net.minecraft.client.main.Main");

        cmd.add("--gameDir");
        cmd.add(gameDir.toAbsolutePath().toString());

        if (assetsDir != null) {
            cmd.add("--assetsDir");
            cmd.add(assetsDir.toAbsolutePath().toString());
        }

        cmd.add("--version");
        cmd.add("1.20.1");

        // 3. 启动进程
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(gameDir.toFile());
        pb.redirectErrorStream(true);

        try {
            Process process = pb.start();
            logger.info(LogModule.Game, "游戏进程已启动, PID=" + process.pid());

            // 4. 后台线程转发 stdout/stderr
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        logger.info(LogModule.Game, line);
                    }
                } catch (IOException e) {
                    // 进程关闭时正常退出
                }
            });
            reader.setDaemon(true);
            reader.start();

            // 5. 等待进程结束
            int exitCode = process.waitFor();
            reader.join(2000);

            logger.info(LogModule.Game, "游戏进程退出, 退出码=" + exitCode);
            return exitCode;

        } catch (IOException e) {
            logger.error(LogModule.Game, "拉起游戏失败: " + e.getMessage());
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.error(LogModule.Game, "等待游戏进程被中断");
            return -1;
        }
    }
}