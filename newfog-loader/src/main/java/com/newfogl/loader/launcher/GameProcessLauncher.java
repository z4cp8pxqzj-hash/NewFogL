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
     * 官方 Forge 启动链的 maven 坐标（libraries 相对路径里的 group 目录 + artifact 目录）
     *
     * 只有这些坐标的 jar 进 module path 建 BOOT 层（11 号文档 5.1.1 节）。
     * 共享层里的原版补丁基座（client-srg-forge*.jar）和房间里的业务模组
     * 都不属于模块。
     *
     * M08-012：旧实现按文件名宽前缀匹配（含 "core-"、"forge-"、"fml_"、"fml-"、
     * "mixin-"），按当前 DualTest 计划实测会命中 32 个坐标，其中
     * com/electronwill/night-config/core/core-3.6.4.jar 是靠前缀侥幸对上的，
     * 而任何叫 core-1.0.jar / forge-2.0.jar 的业务库都会被误判成官方启动链。
     * 现按 group 目录 + artifact 目录精确匹配，再校验文件名以 <artifact>- 开头。
     */
    private static final List<String> FORGE_MODULE_COORDINATES = List.of(
            "cpw/mods/modlauncher/", "cpw/mods/securejarhandler/",
            "cpw/mods/bootstraplauncher/",
            "net/minecraftforge/fmlloader/", "net/minecraftforge/fmlcore/",
            "net/minecraftforge/javafmllanguage/", "net/minecraftforge/lowcodelanguage/",
            "net/minecraftforge/mclanguage/", "net/minecraftforge/forge/",
            "net/minecraftforge/accesstransformers/", "net/minecraftforge/coremods/",
            "net/minecraftforge/eventbus/", "net/minecraftforge/forgespi/",
            "net/minecraftforge/jarjarselector/", "net/minecraftforge/jarjarmetadata/",
            "net/minecraftforge/jarjarfilessystems/", "net/minecraftforge/mergetool/",
            "net/minecraftforge/unsafe/", "net/minecraftforge/mixinextras/",
            "net/minecraftforge/srgutils/",
            // Mixin 是 Forge 的 launch plugin：mixin jar 自带
            // META-INF/services/cpw.mods.modlauncher.api.ITransformationService 与
            // ILaunchPluginService（实测 jar 内容），不进 module path 就发现不到，
            // Forge 侧 Mixin 不生效
            "org/spongepowered/mixin/",
            "org/ow2/asm/asm/", "org/ow2/asm/asm-tree/", "org/ow2/asm/asm-commons/",
            "org/ow2/asm/asm-util/", "org/ow2/asm/asm-analysis/",
            "org/jline/jline-reader/", "org/jline/jline-terminal/",
            "net/minecrell/terminalconsoleappender/",
            "org/openjdk/nashorn/nashorn-core/",
            "org/apache/maven/maven-artifact/",
            "net/jodah/typetools/", "org/antlr/antlr4-runtime/",
            "com/electronwill/night-config/core/", "com/electronwill/night-config/toml/",
            "net/sf/jopt-simple/jopt-simple/",
            "org/apache/logging/log4j/log4j-api/", "org/apache/logging/log4j/log4j-core/",
            "com/google/code/gson/gson/", "com/google/guava/guava/",
            "com/google/guava/failureaccess/",
            "org/apache/commons/commons-lang3/", "org/slf4j/slf4j-api/");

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

            // M04-017 修复：库定位改走 json 声明的路径，不再 Files.walk 全目录。
            // json 既读原文（给 assetIndex 用）也解析成对象（给库定位用）
            Map<String, Object> versionJsonData = Json.parseObject(versionJson);

            Files.createDirectories(gameDir);
            Path nativesDir = gameDir.resolve("natives");

            GameOptionsInitializer.apply(gameDir, fullscreen, language, logger);

            if (NativeExtractor.isExtracted(nativesDir)) {
                logger.info(LogModule.Game, "natives 已存在，跳过解压");
            } else {
                // M04-017 修复：改走版本 json 声明的库列表逐个定位，
                // 不再 Files.walk 整个 libraries 目录再拿 json 原文做子串匹配
                List<Map<String, Object>> declaredLibraries = new ArrayList<>();
                for (Object raw : Json.array(versionJsonData, "libraries")) {
                    Map<String, Object> library = Json.asObject(raw);
                    if (!library.isEmpty()) {
                        declaredLibraries.add(library);
                    }
                }
                int extracted = NativeExtractor.extract(
                        librariesDir, declaredLibraries, nativesDir);
                logger.info(LogModule.Game, "natives 解压完成: " + extracted + " 个 dll");
            }

            // M04-017 修复：声明缺失的库要计数 + 前 5 条样例，
            // 不允许"少一个 jar"静默发生（07 号文档补充文档-2 1.5 节兜底口径）
            List<String> missingLibs = new ArrayList<>();
            List<Path> libJars = LibraryChecker.declaredJars(
                    librariesDir, versionJsonData, missingLibs);
            if (!missingLibs.isEmpty()) {
                int shown = Math.min(missingLibs.size(), 5);
                logger.warn(LogModule.Game, "版本 json 声明的库缺失 "
                        + missingLibs.size() + " 个（样例 " + shown + " 个）: "
                        + String.join(" / ", missingLibs.subList(0, shown)));
            }
            // M08-008：官方启动链核心 jar 只允许有一条类身份 —— 走 module path 建 BOOT 层。
            // version json 的 libraries 里若也列了它们，同一个 jar 会同时进应用 -cp，
            // 系统类加载器和 BOOT 层各定义一份，反射句柄 / 事件总线会撞
            // ClassCastException（11 号文档 2.7 节启动所有权）。这里先把模块 jar 从
            // -cp 候选里剔掉，两边取同一份列表，不可能脱钩。
            List<Path> forgeModuleJars = forgeModuleJarsOf(sandboxPlanFile);
            List<Path> moduleOnClasspath = new ArrayList<>();
            for (Path jar : libJars) {
                if (forgeModuleJars.contains(jar)) {
                    moduleOnClasspath.add(jar);
                }
            }
            libJars.removeAll(moduleOnClasspath);
            if (!moduleOnClasspath.isEmpty()) {
                List<String> samples = new ArrayList<>();
                for (Path jar : moduleOnClasspath) {
                    if (samples.size() < 5) {
                        samples.add(jar.getFileName().toString());
                    }
                }
                logger.info(LogModule.Game, "已从 -cp 剔除模块路径 jar "
                        + moduleOnClasspath.size() + " 个: " + String.join(" / ", samples));
            }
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
            String forgeModulePath = joinModulePath(forgeModuleJars);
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
            // M04-022 修复：进程退出后 stdout 里仍可能有未转发的缓冲行。
            // 进程结束后流必然关闭，读取线程会读到 null 自行退出，
            // 所以放宽到 10 秒并显式检查：仍未结束就告警，
            // 让"尾部日志缺失"变成可见事件而不是静默丢失
            reader.join(10000);
            if (reader.isAlive()) {
                logger.warn(LogModule.Game,
                        "输出读取线程 10 秒内未结束，游戏进程尾部日志可能不完整");
            }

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
        // M04-009 修复：改索引遍历——保留键若为 "key value" 两参数形式，
        // 其取值令牌一并跳过；旧实现只拦键，取值会作为位置参数漏进
        // 游戏命令行
        for (int i = 0; i < extra.size(); i++) {
            String arg = extra.get(i);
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
                // key 不含 = 且下一令牌不是旗标时，视其为该键的取值，一并丢弃
                if (eq <= 0 && i + 1 < extra.size()
                        && extra.get(i + 1) != null
                        && !extra.get(i + 1).startsWith("--")) {
                    ++i;
                }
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
    private static List<Path> forgeModuleJarsOf(Path planFile) throws IOException {
        if (planFile == null || !Files.isRegularFile(planFile)) {
            return List.of();
        }
        Map<String, Object> root = Json.parseObject(planFile);
        Path baseDir = planFile.toAbsolutePath().normalize().getParent();

        List<Path> modules = new ArrayList<>();
        boolean hasForgeRoom = false;
        for (Object item : Json.array(root, "rooms")) {
            Map<String, Object> node = Json.asObject(item);
            String loader = Json.string(node, "loader", "");
            // M08-004：只有真正接了官方链的 Forge 房间才需要 module path。
            // NeoForge 房间当前由 NewFog 自研发现 / 入口兜底（官方 FML 生命周期属 K4，
            // docs/11 36 行），把它的官方 jar 收进 module path 会造成"半接线"：
            // jar 被写进属性却无人消费，同时又被 -cp 剔除，房间实际拿不到它们。
            if (!"forge".equalsIgnoreCase(loader)) {
                continue;
            }
            hasForgeRoom = true;
            for (Object lib : Json.array(node, "libs")) {
                addIfOfficialModule(modules, lib, baseDir);
            }
        }
        if (!hasForgeRoom) {
            return List.of();
        }
        for (Object item : Json.array(root, "sharedLibs")) {
            addIfOfficialModule(modules, item, baseDir);
        }
        return modules;
    }

    /**
     * 把模块 jar 列表拼成 module path 字符串
     */
    private static String joinModulePath(List<Path> modules) {
        StringBuilder sb = new StringBuilder();
        for (Path p : modules) {
            if (sb.length() > 0) {
                sb.append(File.pathSeparatorChar);
            }
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * 若该条目是官方启动链核心坐标下的 jar，则加入模块列表（去重）
     *
     * 匹配口径见 FORGE_MODULE_COORDINATES 注释（M08-012）：
     * 相对 libraries 的 group/artifact 目录精确匹配 + 文件名以 <artifact>- 开头。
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
        if (officialModuleCoordinate(abs) != null) {
            target.add(abs);
        }
    }

    /**
     * 返回该 jar 的官方模块坐标（group/artifact），不是官方模块时返回 null
     *
     * @param jar 已绝对化的 jar 路径
     * @return 命中的坐标片段，未命中返回 null
     */
    private static String officialModuleCoordinate(Path jar) {
        String normalized = jar.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        String fileName = jar.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!fileName.endsWith(".jar")) {
            return null;
        }
        for (String coordinate : FORGE_MODULE_COORDINATES) {
            int at = normalized.lastIndexOf("/" + coordinate);
            if (at < 0) {
                continue;
            }
            String groupAndArtifact = coordinate.substring(0, coordinate.length() - 1);
            String artifact = groupAndArtifact.substring(groupAndArtifact.lastIndexOf('/') + 1);
            if (fileName.startsWith(artifact + "-")) {
                return coordinate;
            }
        }
        return null;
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

    private static String readAssetIndex(String versionJsonText) {
        Matcher m = ASSET_INDEX_PATTERN.matcher(versionJsonText);
        if (m.find()) {
            return m.group(1);
        }
        return "5";
    }
}