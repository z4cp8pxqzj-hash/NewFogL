package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * ScriptGenerator - 启动脚本生成器
 *
 * 文档依据：03 号文档 12.1、12.5 节
 *
 * 职责：
 *   · 渲染 .bat 启动脚本
 *   · 脚本调用加载器入口 Main，与启动器点“启动”走同一条路径
 *   · 路径写成相对脚本目录的相对路径，ANSI（GBK）无 BOM，CRLF 换行
 *
 * 不负责：
 *   · 组装 JVM 参数（由 JvmArgsBuilder 负责）
 *   · 冒充玩家身份（脚本不携带用户名、UUID、令牌）
 *   · 拉起进程（由 GameProcessLauncher 负责）
 *
 * 说明：
 *   · 脚本只负责把与启动器相同的具名参数交给 Main，
 *     扫描、预检、部署、启动计划都会照常执行，不能被跳过
 *   · 身份由加载器按启动器的登录状态处理：已登录用真实身份，
 *     未登录按离线规则处理，脚本里不出现任何可复用的凭据
 *
 * @author NewFogL
 * @since 1.0.0
 */
public class ScriptGenerator {

    private static final String MAIN_CLASS = "com.newfogl.loader.Main";

    /**
     * 生成启动脚本
     *
     * @param scriptDir       脚本输出目录
     * @param instanceName    实例名（决定脚本文件名）
     * @param modsDir         模组源目录
     * @param cacheDir        缓存与部署区根目录
     * @param versionsDir     实例目录
     * @param configPath      instance.json
     * @param logFile         日志文件
     * @param javaPath        加载器使用的 Java
     * @param loaderClasspath 加载器自身类路径
     * @param logger          日志
     * @return 生成的脚本路径
     */
    public static Path generate(Path scriptDir,
                                String instanceName,
                                Path modsDir,
                                Path cacheDir,
                                Path versionsDir,
                                Path configPath,
                                Path logFile,
                                String javaPath,
                                String loaderClasspath,
                                NewFogLogger logger) throws IOException {

        Files.createDirectories(scriptDir);

        // M04-007 修复：实例名参与 .bat 文件名、title 与命令行，须白名单
        // 清洗——Windows 非法文件名字符会让脚本落盘失败，& ^ | < > 引号
        // 换行等 bat 元字符会破坏命令行边界（脚本由 cmd 解释）
        String safeInstance = sanitizeInstanceName(instanceName, logger);
        Path scriptPath = scriptDir.resolve(safeInstance + ".bat");

        String nl = "\r\n";
        StringBuilder sb = new StringBuilder();

        sb.append("@echo off").append(nl);
        sb.append("chcp 936 >nul").append(nl);
        sb.append("title New FogL - ").append(safeInstance).append(nl);
        sb.append(nl);

        sb.append("set \"MODS_DIR=").append(rel(scriptDir, modsDir)).append("\"").append(nl);
        sb.append("set \"CACHE_DIR=").append(rel(scriptDir, cacheDir)).append("\"").append(nl);
        sb.append("set \"VERSIONS_DIR=").append(rel(scriptDir, versionsDir)).append("\"").append(nl);
        sb.append("set \"CONFIG_FILE=").append(rel(scriptDir, configPath)).append("\"").append(nl);
        sb.append("set \"LOG_FILE=").append(rel(scriptDir, logFile)).append("\"").append(nl);
        sb.append("set \"JAVA=").append(rel(scriptDir, Path.of(javaPath))).append("\"").append(nl);
        sb.append("set \"LOADER_CP=").append(loaderClasspath == null ? "" : loaderClasspath)
          .append("\"").append(nl);
        sb.append(nl);

        // 与启动器点“启动”时传给加载器的参数完全一致
        // M04-007：--instance 值加双引号，清洗后的实例名不含引号，安全
        sb.append("\"%JAVA%\" -cp \"%LOADER_CP%\" ").append(MAIN_CLASS);
        sb.append(" ^").append(nl).append("  --instance \"").append(safeInstance).append("\"");
        sb.append(" ^").append(nl).append("  --mods-dir \"%MODS_DIR%\"");
        sb.append(" ^").append(nl).append("  --cache-dir \"%CACHE_DIR%\"");
        sb.append(" ^").append(nl).append("  --versions-dir \"%VERSIONS_DIR%\"");
        sb.append(" ^").append(nl).append("  --config \"%CONFIG_FILE%\"");
        sb.append(" ^").append(nl).append("  --log-file \"%LOG_FILE%\"");
        sb.append(nl).append(nl);

        sb.append("if errorlevel 1 (").append(nl);
        sb.append("    echo.").append(nl);
        sb.append("    echo [NewFogL] Launch failed, exit code: %errorlevel%").append(nl);
        sb.append("    pause").append(nl);
        sb.append(")").append(nl);

        // ANSI（GBK）写盘：编码不出来的字符必须报错，不能静默替换成 '?'
        CharsetEncoder encoder = Charset.forName("GBK").newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            ByteBuffer encoded = encoder.encode(CharBuffer.wrap(sb.toString()));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            Files.write(scriptPath, bytes);
        } catch (CharacterCodingException e) {
            throw new IllegalStateException(
                    "启动脚本包含 GBK 无法表示的字符（实例名或路径）: " + scriptPath, e);
        }

        logger.info(LogModule.Launcher, "启动脚本已生成: " + scriptPath.getFileName());
        return scriptPath;
    }

    /**
     * 实例名白名单清洗（M04-007）
     *
     * 只保留字母、数字、下划线与连字符，其余字符（Windows 文件名非法符
     * \ / : * ? " < > |、bat 元字符 & ^、空格、控制字符）替换为下划线。
     * 清洗只影响脚本文件名与命令行展示值，不影响由参数独立传入的路径。
     *
     * @param instanceName 原始实例名
     * @param logger       日志，清洗发生时 WARN
     * @return 安全实例名
     */
    private static String sanitizeInstanceName(String instanceName, NewFogLogger logger) {
        if (instanceName == null || instanceName.isEmpty()) {
            return instanceName;
        }
        StringBuilder cleaned = new StringBuilder(instanceName.length());
        boolean changed = false;
        for (int i = 0; i < instanceName.length(); i++) {
            char c = instanceName.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                cleaned.append(c);
            } else {
                cleaned.append('_');
                changed = true;
            }
        }
        if (changed) {
            logger.warn(LogModule.Launcher,
                    "实例名含文件名/命令行不安全字符，脚本内已清洗: "
                            + instanceName + " -> " + cleaned);
        }
        return cleaned.toString();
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