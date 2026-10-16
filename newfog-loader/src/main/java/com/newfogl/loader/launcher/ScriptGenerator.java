package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * ScriptGenerator - 启动脚本生成器
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.1、12.5 节
 *
 * 职责：
 *   · 渲染 .bat 启动脚本
 *   · 路径写成"相对脚本目录"的相对路径
 *   · UTF-8 无 BOM，CRLF 换行
 *
 * 不负责：
 *   · 组装 JVM 参数（由 JvmArgsBuilder 负责）
 *   · 拉起进程（由 GameProcessLauncher 负责）
 *   · 写 newfog-rules.json（由 LaunchPlanWriter 负责）
 *
 * 路径说明：
 *   · 文档 12.5 的模板基于 .minecraft 目录结构（%~dp0..）
 *   · 本实现改用 Path.relativize，让脚本不依赖固定层级
 *   · 生产环境和测试环境都能正确解析
 *
 * 被依赖：
 *   · Main - 阶段9 生成启动脚本
 */
public class ScriptGenerator {

    /**
     * 生成启动脚本
     *
     * @param scriptDir    脚本输出目录
     * @param instanceName 实例名（决定脚本文件名）
     * @param gameDir      游戏目录
     * @param modsDir      部署区（mods-deployed）
     * @param configDir    配置目录
     * @param assetsDir    资源目录
     * @param javaPath     Java 可执行文件路径
     * @param jvmArgs      已组装好的 JVM 参数
     * @param logger       日志
     * @return 生成的脚本路径
     */
    public static Path generate(Path scriptDir,
                                String instanceName,
                                Path gameDir,
                                Path modsDir,
                                Path configDir,
                                Path assetsDir,
                                String javaPath,
                                List<String> jvmArgs,
                                NewFogLogger logger) throws IOException {

        Files.createDirectories(scriptDir);

        String fileName = instanceName + ".bat";
        Path scriptPath = scriptDir.resolve(fileName);

        String nl = "\r\n";
        StringBuilder sb = new StringBuilder();

        sb.append("@echo off").append(nl);
        sb.append("chcp 65001 >nul").append(nl);
        sb.append("title New FogL - ").append(instanceName).append(nl);
        sb.append(nl);

        sb.append("set \"GAME_DIR=").append(rel(scriptDir, gameDir)).append("\"").append(nl);
        sb.append("set \"MODS_DIR=").append(rel(scriptDir, modsDir)).append("\"").append(nl);
        sb.append("set \"CONFIG_DIR=").append(rel(scriptDir, configDir)).append("\"").append(nl);
        sb.append("set \"ASSETS_DIR=").append(rel(scriptDir, assetsDir)).append("\"").append(nl);
        sb.append("set \"JAVA=").append(rel(scriptDir, Path.of(javaPath))).append("\"").append(nl);
        sb.append(nl);

        sb.append("cd /d \"%GAME_DIR%\"").append(nl);
        sb.append(nl);

        sb.append("\"%JAVA%\"");

        if (jvmArgs != null) {
            for (String arg : jvmArgs) {
                sb.append(" ^").append(nl).append("  ").append(arg);
            }
        }

        sb.append(" ^").append(nl).append("  -Dfabric.config.dir=\"%CONFIG_DIR%\"");
        sb.append(" ^").append(nl).append("  -cp \"%MODS_DIR%\\*\"");
        sb.append(" ^").append(nl).append("  net.minecraft.client.main.Main");
        sb.append(" ^").append(nl).append("  --gameDir \"%GAME_DIR%\"");
        sb.append(" ^").append(nl).append("  --assetsDir \"%ASSETS_DIR%\"");
        sb.append(" ^").append(nl).append("  --version 1.20.1");
        sb.append(nl).append(nl);

        sb.append("if errorlevel 1 (").append(nl);
        sb.append("    echo.").append(nl);
        sb.append("    echo [NewFogL] 游戏异常退出，错误码: %errorlevel%").append(nl);
        sb.append("    pause").append(nl);
        sb.append(")").append(nl);

        Files.writeString(scriptPath, sb.toString(), StandardCharsets.UTF_8);

        logger.info(LogModule.Launcher, "启动脚本已生成: " + scriptPath.getFileName());
        return scriptPath;
    }

    /**
     * 计算 target 相对 baseDir 的相对路径
     * 失败时回退为绝对路径
     */
    private static String rel(Path baseDir, Path target) {
        try {
            return baseDir.toAbsolutePath()
                    .relativize(target.toAbsolutePath())
                    .toString();
        } catch (Exception e) {
            return target.toAbsolutePath().toString();
        }
    }
}