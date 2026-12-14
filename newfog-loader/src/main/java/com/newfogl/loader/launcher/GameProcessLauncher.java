package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.util.Json;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GameProcessLauncher - 游戏进程拉起
 *
 * 文档依据：03 号文档 12.3 节、02 号接口文档 2.2 节
 *
 * 职责：
 *   · 用 ProcessBuilder 拉起游戏进程并转发输出
 *   · 沙盒路径：主类 GameBootstrap，先建立模组沙盒再进入原版主类
 *   · 三大加载器路径：使用合并后的 mainClass 与 classpath
 *   · 解压 natives、等待退出
 *
 * 不负责：
 *   · 模组扫描与部署（由前置阶段负责）
 *   · 启动命令构建（由 LaunchCommandBuilder 负责）
 *   · 模组类加载细节（由 bootstrap\GameBootstrap 负责）
 *
 * 安全约束：
 *   · 游戏参数做白名单过滤，禁止覆盖用户名、UUID、令牌、目录等关键参数
 *   · 参数数量与长度设上限
 */
public class GameProcessLauncher {

    private static final Pattern ASSET_INDEX_PATTERN =
            Pattern.compile("\"assetIndex\"\\s*:\\s*\\{[^}]*\"id\"\\s*:\\s*\"([^\"]+)\"");

    /** 不允许由外部游戏参数覆盖的关键参数 */
    private static final Set<String> RESERVED_GAME_ARGS = Set.of(
            "--username", "--version", "--gameDir", "--assetsDir",
            "--assetIndex", "--uuid", "--accessToken", "--userType", "--versionType");

    private static final int MAX_EXTRA_ARGS = 256;
    private static final int MAX_ARG_LENGTH = 4096;

    private static final String BOOTSTRAP_CLASS = "com.newfogl.loader.bootstrap.GameBootstrap";
    private static final String MODS_ARG = "--newfogl-mods=";
    private static final String PLAN_ARG = "--newfogl-plan=";

    /**
     * 官方 Forge 启动链的核心 artifact 名前缀
     *
     * 只有这些 jar 进 module path 建 BOOT 层（11 号文档 5.1.1 节）。
     * 共享层里的原版补丁基座（client-srg-forge*.jar）和房间里的业务模组
     * 都不属于模块。
     */
    private static final List<String> FORGE_MODULE_ARTIFACTS = List.of(
            "modlauncher-", "securejarhandler-", "bootstraplauncher-",
            "fmlloader-", "fmlcore-", "javafmllanguage-", "lowcodelanguage-",
            "mclanguage-", "forge-", "neoforge-", "fml_", "fml-",
            "jarjarselector-", "jarjarmetadata-", "jarjarfilessystems-",
            "accesstransformers-", "coremods-", "eventbus-", "forgespi-",
            "mergetool-", "unsafe-", "nightconfig-", "toml-", "typetools-",
            "antlr4-runtime-", "maven-artifact-", "nashorn-core-",
            "terminalconsoleappender-", "jline-reader-", "jline-terminal-",
            "core-", "javafmllanguage", "lowcodelanguage", "mclanguage",
            "asm-", "asm-tree-", "asm-commons-", "asm-util-", "asm-analysis-",
            "jopt-simple-", "log4j-api-", "log4j-core-", "gson-", "guava-",
            "failureaccess-", "commons-lang3-", "slf4j-api-", "mixin-",
            "mixinextras-");

    /**
     * 运行环境缺失标记的前缀
     *
     * 协议与 GameBootstrap 一致：子进程打出 "[NEWFOG_ENV] <类别> <详情>"，
     * 这里必须原样重发到自己的 stdout，外层启动器才能按行首识别
     */
    private static final String ENV_PREFIX = "[NEWFOG_ENV]";

    /**
     * 元空间采样标记
     *
     * 与 ENV 标记一样，必须原样重发到加载器 stdout，
     * 外层启动器才能读到实时用量
     */
    private static final String METASPACE_PREFIX = "[NEWFOG_METASPACE]";

