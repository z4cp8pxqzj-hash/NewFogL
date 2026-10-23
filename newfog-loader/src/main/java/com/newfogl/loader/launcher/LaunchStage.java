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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * LaunchStage - 阶段 9-10：启动计划、脚本与拉起游戏
 *
 * 文档依据：03 号文档 12.0 ~ 12.3 节、02 号接口文档 5.x
 *
 * 职责：
 *   · 读取 instance.json 里的内存与 Java 路径
 *   · 生成 JVM 参数、启动脚本与 newfog-rules.json
 *   · 输出 [STATE] PLAN_READY
 *   · 把部署区模组、正版身份与游戏参数交给 GameProcessLauncher
 *   · 拉起游戏并等待退出
 *
 * 不负责：
 *   · 部署（阶段 8）
 *   · 退出码映射（由管线负责）
 */
public final class LaunchStage {

    private static final String GAME_VERSION = "1.20.1";
    private static final int JAVA_VERSION = 17;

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
                    GAME_VERSION,
                    JAVA_VERSION,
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

        // 计划已就绪：必须在拉起游戏之前发出
        StateReporter.state("PLAN_READY", scriptPath.toString());

        List<Path> modJars = listDeployedJars(context.paths.deployedModsDir, context);
        boolean fullscreen = context.arguments.gameArgs.contains("--fullscreen");
        String playerName = context.arguments.playerName;

        try {
            int exitCode = GameProcessLauncher.launch(
                    javaPath,
                    context.paths.mcDir,
                    context.paths.gameDir,
                    context.paths.assetsDir,
                    GAME_VERSION,
                    jvmArgs,
                    playerName,
                    context.arguments.playerUuid,
                    context.arguments.gameArgs,
                    context.arguments.disableMultiplayer,
                    fullscreen,
                    null,
                    modJars,
                    context.logger);
            return new Result(scriptPath.toString(), exitCode);
        } catch (RuntimeException e) {
            throw new LaunchException("游戏进程启动失败: " + e.getMessage());
        }
    }

    /** 列出部署区里的 jar，作为额外 classpath */
    private static List<Path> listDeployedJars(Path deployedDir, LoaderContext context) {
        if (deployedDir == null || !Files.isDirectory(deployedDir)) {
            context.logger.warn(LogModule.Game, "部署区不存在，本次无模组进入 classpath");
            return new ArrayList<>();
        }
        try (Stream<Path> stream = Files.list(deployedDir)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .collect(Collectors.toList());
        } catch (IOException e) {
            context.logger.warn(LogModule.Game, "读取部署区失败: " + e.getMessage());
            return new ArrayList<>();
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