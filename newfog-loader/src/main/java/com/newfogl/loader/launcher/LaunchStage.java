package com.newfogl.loader.launcher;

import com.newfogl.loader.installer.LoaderKind;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.sandbox.SandboxPlanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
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
 *   · 按安装结果分流：三大加载器走合并后的命令行，否则走 NewFog 沙盒
 *   · 拉起游戏并等待退出
 *
 * 不负责：
 *   · 部署（阶段 8）
 *   · 三大加载器安装（阶段 8.5）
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
     *
     * @param context 加载器上下文
     * @param mods    已扫描的模组
     * @param sandbox 沙盒规划结果
     * @param resolved 依赖解析结果
     * @param deployed 部署结果
     * @param install  安装阶段结果
     * @return 启动结果
     * @throws LaunchException 拉起失败
     */
    public static Result launch(LoaderContext context,
                                List<ModDescriptor> mods,
                                DeployStage.Sandbox sandbox,
                                ResolveStage.Result resolved,
                                DeployStage.Deployed deployed,
                                InstallStage.Result install) throws LaunchException {
        Path javaPath = resolveJavaPath(context);
        if (!Files.exists(javaPath)) {
            throw new LaunchException("游戏 Java 不存在: " + javaPath);
        }

        List<String> memoryArgs = JvmArgsBuilder.build(
                readConfig(context, "maxMemory", "4G"),
                readConfig(context, "minMemory", "2G"),
                context.paths.configDir,
                null);

        Path scriptPath = generateScript(context);

        // 启动计划里的 Java 版本跟随实例设置，不再固定写 17
        final int gameJavaVersion = readIntConfig(context, "javaVersion", JAVA_VERSION);

        try {
            LaunchPlanWriter.write(
                    context.paths.cacheDir,
                    context.arguments.instance,
                    GAME_VERSION,
                    gameJavaVersion,
                    javaPath.toString(),
                    scriptPath.toString(),
                    sandbox.plans,
                    resolved.loadOrder,
                    resolved.cycleGroups,
                    mods,
                    context.logger);
        } catch (RuntimeException e) {
            throw new LaunchException("生成启动计划失败: " + e.getMessage());
        }

        StateReporter.state("PLAN_READY", scriptPath.toString());

        // 共存模式下实例没有加载器，三家 mod 同住一个实例：
        // 无论装好了几家，一律走沙盒路径，三家房间由计划文件决定。
        // 装了哪几家只影响房间的私有库，不影响走哪条启动路径
        return launchWithSandbox(context, javaPath, memoryArgs, scriptPath, install, sandbox);
    }

    /**
     * 组装三个房间（加 newfog 兜底房间）的类路径
     *
     * @param context 上下文
     * @param install 安装结果，可为空
     * @param sandbox 沙盒规划结果，可为空
     * @return 房间列表，空房间由写入器过滤
     */
    private static List<SandboxPlanWriter.Room> buildRooms(LoaderContext context,
                                                           InstallStage.Result install,
                                                           DeployStage.Sandbox sandbox) {
        // 类加载器名沿用沙盒规划的结果，保证日志和规则文件里能对上
        Map<String, String> names = new HashMap<>();
        if (sandbox != null) {
            for (SandboxPlanner.SandboxPlan plan : sandbox.plans) {
                names.put(plan.getLoader().name(), plan.getClassLoaderName());
            }
        }

        List<SandboxPlanWriter.Room> rooms = new ArrayList<>();
        for (LoaderKind kind : LoaderKind.values()) {
            InstallStage.Installed installed =
                    install == null ? null : install.rooms.get(kind);
            List<Path> libs = installed == null ? List.of() : installed.libraries;
            List<Path> mods = listJars(context.paths.deployedModsDir.resolve(kind.getKey()));

            String name = names.get(kind.name());
            if (name == null) {
                name = defaultClassLoaderName(kind);
            }
            rooms.add(new SandboxPlanWriter.Room(kind.getKey(), name, libs, mods));
        }

        // 识别不出归属的模组住 newfog 房间，没有加载器私有库
        rooms.add(new SandboxPlanWriter.Room(
                "newfog",
                "NewFogSandboxClassLoader-NewFog-1",
                List.of(),
                listJars(context.paths.deployedModsDir.resolve("newfog"))));

        return rooms;
    }

    /**
     * 默认的类加载器名，与 SandboxPlanner 的命名保持一致
     *
     * @param kind 加载器类型
     * @return 形如 NewFogSandboxClassLoader-Forge-1
     */
    private static String defaultClassLoaderName(LoaderKind kind) {
        switch (kind) {
            case FORGE:
                return "NewFogSandboxClassLoader-Forge-1";
            case NEOFORGE:
                return "NewFogSandboxClassLoader-NeoForge-1";
            case FABRIC:
                return "NewFogSandboxClassLoader-Fabric-1";
            default:
                return "NewFogSandboxClassLoader-NewFog-1";
        }
    }

    /**
     * 列出目录里的模组 jar
     *
     * @param dir 目录
     * @return jar 路径列表；目录不存在返回空列表
     */
    private static List<Path> listJars(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .map(p -> p.toAbsolutePath().normalize())
                    .collect(Collectors.toList());
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * 三大加载器启动路径
     *
     * 【休眠】共存模式下不再有调用入口：官方主类（modlauncher / Knot）与
     * NewFog 的"共享父 + 三兄弟房间"结构互相冲突，启动一律走沙盒路径。
     * 保留本方法只作为版本 json 合并与依赖检查的参考实现，
     * 等第二阶段的 Mixin 转换管线确定后再决定删除或改造。
     *
     * @param context     上下文
     * @param javaPath    游戏 Java
     * @param memoryArgs  内存参数
     * @param install     安装结果
     * @param scriptPath  启动脚本路径
     * @return 启动结果
     * @throws LaunchException 拉起失败
     */
    private static Result launchWithExternalLoader(LoaderContext context,
                                                   Path javaPath,
                                                   List<String> memoryArgs,
                                                   InstallStage.Result install,
                                                   Path scriptPath) throws LaunchException {
        Path vanillaJson = findVanillaJson(context);
        if (vanillaJson == null) {
            throw new LaunchException("找不到原版 " + GAME_VERSION + " 版本 json");
        }

        Path clientJar = findClientJar(context);
        if (clientJar == null) {
            throw new LaunchException("找不到原版 " + GAME_VERSION + " 客户端 jar");
        }

        VersionJsonMerger.Result merged;
        try {
            // 休眠代码：共存模式下没有调用入口，这里取任意一家的产物即可
            Path loaderJson = null;
            for (InstallStage.Installed installed : install.rooms.values()) {
                loaderJson = installed.versionJson;
                break;
            }
            if (loaderJson == null) {
                throw new LaunchException("没有可用的加载器安装产物");
            }
            merged = VersionJsonMerger.merge(vanillaJson, loaderJson);
        } catch (IOException e) {
            throw new LaunchException("合并版本 json 失败: " + e.getMessage());
        }

        LibraryChecker.Result libraryCheck = LibraryChecker.check(
                context.paths.librariesDir, merged.libraries);
        if (!libraryCheck.isComplete()) {
            String summary = libraryCheck.summary();
            context.logger.error(LogModule.Game, summary);
            throw new LaunchException("依赖库缺失，无法启动：\n" + summary);
        }
        context.logger.info(LogModule.Game, libraryCheck.summary());

        Path nativesDir = context.paths.gameDir.resolve("natives");
        try {
            Files.createDirectories(nativesDir);
            if (NativeExtractor.isExtracted(nativesDir)) {
                context.logger.info(LogModule.Game, "natives 已存在，跳过解压");
            } else {
                int extracted = NativeExtractor.extract(
                        context.paths.librariesDir, merged.libraries, nativesDir);
                context.logger.info(LogModule.Game,
                        "natives 解压完成: " + extracted + " 个 dll");
            }
        } catch (IOException e) {
            throw new LaunchException("解压 natives 失败: " + e.getMessage());
        }

        String username = context.arguments.playerName.isEmpty()
                ? "Player" : context.arguments.playerName;
        String uuid = buildUuid(context.arguments.playerUuid, username);

        LaunchCommandBuilder.Environment env = new LaunchCommandBuilder.Environment(
                context.paths.mcDir,
                context.paths.gameDir,
                context.paths.assetsDir,
                nativesDir,
                username,
                uuid,
                "0",
                "legacy");

        LaunchCommandBuilder.Command command = LaunchCommandBuilder.build(
                merged, env, clientJar);
        command.jvmArgs.addAll(0, memoryArgs);

        // Fabric 只扫 gameDir\mods。正常情况下启动器已把这个目录链接到部署区，
        // 但直接双击 scripts 下的 bat、或 Junction 创建失败时链接会缺失，
        // 那样部署出来的 jar 一个都加载不到 —— 这里补一次显式声明
        if ("fabric".equalsIgnoreCase(readConfig(context, "loader", ""))) {
            Path deployedDir = context.paths.deployedModsDir.resolve("fabric");
            Path modsDir = context.paths.gameDir.resolve("mods");
            boolean linked;
            if (!Files.exists(modsDir)) {
                linked = false;
            } else {
                try {
                    linked = !Files.exists(deployedDir)
                            || Files.isSameFile(modsDir, deployedDir);
                } catch (IOException e) {
                    // 判断不了就当作已链接：宁可少加参数，
                    // 也不能让同一个目录被扫两遍，否则 Fabric 会报重复 mod
                    linked = true;
                }
            }
            if (!linked && Files.isDirectory(deployedDir)) {
                command.jvmArgs.add("-Dfabric.addMods="
                        + deployedDir.toAbsolutePath().toString());
                context.logger.info(LogModule.Game,
                        "mods 未链接到部署区，改用 -Dfabric.addMods: " + deployedDir);
            }
        }

        if (context.arguments.disableMultiplayer) {
            command.jvmArgs.add(0, "-Dnewfogl.disableMultiplayer=true");
        }

        int appended = GameProcessLauncher.appendExtraGameArgs(
                command.gameArgs, context.arguments.gameArgs, context.logger);
        if (appended > 0) {
            context.logger.info(LogModule.Game,
                    "外部游戏参数已附加: " + appended + " 个");
        }

        int exitCode = GameProcessLauncher.launchExternal(
                javaPath, context.paths.gameDir, command, context.logger);

        return new Result(scriptPath.toString(), exitCode);
    }

    /**
     * NewFog 沙盒启动路径
     *
     * @param context    上下文
     * @param javaPath   游戏 Java
     * @param memoryArgs 内存参数
     * @param scriptPath 启动脚本路径
     * @param install    安装结果，可为空
     * @param sandbox    沙盒规划结果，可为空
     * @return 启动结果
     * @throws LaunchException 拉起失败
     */
    private static Result launchWithSandbox(LoaderContext context,
                                            Path javaPath,
                                            List<String> memoryArgs,
                                            Path scriptPath,
                                            InstallStage.Result install,
                                            DeployStage.Sandbox sandbox) throws LaunchException {
        boolean fullscreen = context.arguments.gameArgs.contains("--fullscreen");
        String playerName = context.arguments.playerName;

        // 传部署区根目录：GameBootstrap 读计划文件后按房间装类路径，
        // 计划文件缺失时才退回按 forge/neoforge/fabric/newfog 子目录自己扫
        Path sandboxDir = context.paths.deployedModsDir;

        List<SandboxPlanWriter.Room> rooms = buildRooms(context, install, sandbox);
        Path planFile = SandboxPlanWriter.write(
                context.paths.cacheDir,
                GAME_VERSION,
                List.of(),          // 第一阶段共享层类路径为空，原版走系统类路径
                rooms,
                context.logger);

        try {
            int exitCode = GameProcessLauncher.launch(
                    javaPath,
                    context.paths.mcDir,
                    context.paths.gameDir,
                    context.paths.assetsDir,
                    GAME_VERSION,
                    memoryArgs,
                    playerName,
                    context.arguments.playerUuid,
                    context.arguments.gameArgs,
                    context.arguments.disableMultiplayer,
                    fullscreen,
                    null,
                    sandboxDir,
                    planFile,
                    context.logger);
            return new Result(scriptPath.toString(), exitCode);
        } catch (RuntimeException e) {
            throw new LaunchException("游戏进程启动失败: " + e.getMessage());
        }
    }

    /**
     * 生成启动脚本
     *
     * @param context 上下文
     * @return 脚本路径
     * @throws LaunchException 生成失败
     */
    private static Path generateScript(LoaderContext context) throws LaunchException {
        try {
            return ScriptGenerator.generate(
                    context.paths.scriptsDir,
                    context.arguments.instance,
                    context.paths.modsDir,
                    context.paths.cacheDir,
                    context.paths.versionsDir,
                    context.paths.configPath,
                    context.paths.logFile,
                    currentJavaPath(),
                    loaderClasspath(),
                    context.logger);
        } catch (IOException | RuntimeException e) {
            throw new LaunchException("生成启动脚本失败: " + e.getMessage());
        }
    }

    /**
     * 定位原版版本 json
     *
     * @param context 上下文
     * @return 路径；找不到返回 null
     */
    private static Path findVanillaJson(LoaderContext context) {
        Path inInstance = context.paths.gameDir.resolve(GAME_VERSION + ".json");
        if (Files.exists(inInstance)) {
            return inInstance;
        }
        Path inVersions = context.paths.mcDir.resolve("versions")
                .resolve(GAME_VERSION).resolve(GAME_VERSION + ".json");
        return Files.exists(inVersions) ? inVersions : null;
    }

    /**
     * 定位原版客户端 jar
     *
     * @param context 上下文
     * @return 路径；找不到返回 null
     */
    private static Path findClientJar(LoaderContext context) {
        Path inInstance = context.paths.gameDir.resolve(GAME_VERSION + ".jar");
        if (Files.exists(inInstance)) {
            return inInstance;
        }
        Path inVersions = context.paths.mcDir.resolve("versions")
                .resolve(GAME_VERSION).resolve(GAME_VERSION + ".jar");
        return Files.exists(inVersions) ? inVersions : null;
    }

    /**
     * 生成玩家 UUID
     *
     * @param playerUuid 启动器传入的 UUID，可空
     * @param username   玩家名
     * @return 32 位无横线 UUID
     */
    private static String buildUuid(String playerUuid, String username) {
        if (playerUuid != null && !playerUuid.isEmpty()) {
            return playerUuid.replace("-", "");
        }
        return UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
    }

    /** 当前加载器自身的 java.exe */
    private static String currentJavaPath() {
        return Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
    }

    private static String loaderClasspath() {
        return System.getProperty("java.class.path", "");
    }

    /**
     * 取 game Java
     *
     * 顺序：--game-java → instance.json 的 javaPath →
     * instance.json 的 javaVersion（21 时用加载器自身 JRE）→ 默认 jre-17
     */
    private static Path resolveJavaPath(LoaderContext context) {
        String fromLauncher = context.arguments.gameJava;
        if (fromLauncher != null && !fromLauncher.isEmpty()) {
            return Path.of(fromLauncher);
        }
        String custom = readConfig(context, "javaPath", "");
        if (!custom.isEmpty()) {
            return Path.of(custom);
        }
        if (readIntConfig(context, "javaVersion", 17) == 21) {
            Path loaderJava = Path.of(
                    System.getProperty("java.home"), "bin", "java.exe");
            if (Files.exists(loaderJava)) {
                return loaderJava;
            }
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

    /**
     * 从 instance.json 读取整数字段
     *
     * @param key      字段名
     * @param fallback 缺省值
     * @return 字段值
     */
    private static int readIntConfig(LoaderContext context, String key, int fallback) {
        Path file = context.paths.configPath;
        if (file == null || !Files.exists(file)) {
            return fallback;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Matcher matcher = Pattern.compile(
                    "\"" + Pattern.quote(key) + "\"\\s*:\\s*(\\d+)").matcher(text);
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            }
        } catch (IOException | NumberFormatException ignored) {
            // 读取失败按缺省值处理
        }
        return fallback;
    }
}