    /**
     * 沙盒模式：拉起 GameBootstrap 并等待退出
     *
     * @param javaPath            游戏 Java
     * @param mcDir               .minecraft 根
     * @param gameDir             游戏工作目录
     * @param assetsDir           assets 目录
     * @param gameVersion         游戏版本
     * @param jvmArgs             JVM 参数
     * @param username            玩家名
     * @param userUuid            玩家 UUID，空则按离线规则推导
     * @param accessToken         Minecraft 访问令牌；空则按离线占位值 0
     * @param userType            用户类型 msa / legacy；空则按令牌推断
     * @param extraGameArgs       外部游戏参数
     * @param disableMultiplayer  是否标记关闭多人游戏
     * @param fullscreen          是否全屏
     * @param language            语言，null 表示不修改
     * @param deployedModsDir     沙盒模组目录，由引导类装载
     * @param sandboxPlanFile     沙盒计划文件（newfog-sandbox.json），可为空
     * @param logger              日志器
     * @return 游戏退出码；启动失败返回 -1
     */
    public static int launch(Path javaPath,
                             Path mcDir,
                             Path gameDir,
                             Path assetsDir,
                             String gameVersion,
                             List<String> jvmArgs,
                             String username,
                             String userUuid,
                             String accessToken,
                             String userType,
                             List<String> extraGameArgs,
                             boolean disableMultiplayer,
                             boolean fullscreen,
                             String language,
                             Path deployedModsDir,
                             Path sandboxPlanFile,
                             NewFogLogger logger) {
        return launch(javaPath, mcDir, gameDir, assetsDir, gameVersion, jvmArgs,
                username, userUuid, accessToken, userType,
                extraGameArgs, disableMultiplayer, fullscreen,
                language, deployedModsDir, sandboxPlanFile, null, logger);
    }

