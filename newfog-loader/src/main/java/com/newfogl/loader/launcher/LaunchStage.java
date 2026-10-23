package com.newfogl.loader.launcher;

import com.newfogl.loader.launcher.GameProcessLauncher;
import com.newfogl.loader.launcher.JvmArgsBuilder;
import com.newfogl.loader.launcher.LaunchPlanWriter;
import com.newfogl.loader.launcher.ScriptGenerator;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LaunchStage - 阶段 9-10：启动计划、脚本与拉起游戏
 *
 * 文档依据：03 号文档 12.0 ~ 12.3 节、02 号接口文档 5.x
 *
 * 职责：
 *   · 读取 instance.json 里的内存、Java 路径
 *   · 生成 JVM 参数、启动脚本与 newfog-rules.json
 *   · 输出 [STATE] PLAN_READY
 *   · 拉起游戏并等待退出
 *
 * 不负责：
 *   · 部署（阶段 8）
 *   · 退出码映射（由管线负责）
 *
 * 说明：
 *   · 当前 GameProcessLauncher 还不接收 UUID、游戏参数与禁用多人游戏，
 *     这里先记录警告，待其签名扩展后接上
 */
public final class LaunchStage {

    private LaunchStage() {
    }

    /** 启动结果 */
    public static final class Result {
        public final String scriptPath;
        public final int gameExitCode;

        public Result(String scriptPath, int gameExitCode) {
            this.scriptPath = scriptPath;
            this.gameExitCode = gameExitCode;
        }
    }

    /** 拉起失败 */
    public static final class LaunchException extends Exception {
        public LaunchException(String message) {
            super(message);
        }
    }

    /**
     * 生成计划并拉起游戏
     */
    public static Result launch(LoaderContext context,
                                List<ModDescriptor> mods,
                                DeployStage.Sandbox sandbox,
                                ResolveStage.Result resolved,
                                DeployStage.Deployed deployed) throws LaunchException {
        Path javaPath = resolveJavaPath(context);
        if (!Files.exists(javaPath)) {
            throw new LaunchException("游戏 Java 不存在: " + javaPath);
        }

        List<String> jvmArgs = JvmArgsBuilder.build(
                readConfig(context, "maxMemory", "4G"),
                readConfig(context, "minMemory", "2G"),
                context.paths.configDir,
                null);

        Path scriptPath;
        try {
            scriptPath = ScriptGenerator.generate(
                    context.paths.scriptsDir,
                    context.arguments.instance,
                    context.paths.gameDir,
                    context.paths.deployedModsDir,
                    context.paths.configDir,
                    context.paths.assetsDir,
                    javaPath.toString(),
                    jvmArgs,
                    context.logger);

            LaunchPlanWriter.write(
                    context.paths.cacheDir,
                    context.arguments.instance,
                    "1.20.1",
                    17,
                    javaPath.toString(),
                    scriptPath.toString(),
                    sandbox.plans,
                    resolved.loadOrder,
                    resolved.cycleGroups,
                    mods,
                    context.logger);
        } catch (IOException | RuntimeException e) {
            throw new LaunchException("生成启动计划失败: " + e.getMessage());
        }

        // 计划已就绪：必须在这里报，不能等游戏退出后由管线补报
        StateReporter.state("PLAN_READY", scriptPath.toString());

        if (!context.arguments.playerUuid.isEmpty()) {
            context.logger.warn(LogModule.Game,
                    "当前 GameProcessLauncher 尚未接收 UUID，正版身份暂按离线处理");
        }
        if (context.arguments.disableMultiplayer) {
            context.logger.warn(LogModule.Game,
                    "--disable-multiplayer 已接收，但尚未在游戏侧生效");
        }
        if (!context.arguments.gameArgs.isEmpty()) {
            context.logger.warn(LogModule.Game,
                    "游戏参数暂未透传: " + context.arguments.gameArgs);
        }

        boolean fullscreen = context.arguments.gameArgs.contains("--fullscreen");
        String playerName = context.arguments.playerName.isEmpty()
                ? "Player" : context.arguments.playerName;

        try {
            int exitCode = GameProcessLauncher.launch(
                    javaPath,
                    context.paths.mcDir,
                    context.paths.gameDir,
                    context.paths.assetsDir,
                    jvmArgs,
                    playerName,
                    fullscreen,
                    null,
                    context.logger);
            return new Result(scriptPath.toString(), exitCode);
        } catch (RuntimeException e) {
            throw new LaunchException("游戏进程启动失败: " + e.getMessage());
        }
    }

    /** 取 game Java：优先 instance.json 的 javaPath，否则用路径规则里的默认值 */
    private static Path resolveJavaPath(LoaderContext context) {
        String custom = readConfig(context, "javaPath", "");
        if (!custom.isEmpty()) {
            return Path.of(custom);
        }
        return context.paths.javaPath;
    }

    /**
     * 从 instance.json 读取字符串字段
     *
     * @param key     字段名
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
                    "\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
            if (matcher.find()) {
                return matcher.group(1);
            }
        } catch (IOException ignored) {
            // 读取失败按缺省值处理
        }
        return fallback;
    }
}