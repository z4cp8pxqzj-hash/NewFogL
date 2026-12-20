package com.newfogl.loader.launcher;

import com.newfogl.loader.installer.LoaderKind;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.model.LoaderProfile;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.model.RoomRequirements;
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

        // 分流统一走能力矩阵：房间要求什么（RoomRequirements 按规范扫描 jar）
        // 对档案已具备什么（LoaderProfile），有官方兜底的就交出去

        // 纯单加载器：只有一家有模组，就让它官方宿主直接接管（11 号文档 2.6
        // 路线甲）。单加载器没有"两家都要改原版类"的冲突，原生路径兼容性最好，
        // 没必要再走 NewFog 沙盒把原版类重定义一遍。
        if (install != null) {
            List<LoaderKind> active = activeLoaderKinds(context);
            if (active.size() == 1) {
                LoaderKind solo = active.get(0);
                InstallStage.Installed installed = install.rooms.get(solo);
                if (installed != null) {
                    context.logger.info(LogModule.Game,
                            "纯单加载器: " + solo.getLabel() + " 做宿主，走官方加载器路径");
                    List<SandboxPlanWriter.Room> rooms =
                            buildRooms(context, install, sandbox,
                                    solo.getKey(), false);
                    return launchWithExternalLoader(context, javaPath, memoryArgs,
                            installed, scriptPath, rooms);
                }
            }
        }

        // SRG 基座优先：产物齐备时不再把宿主让给官方加载器
        if (SrgBase.enabled()) {
            SrgBase.Base base = SrgBase.find(
                    context.paths.cacheDir, context.paths.librariesDir);
            if (base != null) {
                context.logger.info(LogModule.Game,
                        "SRG 基座已就绪（" + base.srgJar.getFileName()
                                + " + " + base.extraJar.getFileName()
                                + "），跳过官方宿主，由 NewFog 直接拉起");
                return launchWithSandbox(context, javaPath, memoryArgs,
                        scriptPath, install, sandbox);
            }
            context.logger.warn(LogModule.Game,
                    "已请求 SRG 基座但产物不全，退回原有分流");
        }

        InstallStage.Installed fabric = (install == null)
                ? null : install.rooms.get(LoaderKind.FABRIC);
        if (fabric != null) {
            RoomStatus status = assessRoom(context, LoaderKind.FABRIC);
            if (!status.runnable && status.hasMods()) {
                context.logger.warn(LogModule.Game,
                        "Fabric 房间要求的能力还没接（" + status.needs + "），档案: "
                                + status.profile.summary());
                if (status.profile.hasOfficialHost()) {
                    context.logger.warn(LogModule.Game, "本次交给官方加载器当宿主");
                    // 宿主接管主类之前，先把其余房间的计划准备好，
                    // 由代理在 premain 里挂载，不然后面根本没有机会建它们
                    List<SandboxPlanWriter.Room> rooms =
                            buildRooms(context, install, sandbox,
                                    LoaderKind.FABRIC.getKey(), false);
                    return launchWithExternalLoader(context, javaPath, memoryArgs,
                            fabric, scriptPath, rooms);
                }
            }
        }
        return launchWithSandbox(context, javaPath, memoryArgs, scriptPath, install, sandbox);
    }

    /**
     * 汇总 SRG 基座下需要 Mixin 的房间，供日志观察
     *
     * 文档依据：11 号文档 3.1 节（Mixin 运行时放共享层）、2.6 路线甲
     * （宿主 + 兼容层）。多房间的 Mixin 配置在游戏 JVM 里由同一个引擎
     * 绑定共享父统一织入（见 GameBootstrap.prepareMixins），因此这里只
     * 汇总、不拦截。
     *
     * @param context 上下文
     */
    private static void reportMixinRooms(LoaderContext context) {
        List<String> mixinRooms = new ArrayList<>();
        for (LoaderKind kind : LoaderKind.values()) {
            RoomStatus status = assessRoom(context, kind, true);
            if (!status.mods.isEmpty() && status.needs.mixin) {
                mixinRooms.add(kind.getKey());
            }
        }

        if (mixinRooms.isEmpty()) {
            context.logger.info(LogModule.Game,
                    "SRG 基座模式: 没有房间需要 Mixin");
        } else {
            context.logger.info(LogModule.Game,
                    "SRG 基座模式: 共享层统一织入 Mixin，房间 "
                            + String.join(", ", mixinRooms));
        }
    }

    /**
     * 找出有模组的加载器房间
     *
     * 纯单加载器判断用：只有一家有模组，才适合让它官方宿主直接接管
     *
     * @param context 上下文
     * @return 有模组的加载器列表
     */
    private static List<LoaderKind> activeLoaderKinds(LoaderContext context) {
        List<LoaderKind> active = new ArrayList<>();
        for (LoaderKind kind : LoaderKind.values()) {
            RoomStatus status = assessRoom(context, kind);
            if (status.hasMods()) {
                active.add(kind);
            }
        }
        return active;
    }

    /**
     * 一个房间的评估结果
     */
    private static final class RoomStatus {
        final LoaderKind kind;
        final LoaderProfile profile;
        final RoomRequirements needs;
        final List<Path> mods;
        final boolean runnable;

        RoomStatus(LoaderKind kind, LoaderProfile profile, RoomRequirements needs,
                   List<Path> mods, boolean runnable) {
            this.kind = kind;
            this.profile = profile;
            this.needs = needs;
            this.mods = mods;
            this.runnable = runnable;
        }

        boolean hasMods() {
            return !mods.isEmpty();
        }
    }

    /**
     * 评估一个房间：有什么模组、要求什么能力、我们能不能在沙盒里跑
     *
     * @param context 上下文
     * @param kind    加载器类型
     * @return 评估结果
     */
    private static RoomStatus assessRoom(LoaderContext context, LoaderKind kind) {
        return assessRoom(context, kind, false);
    }

    /**
     * 评估一个房间，并区分是否处于 SRG 基座 + 预转换路径
     *
     * @param context 上下文
     * @param kind    加载器类型
     * @param srgMode 是否启用 SRG 基座
     * @return 评估结果
     */
    private static RoomStatus assessRoom(LoaderContext context, LoaderKind kind,
                                         boolean srgMode) {
        Path roomDir = SrgBase.roomDir(context.paths.cacheDir,
                context.paths.deployedModsDir, kind.getKey());
        List<Path> mods = listJars(roomDir);
        LoaderProfile profile = LoaderProfile.ofRoom(kind.getKey());
        RoomRequirements needs = RoomRequirements.scan(roomDir);
        boolean runnable = mods.isEmpty()
                || profile.canRunInSandbox(needs, srgMode);
        return new RoomStatus(kind, profile, needs, mods, runnable);
    }
    /**
     * 组装三个房间（加 newfog 兜底房间）的类路径
     *
     * @param context 上下文
     * @param install 安装结果，可为空
     * @param sandbox 沙盒规划结果，可为空
     * @param hostOwnedLoader 由宿主自己负责的房间键；沙盒路径传 null
     * @return 房间列表，空房间由写入器过滤
     */
    private static List<SandboxPlanWriter.Room> buildRooms(LoaderContext context,
                                                           InstallStage.Result install,
                                                           DeployStage.Sandbox sandbox,
                                                           String hostOwnedLoader,
                                                           boolean srgMode) {
        // 类加载器名沿用沙盒规划的结果，保证日志和规则文件里能对上
        Map<String, String> names = new HashMap<>();
        if (sandbox != null) {
            for (SandboxPlanner.SandboxPlan plan : sandbox.plans) {
                names.put(plan.getLoader().name(), plan.getClassLoaderName());
            }
        }

        List<SandboxPlanWriter.Room> rooms = new ArrayList<>();
        for (LoaderKind kind : LoaderKind.values()) {
            RoomStatus status = assessRoom(context, kind, srgMode);
            InstallStage.Installed installed =
                    install == null ? null : install.rooms.get(kind);
            List<Path> libs = installed == null ? List.of() : installed.libraries;

            // 跑不了的房间整体剔除：只留库不装模组会造出"空房间"，
            // 游戏启动时审批里的 Mixin 目标找不到配置会直接崩
            if (!status.runnable && status.hasMods()) {
                context.logger.warn(LogModule.Arbiter,
                        "跳过 " + kind.getLabel() + " 房间的 " + status.mods.size()
                                + " 个模组：要求 " + status.needs
                                + "，档案 " + status.profile.summary());
                continue;
            }
            List<Path> mods = status.mods;

            String name = names.get(kind.name());
            if (name == null) {
                name = defaultClassLoaderName(kind);
            }
            boolean hostOwned = hostOwnedLoader != null
                    && hostOwnedLoader.equalsIgnoreCase(kind.getKey());
            // SRG 基座下所有房间的类已经是 SRG 名，不能再做一次到混淆名的映射，
            // 否则同一份 jar 会被翻成两套命名空间（11 号文档 3.8 节）
            String remap = srgMode
                    ? "none" : status.profile.remap.name().toLowerCase(Locale.ROOT);
            rooms.add(new SandboxPlanWriter.Room(kind.getKey(), name, libs, mods,
                    remap, hostOwned));
        }

        // 识别不出归属的模组住 newfog 房间，没有加载器私有库
        rooms.add(new SandboxPlanWriter.Room(
                "newfog",
                "NewFogSandboxClassLoader-NewFog-1",
                List.of(),
                listJars(SrgBase.roomDir(context.paths.cacheDir,
                        context.paths.deployedModsDir, "newfog")),
                "none"));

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
     * 官方加载器启动路径（宿主模式）
     *
     * 说明：合并版本 json 里该加载器的官方主类，直接拉起这家做宿主。
     *   · 纯单加载器：该加载器做宿主，其余房间为空，天然原生兼容
     *   · 混合模式：Forge / NeoForge / Fabric 房间以兼容层的形式挂到宿主上，
     *     由 HostAgent 代理在 premain 里挂载，而不是各自再拉一个官方主类
     *   · Fabric 模组引用 intermediary 名，只有 Knot 能映射回混淆名，所以
     *     Fabric 做宿主时必须走这条路径
     *
     * @param context     上下文
     * @param javaPath    游戏 Java
     * @param memoryArgs  内存参数
     * @param installed   宿主加载器的安装结果
     * @param scriptPath  启动脚本路径
     * @param rooms       三个房间的计划，用于挂载宿主之外的兼容层；可为空
     * @return 启动结果
     * @throws LaunchException 拉起失败
     */
    private static Result launchWithExternalLoader(LoaderContext context,
                                                   Path javaPath,
                                                   List<String> memoryArgs,
                                                   InstallStage.Installed installed,
                                                   Path scriptPath,
                                                   List<SandboxPlanWriter.Room> rooms) throws LaunchException {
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
            merged = VersionJsonMerger.merge(vanillaJson, installed.versionJson);
        } catch (IOException e) {
            throw new LaunchException("合并版本 json 失败: " + e.getMessage());
        }

        // M04-021 修复：口径选定为"实例设置优先、合并结果只做对照校验"。
        // 拉起用的 javaPath 来自 resolveJavaPath（instance.json），这里把
        // 合并 json 的 javaMajor 与它比对，不一致就告警并给出两个口径的值，
        // 让漂移可见，而不是留一个从不被消费的字段误导后来的人
        checkJavaMajor(context, javaPath, merged.javaMajor);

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
                context.arguments.accessToken,
                context.arguments.userType);

        LaunchCommandBuilder.Command command = LaunchCommandBuilder.build(
                merged, env, clientJar);
        command.jvmArgs.addAll(0, memoryArgs);

        // 除了宿主自己负责的房间，其余有模组的房间（兼容层）要挂进同一个游戏
        // 进程：先写计划文件，再生成带 Premain 的代理 jar，由 HostAgent 在主类
        // 接管前挂载。没有额外房间时不加代理，避免白改一个 jar 上去
        boolean hasExtraRoom = false;
        for (SandboxPlanWriter.Room room : rooms) {
            if (!room.hostOwned && !room.mods.isEmpty()) {
                hasExtraRoom = true;
                break;
            }
        }
        if (hasExtraRoom) {
            Path planFile = SandboxPlanWriter.write(
                    context.paths.cacheDir,
                    GAME_VERSION,
                    context.paths.librariesDir,
                    List.of(),
                    rooms,
                    approvalPlanFile(context),
                    context.logger);
            Path agentJar = AgentJarWriter.ensure(context.paths.cacheDir);
            // M04-002 修复：额外房间挂载组件缺一不可。此前计划或代理
            // jar 生成失败只 WARN 后继续拉起，Forge / NeoForge 房间静默
            // 不挂载，游戏照常启动，"部分房间没挂上"被藏进一次看似成
            // 功的启动（fail-open，违反 12 号文档"降级必须计数可见"与
            // 07 号文档 1.5 节"我们的失败不降级、不继续跑"）。按拍板
            // 口径"注入失败即中止"：任一组件缺失按拉起失败中止
            // （LaunchException → 退出码 7），不产生半配置启动
            if (planFile == null) {
                throw new LaunchException("宿主模式挂载额外房间失败：沙盒计划文件未生成"
                        + "（缓存目录: " + context.paths.cacheDir + "，写入原因详见上方日志）");
            }
            if (agentJar == null) {
                throw new LaunchException("宿主模式挂载额外房间失败：代理 jar 未生成"
                        + "（缓存目录: " + context.paths.cacheDir + "，"
                        + "常见原因为类路径上找不到 newfog-loader jar 或重写失败）");
            }
            command.jvmArgs.add(0, "-javaagent:" + agentJar.toAbsolutePath());
            command.jvmArgs.add("-Dnewfogl.plan=" + planFile.toAbsolutePath());
            context.logger.info(LogModule.Game,
                    "宿主模式挂载额外房间: " + planFile.getFileName());
        }

        // Fabric 只扫 gameDir\mods 这一层，不看子目录。共存模式下部署区按加载器
        // 分子目录、实例 mods 目录链到的是部署区根，于是子目录里的 jar 一个都
        // 扫不到 —— 这里显式把 fabric 房间目录声明成额外的模组源。
        // 纯单加载器宿主（Forge / NeoForge）时 Fabric 房间多半是空的，只有真
        // 有 Fabric 模组且 Fabric 又不是宿主时才需要补这个源
        Path deployedFabric = context.paths.deployedModsDir.resolve(LoaderKind.FABRIC.getKey());
        Path modsDir = context.paths.gameDir.resolve("mods");
        boolean fabricRoomHasMods = !listJars(deployedFabric).isEmpty();
        if (fabricRoomHasMods
                && !"fabric".equalsIgnoreCase(installed.kind.getKey())
                && !isSameDirectory(modsDir, deployedFabric)) {
            command.jvmArgs.add("-Dfabric.addMods="
                    + deployedFabric.toAbsolutePath().toString());
            context.logger.info(LogModule.Game,
                    "Fabric 模组目录: " + deployedFabric + "（mods 未直接指向它）");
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

        // 基座：srg jar 交给共享父定义原版类，extra jar 只带资源上系统类路径
        //（11 号文档 2.2 节要求原版类由共享父唯一定义）
        List<Path> sharedBase = List.of();
        List<Path> cpBase = null;
        boolean srgMode = false;
        if (SrgBase.enabled()) {
            SrgBase.Base base = SrgBase.find(
                    context.paths.cacheDir, context.paths.librariesDir);
            if (base != null) {
                sharedBase = base.parentJars();
                cpBase = base.classpathJars();
                srgMode = true;
                context.logger.info(LogModule.Game,
                        "基座: " + base.srgJar.getFileName() + " 由共享父定义原版类，"
                                + base.extraJar.getFileName() + " 只上资源");
            }
        }

        if (srgMode) {
            // 共享层统一织入 Mixin（11 号文档 3.1 节），多房间配置在游戏
            // JVM 里由同一引擎绑定共享父执行；这里只汇总，不拦截。
            reportMixinRooms(context);
        }

        List<SandboxPlanWriter.Room> rooms = buildRooms(
                context, install, sandbox, null, srgMode);
        Path planFile = SandboxPlanWriter.write(
                context.paths.cacheDir,
                GAME_VERSION,
                context.paths.librariesDir,
                sharedBase,
                rooms,
                approvalPlanFile(context),
                context.logger);

        // 基座已在上方解析：原版类交给共享父，这里只传类路径上的资源条目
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
                    context.arguments.accessToken,
                    context.arguments.userType,
                    context.arguments.gameArgs,
                    context.arguments.disableMultiplayer,
                    fullscreen,
                    null,
                    sandboxDir,
                    planFile,
                    cpBase,
                    context.logger);
            return new Result(scriptPath.toString(), exitCode);
        } catch (RuntimeException e) {
            throw new LaunchException("游戏进程启动失败: " + e.getMessage());
        }
    }

    /**
     * 审批单路径
     *
     * 文档依据：11 号文档 3.4 节（审批单是运行期的输入）
     *
     * @param context 上下文
     * @return 审批单文件；不存在返回 null（运行期不启用审批）
     */
    private static Path approvalPlanFile(LoaderContext context) {
        Path file = context.paths.cacheDir.resolve(
                com.newfogl.loader.approval.ApprovalPlanWriter.FILE_NAME);
        return Files.isRegularFile(file) ? file : null;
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
     * 判断两个目录是不是同一个
     *
     * 判断不了时返回 true：宁可少加一个参数，也不能让同一个目录被扫两遍，
     * 否则 Fabric 会报重复 mod
     *
     * @param a 目录一
     * @param b 目录二
     * @return 同目录或无法判断时返回 true
     */
    private static boolean isSameDirectory(Path a, Path b) {
        if (!Files.exists(a) || !Files.exists(b)) {
            return false;
        }
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return true;
        }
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
            // M04-014 修复：期望 Java 21 但加载器自身 JRE 不可用时，
            // 回退到默认 game Java 前必须可见——版本不匹配会导致
            // 游戏类文件版本校验失败，不告警就是静默坏启动
            context.logger.warn(LogModule.Game,
                    "instance.json 要求 Java 21，但加载器自身 JRE 缺失 ("
                            + loaderJava + ")，回退到默认 game Java ("
                            + context.paths.javaPath
                            + ")，若游戏闪退请安装 Java 21");
        }
        return context.paths.javaPath;
    }

    /**
     * 校验拉起用的 Java 与版本 json 声明是否一致
     *
     * 文档依据：03 号文档 12.1 节（Java 版本选择）、07 号文档补充文档-2 1.5 节
     * （兜底必须留痕）
     *
     * M04-021 修复：口径二选一，这里选定"实例设置优先、合并结果只做对照"。
     * 实际 Java 由 resolveJavaPath（--game-java → instance.json）决定，
     * 合并 json 的 javaMajor 不接管选择，只做一致性对照：
     * 不一致就告警并给出双方数值，让口径漂移可见；
     * 判定不了实际版本时打印一条说明，不静默跳过。
     *
     * @param context        上下文
     * @param javaPath       实际用来拉起游戏的 java.exe
     * @param declaredMajor  版本 json 合并结果声明的主版本
     */
    private static void checkJavaMajor(LoaderContext context, Path javaPath, int declaredMajor) {
        int actualMajor = readJavaMajor(javaPath);
        if (actualMajor <= 0) {
            context.logger.info(LogModule.Game,
                    "Java 版本对照跳过：无法从 " + javaPath + " 的 release 文件判定版本，"
                            + "版本 json 要求 Java " + declaredMajor);
            return;
        }
        if (actualMajor == declaredMajor) {
            return;
        }
        context.logger.warn(LogModule.Game,
                "Java 版本口径不一致：实际拉起用 " + javaPath + "（Java " + actualMajor
                        + "），版本 json 要求 Java " + declaredMajor
                        + "；以实例设置为准，若游戏报类文件版本错误请改 instance.json");
    }

    /**
     * 从 java.exe 推导其 JRE 主版本
     *
     * @param javaPath java.exe 路径（期望形如 &lt;java.home&gt;/bin/java.exe）
     * @return 主版本号；判定不了返回 -1
     */
    private static int readJavaMajor(Path javaPath) {
        if (javaPath == null) {
            return -1;
        }
        Path parent = javaPath.getParent();
        Path home = parent == null ? null : parent.getParent();
        if (home == null) {
            return -1;
        }
        Path release = home.resolve("release");
        if (!Files.exists(release)) {
            return -1;
        }
        try {
            Matcher matcher = Pattern.compile("JAVA_VERSION=\"(\\d+)")
                    .matcher(Files.readString(release, StandardCharsets.UTF_8));
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            }
        } catch (IOException | NumberFormatException ignored) {
            // release 文件读不出属于判定失败，由调用方打印跳过说明
        }
        return -1;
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