    /**
     * 沙盒模式：用指定 jar 替换原版 client jar 上类路径
     *
     * 文档依据：11 号文档 2.2 节（原版类唯一）、3.5 节（可选预转换）
     *
     * 说明：原版类的定义权在共享父（由计划里的 sharedLibs 指定），
     * 这里的 jar 只承担系统类路径上的资源，通常是 extra jar。
     *
     * @param accessToken Minecraft 访问令牌；空则按离线占位值 0
     * @param userType    用户类型 msa / legacy；空则按令牌推断
     * @param cpBaseJars 替代原版 client jar 的类路径条目；为空表示沿用原版
     */
    public static int launch(Path javaPath,
                             Path mcDir,
                             Path gameDir,
                             Path assetsDir,
                             String gameVersion,
                             List<String> jvmArgs,
                             String username,
                             String userUuid,
                             String accessToken,
                             String userType,
                             List<String> extraGameArgs,
                             boolean disableMultiplayer,
                             boolean fullscreen,
                             String language,
                             Path deployedModsDir,
                             Path sandboxPlanFile,
                             List<Path> cpBaseJars,
                             NewFogLogger logger) {

        if (javaPath == null || !Files.exists(javaPath)) {
            logger.error(LogModule.Game, "Java 可执行文件不存在: " + javaPath);
            return -1;
        }

        Path clientJar = gameDir.resolve(gameVersion + ".jar");
        Path versionJson = gameDir.resolve(gameVersion + ".json");

        // 指定替代条目时不再要求原版 client jar 存在，但每个条目必须真实存在
        boolean useCpBase = cpBaseJars != null && !cpBaseJars.isEmpty();
        if (useCpBase) {
            for (Path jar : cpBaseJars) {
                if (jar == null || !Files.isRegularFile(jar)) {
                    logger.error(LogModule.Game, "类路径基座条目缺失: " + jar);
                    return -1;
                }
            }
            logger.info(LogModule.Game,
                    "类路径基座: " + cpBaseJars.size() + " 个条目（原版类由共享父定义）");
        } else if (!Files.exists(clientJar) || !Files.exists(versionJson)) {
            Path legacyDir = mcDir.resolve("versions/" + gameVersion);
            Path legacyJar = legacyDir.resolve(gameVersion + ".jar");
            Path legacyJson = legacyDir.resolve(gameVersion + ".json");
            if (Files.exists(legacyJar) && Files.exists(legacyJson)) {
                clientJar = legacyJar;
                versionJson = legacyJson;
            }
        }

        Path librariesDir = mcDir.resolve("libraries");

        if (!useCpBase && (!Files.exists(clientJar) || !Files.exists(versionJson))) {
            logger.error(LogModule.Game, "MC 核心缺失: " + clientJar);
            return -1;
        }
        if (!Files.exists(versionJson)) {
            logger.error(LogModule.Game, "版本 json 缺失: " + versionJson);
            return -1;
        }
        if (!Files.exists(librariesDir)) {
            logger.error(LogModule.Game, "libraries 目录缺失: " + librariesDir);
            return -1;
        }

        try {
            String versionJsonText = Files.readString(versionJson, StandardCharsets.UTF_8);
            String assetIndex = readAssetIndex(versionJsonText);
            logger.info(LogModule.Game, "assetIndex: " + assetIndex);

            Files.createDirectories(gameDir);
            Path nativesDir = gameDir.resolve("natives");

            GameOptionsInitializer.apply(gameDir, fullscreen, language, logger);

            if (NativeExtractor.isExtracted(nativesDir)) {
                logger.info(LogModule.Game, "natives 已存在，跳过解压");
            } else {
                int extracted = NativeExtractor.extractFromVersionJson(
                        librariesDir, versionJsonText, nativesDir);
                logger.info(LogModule.Game, "natives 解压完成: " + extracted + " 个 dll");
            }

            List<Path> libJars = findJarsDeclaredInManifest(librariesDir, versionJsonText);
            logger.info(LogModule.Game, "classpath jar 数量: " + libJars.size()
                    + "（已从 libraries 全集中过滤）");

            StringBuilder cp = new StringBuilder();
            if (useCpBase) {
                // 原版 client jar 不上类路径；测试基座条目只带资源，
                // 原版类由共享父从 sharedLibs 定义
                for (int i = 0; i < cpBaseJars.size(); i++) {
                    if (i > 0) {
                        cp.append(";");
                    }
                    cp.append(toSlash(cpBaseJars.get(i)));
                    logger.info(LogModule.Game,
                            "类路径基座[" + i + "]: " + cpBaseJars.get(i).getFileName());
                }
            } else {
                cp.append(toSlash(clientJar));
            }
            for (Path jar : libJars) {
                cp.append(";").append(toSlash(jar));
            }

            String loaderClasspath = System.getProperty("java.class.path", "");
            if (loaderClasspath.isEmpty()) {
                logger.warn(LogModule.Game, "加载器自身 classpath 为空，沙盒引导可能不可用");
            } else {
                // 游戏进程的工作目录是 gameDir，classpath 里的相对路径必须
                // 先按加载器进程的工作目录转成绝对路径，否则找不到 GameBootstrap
                cp.append(";").append(toAbsoluteClasspath(loaderClasspath));
            }

            String actualUsername = (username == null || username.isEmpty())
                    ? "Player" : username;

            String uuid = (userUuid == null || userUuid.isEmpty())
                    ? UUID.nameUUIDFromBytes(("OfflinePlayer:" + actualUsername)
                        .getBytes(StandardCharsets.UTF_8)).toString().replace("-", "")
                    : userUuid.replace("-", "");

            List<String> argLines = new ArrayList<>();
            if (jvmArgs != null) argLines.addAll(jvmArgs);
            if (disableMultiplayer) {
                argLines.add("-Dnewfogl.disableMultiplayer=true");
                logger.warn(LogModule.Game,
                        "已设置 -Dnewfogl.disableMultiplayer=true，游戏侧拦截待接入");
            }

            argLines.add("-Djava.library.path=" + toSlash(nativesDir));
            // 安全停机哨兵：启动器写这个文件表示要求游戏优雅退出；
            // GameBootstrap 的守护线程轮询它，宽限期后才允许强杀
            argLines.add("-Dnewfogl.stopFile="
                    + toSlash(gameDir.resolve(".newfogl-stop")));
            argLines.add("-cp");
            argLines.add(cp.toString());
            // Forge 房间化：官方 ModLauncher 核心 jar 只作 module path 建 BOOT 层，
            // 绝不能同时出现在应用 -cp 上，否则同一模块会有两份类（类型身份冲突）。
            // 这里只声明路径，由 GameBootstrap 用 ModuleLayer.boot()
            // .defineModulesWithOneLoader 定义，不挂到系统类加载器。
            String forgeModulePath = forgeModulePathOf(sandboxPlanFile);
            if (!forgeModulePath.isEmpty()) {
                argLines.add("-Dnewfogl.forgeModulePath=" + forgeModulePath);
            }
            argLines.add(BOOTSTRAP_CLASS);

            argLines.add(MODS_ARG + (deployedModsDir == null ? "" : toSlash(deployedModsDir)));
            if (sandboxPlanFile != null) {
                // 计划文件写明"哪个房间放哪些 jar"，缺失时引导类会退回按目录扫描
                argLines.add(PLAN_ARG + toSlash(sandboxPlanFile));
            }

            // 正版会话必须原样交给游戏：令牌、UUID 与 userType 缺一不可，
            // 任何一项退化成离线值，客户端都不会去拉取账号皮肤
            String sessionToken = (accessToken == null || accessToken.isEmpty())
                    ? "0" : accessToken;
            String sessionType = (userType == null || userType.isEmpty())
                    ? ("0".equals(sessionToken) ? "legacy" : "msa") : userType;

            argLines.add("--username");    argLines.add(actualUsername);
            argLines.add("--version");     argLines.add(gameVersion);
            argLines.add("--gameDir");     argLines.add(toSlash(gameDir));
            argLines.add("--assetsDir");   argLines.add(toSlash(assetsDir));
            argLines.add("--assetIndex");  argLines.add(assetIndex);
            argLines.add("--uuid");        argLines.add(uuid);
            argLines.add("--accessToken"); argLines.add(sessionToken);
            argLines.add("--userType");    argLines.add(sessionType);
            argLines.add("--versionType"); argLines.add("NewFogL");

            int appended = appendExtraGameArgs(argLines, extraGameArgs, logger);
            logger.info(LogModule.Game, "外部游戏参数已附加: " + appended + " 个");

            List<String> command = new ArrayList<>();
            command.add(javaPath.toAbsolutePath().toString());
            command.addAll(argLines);

            logger.info(LogModule.Game,
                    "主类: " + BOOTSTRAP_CLASS + "，沙盒目录: " + deployedModsDir
                            + "，计划: " + (sandboxPlanFile == null ? "无" : sandboxPlanFile));
            return startAndWait(command, gameDir, "GameBootstrap", logger);

        } catch (IOException e) {
            logger.error(LogModule.Game, "拉起游戏失败: " + e.getMessage());
            return -1;
        }
    }

    /**
     * 三大加载器模式：使用合并后的命令行拉起游戏
     *
     * @param javaPath 游戏 Java
     * @param gameDir  游戏工作目录
     * @param command  构建好的命令
     * @param logger   日志器
     * @return 游戏退出码；启动失败返回 -1
     */
    public static int launchExternal(Path javaPath,
                                     Path gameDir,
                                     LaunchCommandBuilder.Command command,
                                     NewFogLogger logger) {
        if (javaPath == null || !Files.exists(javaPath)) {
            logger.error(LogModule.Game, "Java 可执行文件不存在: " + javaPath);
            return -1;
        }
        if (command == null) {
            logger.error(LogModule.Game, "启动命令为空，无法拉起游戏");
            return -1;
        }

        logger.info(LogModule.Game, "主类: " + command.mainClass);
        logger.info(LogModule.Game, "classpath 条目基准目录: "
                + (command.classpath.isEmpty() ? "空" : command.classpath.split(";").length + " 项"));
        return startAndWait(command.toCommandLine(javaPath.toAbsolutePath()),
                gameDir, command.mainClass, logger);
    }

    /**
     * 启动进程并等待退出
     *
     * @param command 完整命令行
     * @param workDir 工作目录
     * @param label   日志标识
     * @param logger  日志器
     * @return 退出码；启动失败返回 -1
     */
    private static int startAndWait(List<String> command,
                                    Path workDir,
                                    String label,
                                    NewFogLogger logger) {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workDir.toFile());
        builder.redirectErrorStream(true);

        try {
            Process process = builder.start();
            logger.info(LogModule.Game, "游戏进程已启动, PID=" + process.pid()
                    + "，入口: " + label);

            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        // NewFogLogger 会给每行加时间和模块前缀，
                        // 环境标记必须额外原样重发一次，否则外层看到的
                        // 行首是 "[时间]"，按行首匹配会漏掉
                        if (line.startsWith(ENV_PREFIX)
                                || line.startsWith(METASPACE_PREFIX)) {
                            System.out.println(line);
                            System.out.flush();
                        }
                        logger.info(LogModule.Game, line);
                    }
                } catch (IOException e) {
                    // 进程退出时流会断开，属于正常情况
                }
            });
            reader.setDaemon(true);
            reader.start();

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

    /**
     * 追加外部游戏参数
     *
     * @param target  目标参数列表
     * @param extra   外部参数
     * @param logger  日志器
     * @return 实际追加数量
     */
    public static int appendExtraGameArgs(List<String> target,
                                          List<String> extra,
                                          NewFogLogger logger) {
        if (extra == null || extra.isEmpty()) {
            return 0;
        }

        int appended = 0;
        for (String arg : extra) {
            if (arg == null || arg.isEmpty()) continue;

            if (appended >= MAX_EXTRA_ARGS) {
                logger.warn(LogModule.Game, "外部游戏参数过多，已截断");
                break;
            }
            if (arg.length() > MAX_ARG_LENGTH) {
                logger.warn(LogModule.Game, "外部游戏参数过长，已跳过");
                continue;
            }

            String key = arg;
            int eq = key.indexOf('=');
            if (eq > 0) key = key.substring(0, eq);

            if (RESERVED_GAME_ARGS.contains(key)) {
                logger.warn(LogModule.Game, "拒绝覆盖关键游戏参数: " + arg);
                continue;
            }

            target.add(arg);
            ++appended;
        }
        return appended;
    }

    private static String toSlash(Path p) {
        return p.toAbsolutePath().toString().replace('\\', '/');
    }

    /**
     * 从沙盒计划提取官方 Forge 模块路径
     *
     * 文档依据：11 号文档 5.1.1 节（官方加载器只在房间内提供模组层）
     *
     * 只挑官方启动链核心 artifact（modlauncher / securejarhandler / fml* /
     * bootstraplauncher / JarJar / accesstransformers / coremods / eventbus /
     * forgespi / mergeTool / unsafe / nightconfig 等）。共享层里的原版补丁基座
     * 和房间里的业务模组都不算模块。
     *
     * @param planFile 沙盒计划文件，可为空
     * @return Windows 风格分隔的模块路径；无 Forge 房间或文件缺失时返回空串
     */
    private static String forgeModulePathOf(Path planFile) {
        if (planFile == null || !Files.isRegularFile(planFile)) {
            return "";
        }
        try {
            Map<String, Object> root = Json.parseObject(planFile);
            Path baseDir = planFile.toAbsolutePath().normalize().getParent();

            List<Path> modules = new ArrayList<>();
            boolean hasForgeRoom = false;
            for (Object item : Json.array(root, "rooms")) {
                Map<String, Object> node = Json.asObject(item);
                String loader = Json.string(node, "loader", "");
                if (!"forge".equalsIgnoreCase(loader)
                        && !"neoforge".equalsIgnoreCase(loader)) {
                    continue;
                }
                hasForgeRoom = true;
                for (Object lib : Json.array(node, "libs")) {
                    addIfOfficialModule(modules, lib, baseDir);
                }
            }
            if (!hasForgeRoom) {
                return "";
            }
            for (Object item : Json.array(root, "sharedLibs")) {
                addIfOfficialModule(modules, item, baseDir);
            }

            StringBuilder sb = new StringBuilder();
            for (Path p : modules) {
                if (sb.length() > 0) {
                    sb.append(File.pathSeparatorChar);
                }
                sb.append(p);
            }
            return sb.toString();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * 若该条目是官方启动链核心 jar，则加入模块列表（去重）
     */
    private static void addIfOfficialModule(List<Path> target, Object item, Path baseDir) {
        if (!(item instanceof String)) {
            return;
        }
        String text = ((String) item).trim();
        if (text.isEmpty()) {
            return;
        }
        Path path = Path.of(text);
        if (!path.isAbsolute() && baseDir != null) {
            path = baseDir.resolve(path);
        }
        Path abs = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(abs) || target.contains(abs)) {
            return;
        }
        String name = abs.getFileName().toString().toLowerCase(Locale.ROOT);
        if (FORGE_MODULE_ARTIFACTS.stream().anyMatch(name::startsWith)) {
            target.add(abs);
        }
    }

    /**
     * 把 classpath 里的相对条目转成绝对路径
     *
     * 游戏进程的工作目录是 gameDir，加载器进程的工作目录通常更靠上。
     * 原样传相对路径会让 java 在 gameDir 下找不到 GameBootstrap。
     *
     * @param classpath 加载器进程的 java.class.path
     * @return 绝对路径形式的 classpath，统一使用正斜杠
     */
    private static String toAbsoluteClasspath(String classpath) {
        StringBuilder sb = new StringBuilder();
        for (String entry : classpath.split(Pattern.quote(File.pathSeparator))) {
            if (entry.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(Path.of(entry).toAbsolutePath().normalize()
                    .toString().replace('\\', '/'));
        }
        return sb.toString();
    }

    private static List<Path> findJarsDeclaredInManifest(Path librariesDir,
                                                         String versionJsonText) throws IOException {
        List<Path> result = new ArrayList<>();

        try (Stream<Path> stream = Files.walk(librariesDir)) {
            List<Path> all = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return !n.contains("natives-windows-arm64")
                                && !n.contains("natives-windows-x86");
                    })
                    .collect(Collectors.toList());

            for (Path jar : all) {
                String rel = librariesDir.relativize(jar).toString().replace('\\', '/');
                if (versionJsonText.contains("\"" + rel + "\"")) {
                    result.add(jar);
                }
            }
        }
        return result;
    }

    private static String readAssetIndex(String versionJsonText) {
        Matcher m = ASSET_INDEX_PATTERN.matcher(versionJsonText);
        if (m.find()) {
            return m.group(1);
        }
        return "5";
    }
}