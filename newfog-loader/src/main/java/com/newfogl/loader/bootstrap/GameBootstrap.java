package com.newfogl.loader.bootstrap;

import com.newfogl.loader.approval.ApprovalPlan;
import com.newfogl.loader.approval.ApprovalPlanReader;
import com.newfogl.loader.approval.TransformScanner;
import com.newfogl.loader.bootstrap.mapping.IntermediaryMappings;
import com.newfogl.loader.bootstrap.mapping.IMappingProvider;
import com.newfogl.loader.bootstrap.mapping.MappingProviders;
import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.MojangSrgMappings;
import com.newfogl.loader.bootstrap.mapping.NameMapper;
import com.newfogl.loader.bootstrap.mapping.RuntimeMappingFile;
import com.newfogl.loader.mixin.MixinEngine;
import com.newfogl.loader.mixin.NewFogMixinService;
import com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader;
import com.newfogl.loader.sandbox.NewFogSharedClassLoader;
import com.newfogl.loader.sandbox.RuntimeApprovalGate;
import com.newfogl.loader.util.Json;
import com.newfogl.loader.version.RuntimeCatalog;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GameBootstrap - 游戏进程内的引导入口
 *
 * 文档依据：03 号文档 10.2 节（共享父与环境加载器）、12.3 节（GameProcessLauncher 拉起游戏）、
 * 04 号文档 13.8 节（LaunchFlow 编排里的 onEnvMissing 环境缺失回调）、11 号文档 3.1 节（共享层与环境层）
 *
 * 职责：
 *   · 在游戏主类之前运行，按部署区的加载器子目录建立多个环境类加载器
 *   · 只建一个 NewFogSharedClassLoader，每个加载器子目录一个环境，父加载器相同
 *   · 建好环境后交给 ModDiscovery 发现并初始化模组，初始化前切换上下文类加载器
 *   · 设置线程上下文类加载器，再反射调用原版主类
 *   · 运行环境缺类时输出固定标记，供启动器捕获后引导用户换完整 JDK
 *
 * 不负责：
 *   · 扫描、预检、依赖排序与部署（由加载器侧各阶段完成）
 *   · 模组清单解析与入口调用（由 bootstrap\ModDiscovery 负责）
 *   · 日志文件（本进程的 stdout 会被启动器转发进日志）
 *
 * 依赖：
 *   · NewFogSharedClassLoader / NewFogEnvironmentClassLoader - 建类加载器树
 *   · ModDiscovery / ShimMods - 发现并初始化模组
 *   · RuntimeApprovalGate / ApprovalPlan - 运行期审批与 Mixin 目标
 *   · MixinEngine - 房间初始化前接入注入
 *
 * 被依赖：
 *   · GameProcessLauncher - 以本类为主类拉起游戏进程
 *   · HostAgent - premain 里调用 attachExtraRooms
 *
 * 说明：
 *   · 本类必须由系统类加载器加载，因此它自身不能出现在部署区
 *   · 原版与 libraries 仍由系统类加载器提供，模组通过父委派解析到它们
 *   · 参数约定：--newfogl-mods=<部署区根目录>，其余参数原样交给游戏
 *
 * 部署区布局（由 ModDeployer 决定）：
 *   {部署区根}/
 *       forge/*.jar
 *       neoforge/*.jar
 *       fabric/*.jar
 *       newfog/*.jar
 *   根目录直接放 jar 时（旧版布局）按单个 newfog 沙盒处理
 *
 * 类加载结构（箭头是 parent 方向）：
 *   系统类加载器  ←  NewFog 共享父加载器
 *                        ↑          ↑          ↑          ↑
 *                      Forge     NeoForge    Fabric     NewFog
 *   三家环境是兄弟，彼此不可见；核心类父优先，模组私有类子优先
 *
 * 标记协议：
 *   · 只有 JDK 类缺失、模块缺失、字节码版本不兼容、标准字符集缺失
 *     才输出 "[NEWFOG_ENV] <类别> <详情>"
 *   · 模组自身缺前置、入口类不存在等属于模组问题，只打普通日志，
 *     不能冒充运行环境缺失
 *   · 启动器只认行首 "[NEWFOG_ENV]"，不扫描裸异常名
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class GameBootstrap {

    private static final String MODS_PREFIX = "--newfogl-mods=";
    private static final String PLAN_PREFIX = "--newfogl-plan=";
    private static final String PREFIX = "[NewFog] ";
    private static final String ENV_TAG = "[NEWFOG_ENV] ";

    /** 日志里显示的审批单指纹前缀长度 */
    private static final int FINGERPRINT_PREFIX = 8;

    /** 沙盒父链顺序：靠前的沙盒是后面沙盒的父 */
    private static final String[] SANDBOX_ORDER = {"forge", "neoforge", "fabric", "newfog"};

    /** 原版主类，必须由系统类加载器解析，避免被沙盒遮蔽 */
    private static final String MAIN_CLASS = "net.minecraft.client.main.Main";

    /** 启动器写下的停止哨兵路径，由 GameProcessLauncher 通过系统属性传入 */
    private static final String STOP_FILE_PROPERTY = "newfogl.stopFile";

    private GameBootstrap() {
    }

    public static void main(String[] args) throws Throwable {
        String modsDir = null;
        String planFile = null;
        List<String> gameArgs = new ArrayList<>();

        for (String arg : args) {
            if (arg == null) {
                continue;
            }
            if (arg.startsWith(MODS_PREFIX)) {
                modsDir = arg.substring(MODS_PREFIX.length());
            } else if (arg.startsWith(PLAN_PREFIX)) {
                planFile = arg.substring(PLAN_PREFIX.length());
            } else {
                gameArgs.add(arg);
            }
        }

        // 元空间采样：超过上限时 JVM 会直接退出，先把趋势暴露给启动器
        MetaspaceWatcher.start();

        try {
            launchGame(modsDir, planFile, gameArgs);
        } catch (Throwable t) {
            String envKind = envErrorKind(t);
            if (envKind != null) {
                System.out.println(ENV_TAG + envKind + " " + describe(t));
                System.out.flush();
            }
            throw t;
        }
    }

    /**
     * 一个房间：一个兄弟环境类加载器要装的东西
     *
     * libs 是加载器自己的库（安装产物里的 libraries），mods 是这个房间的模组。
     * 两者都进同一个环境类加载器，加载器库排在前面。
     */
    private static final class Room {

        /** 加载器键：forge / neoforge / fabric / newfog */
        final String key;
        /** 类加载器名 */
        final String name;
        /** 加载器私有库 */
        final List<Path> libs;
        /** 模组 jar */
        final List<Path> mods;
        /** 计划里声明的映射种类：none / intermediary / mojang_srg */
        final String remap;
        /** 是否由宿主自己负责，代理挂载时必须跳过 */
        final boolean hostOwned;

        Room(String key, String name, List<Path> libs, List<Path> mods) {
            this(key, name, libs, mods, "none", false);
        }

        Room(String key, String name, List<Path> libs, List<Path> mods, String remap) {
            this(key, name, libs, mods, remap, false);
        }

        Room(String key, String name, List<Path> libs, List<Path> mods,
             String remap, boolean hostOwned) {
            this.key = key;
            this.name = name;
            this.libs = libs;
            this.mods = mods;
            this.remap = remap == null ? "none" : remap;
            this.hostOwned = hostOwned;
        }

        /**
         * 类路径：加载器库在前，模组在后，去重
         *
         * @return jar 路径列表
         */
        List<Path> classpath() {
            List<Path> all = new ArrayList<>(libs);
            for (Path mod : mods) {
                if (!all.contains(mod)) {
                    all.add(mod);
                }
            }
            return all;
        }
    }

    /**
     * 沙盒计划：共享层路径加房间列表
     */
    private static final class Plan {

        /** libraries 目录，游戏进程靠它找 intermediary 映射表；可为空 */
        final Path librariesDir;
        /** 共享层类路径 */
        final List<Path> sharedLibs;
        /** 审批单文件；为空表示运行期不启用审批 */
        final Path approvalPlan;
        /** 房间列表 */
        final List<Room> rooms;
        /** 游戏版本；官方加载器要它做内置模组版本判断 */
        final String gameVersion;
        /** intermediary→srg 映射文件；官方加载器的 MappingResolver 用它查名字 */
        final Path fabricMappings;
        /** 计划算出的共享层精确白名单（点分名） */
        final Set<String> sharedWhitelist;

        Plan(Path librariesDir, List<Path> sharedLibs, List<Room> rooms) {
            this(librariesDir, sharedLibs, null, rooms, null, null, null);
        }

        Plan(Path librariesDir, List<Path> sharedLibs, Path approvalPlan,
             List<Room> rooms) {
            this(librariesDir, sharedLibs, approvalPlan, rooms, null, null, null);
        }

        Plan(Path librariesDir, List<Path> sharedLibs, Path approvalPlan,
             List<Room> rooms, String gameVersion, Path fabricMappings) {
            this(librariesDir, sharedLibs, approvalPlan, rooms, gameVersion,
                    fabricMappings, null);
        }

        Plan(Path librariesDir, List<Path> sharedLibs, Path approvalPlan,
             List<Room> rooms, String gameVersion, Path fabricMappings,
             Set<String> sharedWhitelist) {
            this.librariesDir = librariesDir;
            this.sharedLibs = sharedLibs;
            this.approvalPlan = approvalPlan;
            this.rooms = rooms;
            this.gameVersion = gameVersion;
            this.fabricMappings = fabricMappings;
            this.sharedWhitelist = sharedWhitelist == null
                    ? Set.of() : Set.copyOf(sharedWhitelist);
        }

        boolean isEmpty() {
            return rooms.isEmpty();
        }
    }

    /**
     * 建立共享父与兄弟环境、发现模组并进入原版主类
     *
     * @param modsDir  部署区根目录，计划文件缺失时用来兜底扫描
     * @param planFile 沙盒计划文件路径，可为空
     * @param gameArgs 游戏参数
     * @throws Throwable 游戏主类抛出的任何异常都原样上抛
     */
    private static void launchGame(String modsDir, String planFile, List<String> gameArgs) throws Throwable {
        Plan plan = readPlan(planFile);
        if (plan.isEmpty()) {
            plan = planFromDirs(modsDir);
        }

        // 一条运行链只允许一个命名空间：共享层是 SRG 基座时，
        // 房间不能再要求转成混淆名（11 号文档 3.8 节）
        if (!plan.sharedLibs.isEmpty()) {
            for (Room room : plan.rooms) {
                if (!"none".equalsIgnoreCase(room.remap)) {
                    throw new IllegalStateException("SRG 基座下房间 " + room.key
                            + " 仍要求 " + room.remap + " 映射，命名空间不一致");
                }
            }
        }

        // B 路线地基：先把 intermediaries 与 SRG 两张映射表读进来。
        // B2/B3 靠 intermediary 翻 Fabric 模组，B5 靠 SRG 翻 Forge / NeoForge 模组
        prepareMappings(plan.librariesDir);

        // Fabric 兼容层：把映射查询器交给 FabricLoader 桩（路线甲"接口翻译"）。
        // 模组用 MappingResolver 动态查名字时拿到的就是真实映射链，不是猜的
        FabricLoader.getInstance().newfoglRegisterMappingResolver(
                new FabricMappingResolver(mappings, srgMappings));

        // Forge 房间化：Forge 房间不再走"整条官方 launch"，统一在共享父之后、
        // 由官方 TransformingClassLoader 接管（见下方 r5 接线）。
        Room forgeRoom = forgeRoomOf(plan.rooms);

        // 无模组且无共享层时保持系统类加载器；
        // 只要计划里有共享层类路径（SRG 基座），就必须建共享父来定义原版类
        // （11 号文档 2.2 节：原版类只能由共享父定义）
        ClassLoader gameLoader = ClassLoader.getSystemClassLoader();
        boolean needShared = !plan.isEmpty() || !plan.sharedLibs.isEmpty();

        if (!needShared) {
            System.out.println(PREFIX + "部署区没有模组且无共享层，直接启动游戏");
        } else {
            // 先把所有房间扫一遍：模组入口里可能查 FabricLoader，
            // 在任何一个入口被实例化之前，模组清单必须已经注入
            List<List<ModDiscovery.DiscoveredMod>> discovered = new ArrayList<>();
            List<ModContainer> containers = new ArrayList<>();
            Map<String, ModContainer> containersById = new LinkedHashMap<>();

            // 动态分析：记录真实初始化顺序、耗时与结果
            LoadOrderRecorder recorder = new LoadOrderRecorder();

            // 加载器与游戏自身的合成容器：模组常用
            // getModContainer("fabricloader").getMetadata().getVersion() 做版本门槛判断
            addSyntheticContainer(containers, containersById,
                    ShimMods.container("fabricloader", fabricLoaderVersion(),
                            "Fabric Loader", null));
            addSyntheticContainer(containers, containersById,
                    ShimMods.container("minecraft", planGameVersion(plan),
                            "Minecraft", null));
            addSyntheticContainer(containers, containersById,
                    ShimMods.container("java",
                            System.getProperty("java.version", "17"),
                            "Java", null));

            for (Room room : plan.rooms) {
                if (isOfficialFabric(room)) {
                    // Fabric 房间的模组发现、依赖解析、容器建立全部交给官方
                    // FabricLoaderImpl：这里扫出来的清单不再参与任何判断，
                    // 否则就是第二套加载器逻辑，和官方结果打架
                    discovered.add(new ArrayList<>());
                    continue;
                }
                List<ModDiscovery.DiscoveredMod> mods =
                        ModDiscovery.scan(room.mods, room.key);
                discovered.add(mods);

                for (ModDiscovery.DiscoveredMod mod : mods) {
                    if (mod.modId == null || mod.modId.isEmpty()) {
                        continue;
                    }
                    // 容器必须带真实 jar 路径：模组会用 getRootPaths()/findPath()
                    // 找自己的资源，缺失时会在 Path 上空指针
                    Path root = findModRoot(room.mods, mod.jarName);
                    if (root == null) {
                        System.out.println(PREFIX + "警告: 找不到 " + mod.modId
                                + " 在沙盒中的 jar（" + mod.jarName + "），容器根路径为空");
                    }
                    ModContainer container = ShimMods.container(
                            mod.modId, mod.version, null, root);
                    containers.add(container);
                    containersById.put(mod.modId, container);
                }
            }

            FabricLoader.getInstance().newfoglRegister(gameDirOf(gameArgs), containers,
                    planGameVersion(plan));

            // 共享父只建一个：原版类、共享接口和后续转换后的类都由它定义。
            // 审批单存在时，defineClass 之前多一道校验（文档 3.6 节）
            ApprovalPlan approval = readApprovalPlan(plan.approvalPlan);
            RuntimeApprovalGate gate = approval == null
                    ? null : new RuntimeApprovalGate(approval);
            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "NewFogSharedClassLoader-1", toUrls(plan.sharedLibs),
                    gameLoader, gate, plan.sharedWhitelist);
            gameLoader = shared;

            System.out.println(PREFIX + "共享父已建立，房间 " + plan.rooms.size()
                    + " 个，共享层 jar " + plan.sharedLibs.size()
                    + " 个，精确白名单 " + plan.sharedWhitelist.size() + " 个类");
            reportApprovalOnExit(shared);

            // Forge 房间化：官方 jar 只作 module path（启动器经
            // -Dnewfogl.forgeModulePath 传入），进程 -cp 里没有它们。
            // ForgeRoomLoader 自建 BOOT ModuleLayer 后跑官方扫描链，
            // 拿到 TransformingClassLoader 当房间类加载器。
            int forgeScopedIndex = -1;
            Object forgeScopedCtx = null;
            ClassLoader forgeScopedLoader = null;

            String forgeModulePath = System.getProperty("newfogl.forgeModulePath", "");
            if (forgeRoom != null && !forgeModulePath.isEmpty()) {
                ForgeRoomBridge.ensureReady();
                try {
                    Map<String, Object> forgeParams = officialForgeParams(
                            forgeRoom, plan.sharedLibs, gameArgs, plan.librariesDir,
                            forgeModulePath, planGameVersion(plan));
                    forgeScopedCtx = ForgeRoomBridge.startRoom(forgeParams, gameLoader);
                    forgeScopedLoader = ForgeRoomBridge.roomClassLoader(forgeScopedCtx);
                    forgeScopedIndex = plan.rooms.indexOf(forgeRoom);
                    System.out.println(PREFIX + "Forge 房间已接官方加载链，"
                            + "TransformingClassLoader=" + forgeScopedLoader);
                } catch (Throwable t) {
                    System.out.println(PREFIX + "Forge 官方加载链启动失败: " + describe(t));
                    throw t;
                }
            }

            // 原版引导挪到 Mixin 登记与官方加载器就绪之后：
            // 引导期加载的类同样要被审批与织入，否则这些类永远拿不到混入；
            // Main.main 里的 bootstrap 是幂等的，这里只需保证注册表先可用
            List<NewFogEnvironmentClassLoader> environments = new ArrayList<>();
            for (int i = 0; i < plan.rooms.size(); i++) {
                Room room = plan.rooms.get(i);
                // 房间化：Forge 房间由官方 TransformingClassLoader 接管，不再建环境层
                if (i == forgeScopedIndex) {
                    environments.add(null);
                    System.out.println(PREFIX + "沙盒 " + room.name
                            + " 由官方 TransformingClassLoader 接管，跳过环境层");
                    continue;
                }
                // 每家一个环境，parent 都是共享父，彼此不可见；
                // 名字空间各用各的：Fabric 房间走 pretransform 后的 SRG，
                // Forge / NeoForge 的 Mojang + SRG 映射在 B5 阶段接
                NewFogEnvironmentClassLoader environment =
                        new NewFogEnvironmentClassLoader(
                                room.name, toUrls(room.classpath()), shared,
                                mapperFor(room.remap), room.key);
                environments.add(environment);

                // 房间自带 fabric-loader 时补一个最小 FabricLauncher：
                // 引导型 Fabric 模组（如 CustomSkinLoader）会在 Mixin 插件里
                // 调 FabricLauncherBase.getLauncher().addToClassPath(...)，
                // 官方 Fabric 由 Knot 提供，沙盒里没有就会 NPE（路线甲兼容层）
                // Fabric 房间不走这里：它的启动器由官方 FabricLoaderImpl 驱动，
                // 提前挂代理会触发官方 "Duplicate setLauncher call!"
                if (!isOfficialFabric(room)
                        && FabricLauncherCompat.available(environment)
                        && FabricLauncherCompat.install(environment, room.classpath(),
                        "fabric".equalsIgnoreCase(room.key))) {
                    System.out.println(PREFIX + "沙盒 " + room.name
                            + " 已挂载 Fabric 启动器兼容层");
                }

                System.out.println(PREFIX + "沙盒 " + room.name
                        + " 装载 " + room.mods.size() + " 个模组、"
                        + room.libs.size() + " 个加载器库");
            }

            // Mixin 注入到原版类里的访问器/辅助类住在房间；定义原版类时
            // 共享父需要能解析到它们，否则 NoClassDefFoundError
            List<ClassLoader> roomFallbacks = new ArrayList<ClassLoader>(environments);
            if (forgeScopedIndex >= 0 && forgeScopedLoader != null) {
                roomFallbacks.set(forgeScopedIndex, forgeScopedLoader);
            }
            shared.setRoomFallbacks(roomFallbacks);

            // Fabric 房间负责 net.fabricmc.* 的解析：官方 fabric-loader 就在它这里，
            // 共享父定义原版类时若解析到别处的同名类型，模组会链接到另一份实现
            for (int i = 0; i < plan.rooms.size(); i++) {
                if (isOfficialFabric(plan.rooms.get(i))) {
                    shared.setFabricRoom(environments.get(i));
                    break;
                }
            }

            // Forge 房间补上 FML 的路径部分：插件的 onLoad 会直接读
            // FMLPaths.CONFIGDIR，未初始化时是 null，抛的是 Error，
            // Mixin 只兜 Exception，整轮配置选择会被打断（其余配置全部失效）
            // M07-010 修复：遍历 roomFallbacks 而不是 environments —— Forge 房间
            // 在 environments 里是 null 槽位，FMLPaths 实际住在官方
            // TransformingClassLoader（forgeScopedLoader）里，只遍历 environments
            // 会落到引导类加载器、ClassNotFoundException 被吞，TCL 那份始终没初始化
            prepareForgePaths(roomFallbacks, gameDirOf(gameArgs));

            // 入口点登记：容器与房间类加载器都就绪后、任何入口实例化之前完成。
            // 模组或 Fabric API 调 getEntrypointContainers 时返回的就是这一批。
            // Fabric 房间不在这里登记：官方 EntrypointStorage 自己管入口表
            for (int i = 0; i < plan.rooms.size(); i++) {
                if (isOfficialFabric(plan.rooms.get(i))) {
                    continue;
                }
                NewFogEnvironmentClassLoader environment = environments.get(i);
                if (environment == null) {
                    continue;
                }
                for (ModDiscovery.DiscoveredMod mod : discovered.get(i)) {
                    ModContainer provider = containersById.get(mod.modId);
                    if (provider == null) {
                        continue;
                    }
                    for (ModDiscovery.Entrypoint entrypoint : mod.entrypoints) {
                        FabricLoader.getInstance().newfoglRegisterEntrypoint(
                                entrypoint.type, entrypoint.className,
                                environment, provider);
                    }
                }
            }

            // Fabric 房间：交给官方加载器发现模组、解析依赖、建立入口表。
            // 必须早于 Mixin 登记，后面给 Mixin 类加载器挂兼容层时
            // 才能看到已经就绪的官方启动器，而不是先挂一个代理再被官方拒绝
            Path fabricModsDir = null;
            ClassLoader fabricEnv = null;
            Path runtimeMappings = runtimeMappingsFile(plan, planFile);
            for (int i = 0; i < plan.rooms.size(); i++) {
                Room room = plan.rooms.get(i);
                if (!isOfficialFabric(room)) {
                    continue;
                }
                fabricModsDir = officialFabricModsDir(room);
                fabricEnv = environments.get(i);
                FabricRoomBridge.prepare(fabricEnv,
                        officialFabricParams(room, fabricModsDir, runtimeMappings,
                                gameDirOf(gameArgs), gameArgs,
                                planGameVersion(plan)));
            }

            // 所有房间的配置一次性登记到同一个引擎，再开始初始化模组；
            // 原版类只由共享父定义，织入点也在共享父
            prepareMixins(plan, approval, shared, environments, forgeScopedIndex);

            // Forge 房间：@Mod 构造必须早于 Bootstrap（官方语义，文档 4.5）。
            // 官方 ModLoader 在此完成 gather/load/finish，之后再 Bootstrap。
            if (forgeScopedCtx != null) {
                ClassLoader prevForge = Thread.currentThread().getContextClassLoader();
                Thread.currentThread().setContextClassLoader(forgeScopedLoader);
                try {
                    ForgeRoomBridge.initMods(forgeScopedCtx);
                } finally {
                    Thread.currentThread().setContextClassLoader(prevForge);
                }
            }

            // 原版引导：注册表必须先可用，模组 main 入口才能直接用
            if (!plan.sharedLibs.isEmpty()) {
                bootstrapVanilla(shared);
            }

            // Fabric 的 preLaunch 在官方语义里早于游戏主类与其他入口
            if (fabricModsDir != null) {
                FabricRoomBridge.invoke("preLaunch");
            }

            for (int i = 0; i < plan.rooms.size(); i++) {
                Room room = plan.rooms.get(i);
                NewFogEnvironmentClassLoader environment = environments.get(i);

                if (isOfficialFabric(room)) {
                    // 入口由官方加载器按 preLaunch → main → client 顺序调用
                    continue;
                }

                // 房间化：Forge 房间已由官方 TCL + ModLoader 在 Bootstrap 之前初始化
                if (i == forgeScopedIndex) {
                    continue;
                }
                if (environment == null) {
                    continue;
                }

                // 模组静态代码可能用上下文类加载器找资源，初始化前切到本环境
                ClassLoader previous = environment.applyContextClassLoader();
                try {
                    ModDiscovery.initMods(room.name, environment, discovered.get(i), recorder);
                } finally {
                    NewFogEnvironmentClassLoader.restoreContextClassLoader(previous);
                }

                String remap = environment.remapSummary();
                if (!remap.isEmpty()) {
                    System.out.println(PREFIX + "沙盒 " + room.name + " " + remap);
                }
                String mixin = environment.mixinSummary();
                if (!mixin.isEmpty()) {
                    System.out.println(PREFIX + "沙盒 " + room.name + " " + mixin);
                }
                // M05-006：口径外共享类回退是共享层收口前的整改清单，必须随摘要可见
                String fallback = environment.fallbackSummary();
                if (!fallback.isEmpty()) {
                    System.out.println(PREFIX + "沙盒 " + room.name + " " + fallback);
                }
                // M05-007：同包跨层可见，供核对规划闭包是否漏项
                String crossLayer = environment.crossLayerSummary();
                if (!crossLayer.isEmpty()) {
                    System.out.println(PREFIX + "沙盒 " + room.name + " " + crossLayer);
                }
            }

            if (fabricModsDir != null) {
                // 主入口用房间类加载器做上下文，模组在 onInitialize 里找资源才落到房间
                ClassLoader previous = Thread.currentThread().getContextClassLoader();
                Thread.currentThread().setContextClassLoader(fabricEnv);
                try {
                    FabricRoomBridge.invoke("main");
                    FabricRoomBridge.invoke("client");
                } finally {
                    Thread.currentThread().setContextClassLoader(previous);
                }
            }

            // 全部房间初始化完再落盘：报告里是"真实发生过的顺序"
            recorder.write(loadOrderFile(planFile));

            // 主线程后续取上下文类加载器时落到共享父，不再指向某一家环境
            Thread.currentThread().setContextClassLoader(shared);
        }

        // 安全停机守护：启动器写哨兵文件后，在游戏主线程调用 Minecraft.stop()，
        // 让存档与资源正常收尾；原版客户端不读 stdin / 管道，只能走文件哨兵
        startStopWatcher(gameLoader);

        // 通过共享父解析原版主类；无模组时仍是系统类加载器
        Class<?> mainClass = Class.forName(MAIN_CLASS, true, gameLoader);
        mainClass.getMethod("main", String[].class)
                .invoke(null, (Object) gameArgs.toArray(new String[0]));
    }

    /**
     * 启动安全停机守护线程
     *
     * 文档依据：04 号文档 7.3 节（禁止无差别击杀）、07 号文档 4.3 节（原子操作）
     *
     * 职责：
     *   · 轮询启动器写下的停止哨兵文件
     *   · 命中后在守护线程直调 Minecraft.stop()（M07-003 口径修订：
     *     未做主线程投递，stop() 离线线程调用的线程安全性属
     *     审计 M07-V3 待运行验证项；确认需要主线程后再投递 execute）
     *
     * 不负责：
     *   · 强制结束进程（由启动器宽限期后按精确 PID 执行）
     *   · 在非官方类名链路里猜类名：找不到就记录原因，交给启动器兜底
     *
     * 说明：
     *   · 原版客户端不读 stdin / 管道，文件哨兵是唯一不侵入游戏的通道
     *   · 守护线程是 daemon，不会阻止游戏正常退出
     *
     * @param loader 共享父，用来解析原版类
     */
    private static void startStopWatcher(ClassLoader loader) {
        final String configured = System.getProperty(STOP_FILE_PROPERTY, "");
        if (configured.isEmpty()) {
            return;
        }
        final Path stopFile;
        try {
            stopFile = Path.of(configured);
        } catch (RuntimeException e) {
            throw new IllegalStateException("停止哨兵路径非法: " + configured, e);
        }

        Thread watcher = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (!Files.exists(stopFile)) {
                    continue;
                }
                System.out.println(PREFIX + "收到停止哨兵，尝试安全停机: " + stopFile);
                try {
                    Files.deleteIfExists(stopFile);
                } catch (IOException e) {
                    System.out.println(PREFIX + "停止哨兵删除失败（不阻断停机）: " + e);
                }
                // 收到哨兵时游戏可能还在启动，实例尚未建立；
                // 在启动器宽限期内重试，避免"有时优雅退出、有时被强杀"
                for (int i = 0; i < 8; i++) {
                    if (requestMinecraftStop(loader)) {
                        return;
                    }
                    try {
                        Thread.sleep(1000L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                System.out.println(PREFIX + "8 秒内未能请求安全停机，等待启动器强制关闭");
                return;
            }
        }, "NewFogStopWatcher");
        watcher.setDaemon(true);
        watcher.start();
        System.out.println(PREFIX + "安全停机守护已启动，哨兵: " + stopFile);
    }

    /**
     * 请求安全停机（M07-003：在守护线程直调，未切换主线程）
     *
     * @param loader 共享父
     * @return 已发出请求或已确定无法请求返回 true；实例尚未建立返回 false
     */
    private static boolean requestMinecraftStop(ClassLoader loader) {
        final String owner = "net/minecraft/client/Minecraft";
        try {
            Class<?> minecraft = Class.forName("net.minecraft.client.Minecraft", false, loader);

            Method getInstance = findMethod(minecraft, owner, "getInstance",
                    "()Lnet/minecraft/client/Minecraft;");
            if (getInstance == null) {
                System.out.println(PREFIX + "找不到 Minecraft.getInstance，交给启动器超时强杀");
                return true;
            }
            Object instance = getInstance.invoke(null);
            if (instance == null) {
                // 实例还没建立：交给外层在宽限期内重试
                return false;
            }

            Method stop = findMethod(minecraft, owner, "stop", "()V");
            if (stop == null) {
                System.out.println(PREFIX + "找不到 Minecraft.stop，交给启动器超时强杀");
                return true;
            }

            // stop() 只把 running 置为 false，由主循环退出后走正常 shutdown；
            // 不依赖 execute() 投递：它声明在父类 BlockableEventLoop 上，
            // 按 owner 精确查表查不到，猜父类会让行为变得不确定
            stop.invoke(instance);
            System.out.println(PREFIX + "已请求 Minecraft.stop()，"
                    + "游戏会在主循环下一次检查时保存并退出");
            return true;
        } catch (ClassNotFoundException e) {
            System.out.println(PREFIX + "当前链路没有官方类名 Minecraft，跳过安全停机");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println(PREFIX + "安全停机失败，交给启动器超时强杀: " + e);
            return true;
        }
    }

    /**
     * 按官方名查 SRG 方法，查不到再退回官方名
     *
     * @param owner          官方所属类
     * @param officialOwner  内部名形式的官方所属类
     * @param officialName   官方方法名
     * @param officialDesc   官方描述符
     * @param parameterTypes 参数类型
     * @return 可访问的方法；找不到返回 null
     */
    private static Method findMethod(Class<?> owner,
                                     String officialOwner,
                                     String officialName,
                                     String officialDesc,
                                     Class<?>... parameterTypes) {
        if (srgMappings != null) {
            String srg = srgMappings.srgMethodOfOfficial(
                    officialOwner, officialName, officialDesc);
            if (srg != null) {
                try {
                    Method method = owner.getDeclaredMethod(srg, parameterTypes);
                    method.setAccessible(true);
                    return method;
                } catch (NoSuchMethodException ignored) {
                    // 映射命中但类里没有，继续试官方名
                }
            }
        }
        try {
            Method method = owner.getDeclaredMethod(officialName, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * 在官方宿主进程里挂载额外房间
     *
     * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 12.3 节（启动路径接管）
     *
     * 说明：
     *   · 只在 -javaagent 的 premain 里调用（见 HostAgent）
     *   · Fabric 房间必须跳过：宿主是官方 Fabric 加载器，重复初始化会重复注册
     *   · 不注入 FabricLoader 清单，也不切主线程上下文类加载器：
     *     主线程随后要交给宿主，动了会干扰它的类加载。
     *     边界（M07-015）：因此宿主房间里的模组经 FabricLoader 查不到本房间容器，
     *     这是有意取舍，不是隔离缺陷；宿主房间需要容器视图时另设接线
     *   · 审批门、精确白名单与 loaderKey 与主链路同口径（M07-015 修复）：
     *     同一份计划里的 approvalPlan / sharedWhitelist 在宿主路径同样生效
     *
     * @param planFile 沙盒计划文件
     * @return 至少挂载了一个房间返回 true
     */
    public static boolean attachExtraRooms(Path planFile) {
        if (planFile == null || !Files.isRegularFile(planFile)) {
            // 代理是带着计划路径挂上来的，读不到就是拉起侧有缺口（L4）
            throw new IllegalStateException("宿主挂载的计划文件不存在: " + planFile);
        }

        Plan plan = readPlan(planFile.toString());
        if (plan.isEmpty()) {
            System.out.println(PREFIX + "计划为空，宿主不挂载额外房间");
            return false;
        }

        prepareMappings(plan.librariesDir);

        // Fabric 兼容层：把映射查询器交给 FabricLoader 桩（路线甲"接口翻译"）。
        // 模组用 MappingResolver 动态查名字时拿到的就是真实映射链，不是猜的
        FabricLoader.getInstance().newfoglRegisterMappingResolver(
                new FabricMappingResolver(mappings, srgMappings));

        // 父加载器用系统类加载器：宿主进程的原版类与加载器库都在系统类路径上。
        // M07-015：审批门与精确白名单与主链路同一口径——同一份计划里的
        // approvalPlan / sharedWhitelist 在这里同样生效，宿主房间不是免审通道
        ApprovalPlan hostApproval = readApprovalPlan(plan.approvalPlan);
        RuntimeApprovalGate hostGate = hostApproval == null
                ? null : new RuntimeApprovalGate(hostApproval);
        NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                "NewFogSharedClassLoader-Host-1",
                toUrls(plan.sharedLibs),
                ClassLoader.getSystemClassLoader(),
                hostGate,
                plan.sharedWhitelist);

        LoadOrderRecorder recorder = new LoadOrderRecorder();
        // 房间键必须唯一：重复会让同一个模组被扫两遍、入口被调两次
        Set<String> seenKeys = new HashSet<>();
        int attached = 0;

        for (Room room : plan.rooms) {
            if (room.hostOwned) {
                System.out.println(PREFIX + "跳过宿主负责的房间: " + room.key);
                continue;
            }
            if (room.mods.isEmpty()) {
                continue;
            }
            if (!seenKeys.add(room.key.toLowerCase(Locale.ROOT))) {
                System.out.println(PREFIX + "计划里房间键重复，跳过重复项: " + room.key);
                continue;
            }

            NewFogEnvironmentClassLoader environment =
                    new NewFogEnvironmentClassLoader(
                            room.name, toUrls(room.classpath()), shared,
                            mapperFor(room.remap), room.key);

            System.out.println(PREFIX + "宿主挂载 " + room.name
                    + "，模组 " + room.mods.size() + " 个、加载器库 "
                    + room.libs.size() + " 个");

            ClassLoader previous = environment.applyContextClassLoader();
            try {
                ModDiscovery.initMods(room.key, environment,
                        ModDiscovery.scan(room.mods, room.key), recorder);
            } finally {
                NewFogEnvironmentClassLoader.restoreContextClassLoader(previous);
            }

            String remap = environment.remapSummary();
            if (!remap.isEmpty()) {
                System.out.println(PREFIX + "宿主房间 " + room.name + " " + remap);
            }
            // M05-006：同上，口径外回退必须可见
            String fallback = environment.fallbackSummary();
            if (!fallback.isEmpty()) {
                System.out.println(PREFIX + "宿主房间 " + room.name + " " + fallback);
            }
            // M05-007：同上，同包跨层可见
            String crossLayer = environment.crossLayerSummary();
            if (!crossLayer.isEmpty()) {
                System.out.println(PREFIX + "宿主房间 " + room.name + " " + crossLayer);
            }
            attached++;
        }

        if (attached == 0) {
            return false;
        }

        recorder.write(loadOrderFile(planFile.toString()));
        reportApprovalOnExit(shared);
        System.out.println(PREFIX + "宿主进程额外挂载 " + attached + " 个房间");
        return true;
    }

    /**
     * 进程退出时打印审批摘要
     *
     * 说明：游戏主循环会一直阻塞，审批计数只能在退出时汇总，
     * 所以挂一个关闭钩子，保证日志里一定有这道关卡的最终结果。
     *
     * @param shared 共享父
     */
    private static void reportApprovalOnExit(NewFogSharedClassLoader shared) {
        if (shared.approvalSummary().isEmpty()) {
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println(PREFIX + "审批摘要: " + shared.approvalSummary());
            for (String sample : shared.approvalRejectSamples()) {
                System.out.println(PREFIX + "审批拒绝样例: " + sample);
            }
            // M05-005：无基线放行的类也要给样例（前 5 条），
            // 让"哪些共享类没有基线可核对"可核对而不是只有一个数字
            for (String sample : shared.approvalExemptSamples()) {
                System.out.println(PREFIX + "无基线放行样例: " + sample);
            }
        }, "NewFog-Approval-Report"));
    }

    /**
     * 载入审批单
     *
     * 文档依据：11 号文档 3.4 节（审批单是运行期的输入）、3.6 节（运行期审批）
     *
     * 说明：
     *   · 审批单不存在时返回 null，保持旧行为，不阻断启动
     *   · 读取失败只提示，不启用审批（宁可少一道关卡，也不让游戏起不来）
     *
     * @param planFile 审批单路径，可为空
     * @return 审批单；不启用时返回 null
     */
    private static ApprovalPlan readApprovalPlan(Path planFile) {
        if (planFile == null) {
            return null;
        }
        if (!Files.isRegularFile(planFile)) {
            // 计划里写了审批单路径却找不到，说明写计划的一方有缺口（L4）
            throw new IllegalStateException("审批单不存在: " + planFile);
        }
        try {
            ApprovalPlan plan = ApprovalPlanReader.read(planFile);
            String shortFingerprint = plan.fingerprint.length() > FINGERPRINT_PREFIX
                    ? plan.fingerprint.substring(0, FINGERPRINT_PREFIX) : plan.fingerprint;
            System.out.println(PREFIX + "审批单已载入: 类 " + plan.size()
                    + " 个，步骤 " + plan.stepCount() + " 条，指纹 " + shortFingerprint);
            return plan;
        } catch (IOException | RuntimeException e) {
            // 审批单由我们自己写出，读不回来属于 L4，不降级为"不启用审批"
            throw new IllegalStateException("审批单读取失败: " + planFile, e);
        }
    }

    /** Mixin 引擎是进程级单例，绑定共享父；多房间配置统一登记（3.1 节） */
    private static boolean mixinReady;
    /** 已绑定 Mixin 的房间名，供重复绑定时报错 */
    private static String mixinRoom;

    /**
     * 把所有房间的 Mixin 配置一次性登记到同一个引擎
     *
     * 文档依据：11 号文档 3.3 节（修改原版类必须经 NewFog）、3.6 节（定义前审批）、
     *           3.8 节（一条运行链只允许一个命名空间）
     *
     * 说明：
     *   · 原版类只由共享父定义，织入点也在共享父；引擎绑定共享父
     *   · 混入类字节由共享父 + 各房间环境聚合提供，内嵌 jar 也能读到
     *   · 目标取所有房间的并集；配置去重后一次登记
     *   · 任何目标与命名空间不一致都属于接线错误（L4），不降级
     *
     * @param plan         沙盒计划
     * @param approval     审批单，可为空
     * @param shared       共享父
     * @param environments 房间环境，按 plan.rooms 顺序
     */
    private static void prepareMixins(Plan plan, ApprovalPlan approval,
                                      NewFogSharedClassLoader shared,
                                      List<NewFogEnvironmentClassLoader> environments,
                                      int skipIndex) {
        Set<String> allTargets = new HashSet<>();
        List<String> allConfigs = new ArrayList<>();
        StringBuilder detail = new StringBuilder();

        for (int i = 0; i < plan.rooms.size(); i++) {
            Room room = plan.rooms.get(i);
            // Forge 房间化下 Mixin 仍由 NewFog 单一内核接管（不交给官方 FML 的
            // Mixin 服务），所以这里不能按 skipIndex 跳过；skipIndex 只决定
            // 房间类加载器归属（官方 TransformingClassLoader）
            Set<String> targets = approval == null
                    ? Set.of() : approval.collectMixinTargets(room.key);
            if (targets.isEmpty()) {
                continue;
            }
            if (!"none".equalsIgnoreCase(room.remap)) {
                // 审批单里的目标是 SRG 名，房间却还要转成别的命名空间，
                // 运行期 shouldTransform 永远不会命中，属于假生效
                throw new IllegalStateException(room.name + " 的 Mixin 目标是 SRG 名，但房间仍要求 "
                        + room.remap + " 映射；需要同时开启预转换与 SRG 基座");
            }

            List<String> configs = TransformScanner.collectConfigNames(room.mods, room.key);
            if (configs.isEmpty()) {
                throw new IllegalStateException(
                        room.name + " 有 " + targets.size() + " 个 Mixin 目标却没有配置");
            }

            allTargets.addAll(targets);
            for (String config : configs) {
                if (!allConfigs.contains(config)) {
                    allConfigs.add(config);
                }
            }
            detail.append(room.name).append("：目标 ").append(targets.size())
                    .append("，配置 ").append(configs.size()).append("；");
            if ("fabric".equalsIgnoreCase(room.key)) {
                // Fabric 侧配置是"完整路线"的关键，逐份列出来便于核对
                System.out.println(PREFIX + "Fabric 房间配置: " + String.join(", ", configs));
            }
        }

        if (allTargets.isEmpty()) {
            return;
        }

        // Mixin 用这个加载器定义插件类，插件看到的 FabricLauncherBase 是这里的副本；
        // 引导型模组（CustomSkinLoader）在插件里调用它，必须在这个加载器上挂兼容层，
        // 而 addToClassPath 仍然要落到真正的 Fabric 房间
        ClassLoader fabricRoom = null;
        List<Path> fabricJars = List.of();
        for (int i = 0; i < plan.rooms.size(); i++) {
            if ("fabric".equalsIgnoreCase(plan.rooms.get(i).key)) {
                fabricRoom = environments.get(i);
                fabricJars = plan.rooms.get(i).classpath();
                break;
            }
        }
        List<ClassLoader> nonNullEnvs = new ArrayList<>();
        for (ClassLoader e : environments) {
            if (e != null) {
                nonNullEnvs.add(e);
            }
        }
        MixinClassLoader mixinLoader = new MixinClassLoader(
                shared, nonNullEnvs, fabricRoom);
        if (fabricRoom != null
                && FabricLauncherCompat.install(mixinLoader, fabricRoom, fabricJars, false)) {
            System.out.println(PREFIX + "Mixin 加载器已挂载 Fabric 启动器兼容层");
        }
        NewFogMixinService.ByteSource source = name -> {
            byte[] bytes = shared.bytesOf(name);
            if (bytes != null) {
                return bytes;
            }
            for (ClassLoader environment : environments) {
                if (environment == null) {
                    continue;
                }
                byte[] candidate = readRoomClassBytes(environment, name);
                if (candidate != null) {
                    return candidate;
                }
            }
            return null;
        };

        // 先做配置预校验：此时引擎还没初始化，加载混入类不会触发 Mixin 选择，
        // 否则第一次类定义会把选择锁在一个无关类上，主类之后就选不中了
        List<String> usableConfigs = new ArrayList<>();
        for (String config : allConfigs) {
            if (validateConfig(config, mixinLoader)) {
                usableConfigs.add(config);
            }
        }

        // 引擎只初始化一次，绑定共享父；所有房间的配置在模组初始化前登记完
        MixinEngine.initialize(mixinLoader, source, allTargets);
        for (String config : usableConfigs) {
            MixinEngine.addConfiguration(config);
        }
        System.out.println(PREFIX + "Mixin 配置登记: 计划 " + allConfigs.size()
                + " 份，实际 " + MixinEngine.configurations().size()
                + " 份（拦截 " + (allConfigs.size() - usableConfigs.size()) + " 份）");

        // 提前为原版主类做一次配置选择：引导型模组的插件（CustomSkinLoader）
        // 只在"以 Main 为目标"时被 Mixin 选中，等真正加载 Main 就太晚了。
        // 插件里常用 ServiceLoader（无参 load 走 TCCL），这里把 TCCL 换成
        // Mixin 聚合加载器，保证接口与实现是同一份类
        ClassLoader previousContext = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(mixinLoader);
        boolean mainSelectable = false;
        try {
            mainSelectable = MixinEngine.couldTransform("net/minecraft/client/main/Main");
        } catch (Throwable t) {
            // 正常情况下不会走到这里：带插件的配置都套了 PluginGuard，
            // 插件抛的 Error 已被转成 Exception，由 Mixin 只跳过那一份。
            // 真出现说明是指纹之外的异常，明确报出来，不重试、不猜
            System.out.println(PREFIX + "主类 Mixin 预选择失败（不属于单份配置的插件问题）: "
                    + mixinFailureSummary(t));
            t.printStackTrace(System.out);
        } finally {
            Thread.currentThread().setContextClassLoader(previousContext);
        }
        System.out.println(PREFIX + "主类 Mixin 预选择: " + mainSelectable);
        System.out.println(PREFIX + "Mixin 选择状态: " + MixinEngine.selectionState());
        reportUnselected(allConfigs);

        mixinReady = true;
        mixinRoom = "all";
        System.out.println(PREFIX + "[Weave] " + detail);
        System.out.println(PREFIX + "[Weave] 合计目标 " + allTargets.size()
                + " 个，配置 " + allConfigs.size() + " 份");
    }

    /**
     * 报告没被 Mixin 选中的配置
     *
     * 说明：
     *   · 登记成功不等于生效：Mixin 只选环境匹配、且没被自身判废的配置，
     *     没选中的配置不会调插件、也不会注入，必须显式暴露出来
     *   · 名字取自 Mixin 的全局待选集合，选中一份就少一份
     *
     * @param registered 我们登记过的配置名
     */
    private static void reportUnselected(List<String> registered) {
        Set<String> remaining = new HashSet<>();
        try {
            for (org.spongepowered.asm.mixin.transformer.Config config
                    : org.spongepowered.asm.mixin.Mixins.getConfigs()) {
                remaining.add(config.getName());
            }
        } catch (Throwable t) {
            System.out.println(PREFIX + "读取 Mixin 待选配置失败: " + t);
            return;
        }
        List<String> missed = new ArrayList<>();
        for (String name : registered) {
            if (remaining.contains(name)) {
                missed.add(name);
            }
        }
        if (missed.isEmpty()) {
            return;
        }
        System.out.println(PREFIX + "Mixin 未选中配置 " + missed.size() + " 份: "
                + String.join(", ", missed));
    }

    /**
     * 把一次 Mixin 选择失败压缩成一行
     *
     * 说明：
     *   · 抛出的往往是 Error，Mixin 自己的日志不会承接，这里必须自己报清
     *   · 定位信息取第一个"不属于 Mixin / JDK / 本加载器"的栈帧，
     *     那就是出问题的模组插件，便于判断该拦截谁
     *
     * @param t 失败原因
     * @return 形如 "ServiceConfigurationError: ... ← NPE: ...（模组类.方法）"
     */
    private static String mixinFailureSummary(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String where = "";
        for (StackTraceElement frame : t.getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith("org.spongepowered.")
                    || cls.startsWith("java.")
                    || cls.startsWith("jdk.")
                    || cls.startsWith("com.newfogl.")) {
                continue;
            }
            where = "（" + cls + "." + frame.getMethodName() + "）";
            break;
        }
        String base = root == t ? t.toString() : t + " ← " + root;
        return base + where;
    }

    /**
     * 初始化 Forge 房间里的 FML 路径
     *
     * 文档依据：11 号文档 2.6 节路线甲（另一家做兼容层）
     *
     * 说明：
     *   · 官方 Forge 由 ModLauncher 调 FMLPaths.loadAbsolutePaths 完成这一步
     *   · 沙盒里没有 ModLauncher，FMLPaths 的 absolutePath 全是 null，
     *     任何在 Mixin 插件 onLoad 里读配置目录的模组都会抛 NPE → EIIE，
     *     而 Mixin 的选择循环只兜 Exception，会把后续全部配置一起带走
     *   · 只做"纯路径"这一块，不冒充 FML 的加载流程
     *   · 入参是 roomFallbacks：Forge 房间的真实加载器是官方
     *     TransformingClassLoader，不在 environments 里（那边是 null 槽位）
     *
     * @param loaders 房间类加载器列表，含官方接管的那一份
     * @param gameDir 游戏目录
     */
    private static void prepareForgePaths(List<ClassLoader> loaders, Path gameDir) {
        for (ClassLoader environment : loaders) {
            if (environment == null) {
                continue;
            }
            try {
                Class<?> fmlPaths = Class.forName(
                        "net.minecraftforge.fml.loading.FMLPaths", true, environment);
                Method load = fmlPaths.getMethod("loadAbsolutePaths", Path.class);
                load.invoke(null, gameDir);
                System.out.println(PREFIX + "FML 路径已初始化（" + environment
                        + "）：" + gameDir);
            } catch (ClassNotFoundException e) {
                // 没装 Forge 的房间本来就没有这个类
            } catch (ReflectiveOperationException e) {
                // 有类却初始化失败，属于接线缺口：模组会因此拿不到配置目录
                throw new IllegalStateException("FML 路径初始化失败: " + environment, e);
            }
        }
    }

    /**
     * 预校验一份 mixin 配置
     *
     * 文档依据：11 号文档 3.3 节（配置解析失败要计数不阻断）、
     *           用户策略（多加载器同源做适配，其余拦截并明确报错）
     *
     * 缺混入类的配置（MCreator 残包常见）会让 Mixin 在 PREPARE 阶段
     * 整批失败；这里提前拦下并打 ERROR，一个坏配置不拖垮整个启动。
     *
     * @param config      配置名
     * @param mixinLoader Mixin 聚合加载器
     * @return 配置可用返回 true
     */
    private static boolean validateConfig(String config, ClassLoader mixinLoader) {
        try (java.io.InputStream in = mixinLoader.getResourceAsStream(config)) {
            if (in == null) {
                System.out.println(PREFIX + "拦截 mixin 配置（读不到资源）: " + config);
                return false;
            }
            String json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            com.newfogl.loader.approval.MixinConfig parsed =
                    com.newfogl.loader.approval.MixinConfig.parse(config, json);
            if (parsed == null) {
                System.out.println(PREFIX + "拦截 mixin 配置（JSON 解析失败）: " + config);
                return false;
            }
            // 注解里的目标名是模组编译期的名字（Fabric 是 Yarn），真正应用时
            // Mixin 会按配置的 refmap 换成运行期名字；预校验也必须走同一张表，
            // 否则会把本来能用的配置误判成"目标类缺失"
            Map<String, String> refmapClasses = readRefmapClasses(parsed.refmap, mixinLoader);
            for (String className : parsed.classes) {
                try {
                    Class.forName(className, false, mixinLoader);
                    // 目标类不存在时 Mixin 会在 PREPARE 阶段整批失败（可选前置没装），
                    // 这里提前拦下，别让它拖垮启动
                    byte[] bytes;
                    try (java.io.InputStream classIn = mixinLoader.getResourceAsStream(
                            className.replace('.', '/') + ".class")) {
                        bytes = classIn == null ? null : classIn.readAllBytes();
                    }
                    if (bytes == null) {
                        System.out.println(PREFIX + "拦截 mixin 配置（读不到混入类 " + className
                                + "）: " + config);
                        return false;
                    }
                    // 混入类在 PREPARE 阶段就会触发自身的类初始化。引用 FML 运行时
                    // 的混入（FMLLoader.getLoadingModList 之类）在 Forge 运行时
                    // 尚未接管时会抛 NPE，而 Mixin 只兜 Exception，Error 会把
                    // 整轮配置选择带走。这里是静态判定，不靠试
                    String forgeRef = forgeRuntimeReference(bytes);
                    if (forgeRef != null) {
                        System.out.println(PREFIX + "拦截 mixin 配置（" + className
                                + " 依赖 Forge 运行时 " + forgeRef + "）: " + config);
                        return false;
                    }
                    com.newfogl.loader.approval.MixinTargetReader.Result targets =
                            com.newfogl.loader.approval.MixinTargetReader.read(bytes);
                    for (String target : targets.targets) {
                        // refmap 只登记"需要换名"的目标，没登记的按原样校验
                        String mappedTarget = refmapClasses.getOrDefault(target, target);
                        String targetName = mappedTarget.replace('/', '.');
                        try {
                            Class.forName(targetName, false, mixinLoader);
                        } catch (ClassNotFoundException e) {
                            System.out.println(PREFIX + "拦截 mixin 配置（目标类缺失 "
                                    + targetName + "）: " + config);
                            return false;
                        } catch (Throwable t) {
                            System.out.println(PREFIX + "拦截 mixin 配置（目标类加载失败 "
                                    + targetName + "）: " + config + "，" + t);
                            return false;
                        }
                    }
                } catch (ClassNotFoundException e) {
                    System.out.println(PREFIX + "拦截 mixin 配置（缺混入类 " + className
                            + "）: " + config);
                    return false;
                } catch (Throwable t) {
                    System.out.println(PREFIX + "拦截 mixin 配置（混入类加载失败 " + className
                            + "）: " + config + "，" + t);
                    return false;
                }
            }
            guardPlugin(config, json, parsed, mixinLoader);
            return true;
        } catch (java.io.IOException | RuntimeException e) {
            System.out.println(PREFIX + "拦截 mixin 配置（读取异常）: " + config + "，" + e);
            return false;
        }
    }

    /**
     * 给带插件的配置套一层守卫
     *
     * 文档依据：11 号文档 3.3 节（一份坏配置只拦截它自己）、
     *           用户策略（能适配的适配，其余的拦截并明确报错）
     *
     * 说明：
     *   · 插件在 onLoad 里抛 Error（EIIE / ServiceConfigurationError）时，
     *     Mixin 只兜 Exception，整轮配置选择会被打断，后面全部配置作废
     *   · 这里把插件替换成 PluginGuard：守卫调用真插件，失败时转成 Exception，
     *     Mixin 就会只跳过这一份配置
     *   · 插件类本身加载不出来时不替换，留给 Mixin 自己报"companion plugin"，
     *     那份配置仍会生效（比整份拦掉更接近原行为）
     *
     * @param config      配置名
     * @param json        配置原文
     * @param parsed      解析结果
     * @param mixinLoader Mixin 聚合加载器
     */
    private static void guardPlugin(String config, String json,
                                    com.newfogl.loader.approval.MixinConfig parsed,
                                    ClassLoader mixinLoader) {
        if (parsed.plugin == null || parsed.plugin.isEmpty()) {
            return;
        }
        Object instance;
        try {
            Class<?> pluginClass = Class.forName(parsed.plugin, true, mixinLoader);
            instance = pluginClass.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            // 插件类都建不出来：Mixin 自己会打 companion plugin 错误并继续，不替换
            System.out.println(PREFIX + "提示: 插件 " + parsed.plugin + " 无法实例化（"
                    + t + "），该配置不套守卫: " + config);
            return;
        }
        if (!(instance instanceof org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin)) {
            System.out.println(PREFIX + "提示: " + parsed.plugin
                    + " 不是 IMixinConfigPlugin，该配置不套守卫: " + config);
            return;
        }
        if (!com.newfogl.loader.mixin.PluginGuard.register(parsed.packageName,
                (org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin) instance)) {
            System.out.println(PREFIX + "提示: 混入包 " + parsed.packageName
                    + " 已被别的配置占用，该配置不套守卫: " + config);
            return;
        }
        String rewritten = json.replaceAll(
                "(\"plugin\"\\s*:\\s*\")[^\"]+(\")",
                "$1" + com.newfogl.loader.mixin.PluginGuard.class.getName().replace("$", "\\$")
                        + "$2");
        com.newfogl.loader.mixin.NewFogMixinService.putOverlay(config,
                rewritten.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * 检查混入类是否在"类初始化路径"上引用 Forge 运行时
     *
     * 说明：
     *   · 只有 {@code <clinit>} 与构造器会在 PREPARE 阶段被执行，
     *     它们里面碰 FML 才会抛 NPE 并击穿配置选择
     *   · 方法体里的 Forge 引用不算：那些注入方法要到真正织入时才跑，
     *     现在拦掉会误伤本来能用的配置（Fabric API 的 screen 混入就是这种）
     *
     * @param bytes 混入类字节
     * @return 命中的内部名；没有命中返回 null
     */
    private static String forgeRuntimeReference(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        final String[] hit = new String[1];
        try {
            org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(bytes);
            reader.accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name,
                                                                   String descriptor,
                                                                   String signature,
                                                                   String[] exceptions) {
                    if (!"<clinit>".equals(name) && !"<init>".equals(name)) {
                        return null;
                    }
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        private void check(String internalName) {
                            if (hit[0] == null && isForgeRuntimeClass(internalName)) {
                                hit[0] = internalName;
                            }
                        }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            check(type);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String field,
                                                   String fieldDescriptor) {
                            check(owner);
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method,
                                                    String methodDescriptor, boolean itf) {
                            check(owner);
                        }
                    };
                }
            }, org.objectweb.asm.ClassReader.SKIP_DEBUG
                    | org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            // 读不懂字节时不拦：宁可交给 Mixin 自己报错，也不要误判
            return null;
        }
        return hit[0];
    }

    /**
     * 是否是 Forge 运行时里"没有就 NPE"的入口类
     *
     * @param internalName 内部名
     * @return 是返回 true
     */
    private static boolean isForgeRuntimeClass(String internalName) {
        if (internalName == null) {
            return false;
        }
        return internalName.startsWith("net/minecraftforge/fml/loading/")
                || internalName.startsWith("net/minecraftforge/fml/javafmlmod/")
                || internalName.startsWith("net/minecraftforge/eventbus/")
                || internalName.startsWith("net/minecraftforge/fml/ModLoadingContext")
                || internalName.startsWith("net/minecraftforge/fml/ModList");
    }

    /**
     * 读一份 refmap 里的类名对照
     *
     * 文档依据：11 号文档 3.5 节（refmap 的文本改写）
     *
     * 说明：
     *   · 只收"键和值都是类名"的条目，成员条目（值形如 Lowner;name(desc)）与
     *     本方法无关，预校验只看类能否解析
     *   · refmap 缺失或读不懂不阻断：按原样校验，最坏结果和以前一样
     *
     * @param refmap      配置里声明的 refmap 路径，可为空
     * @param mixinLoader Mixin 聚合加载器
     * @return 目标类内部名 → 运行期类内部名；没有 refmap 时为空 Map
     */
    private static Map<String, String> readRefmapClasses(String refmap, ClassLoader mixinLoader) {
        if (refmap == null || refmap.isEmpty()) {
            return Map.of();
        }
        try (java.io.InputStream in = mixinLoader.getResourceAsStream(refmap)) {
            if (in == null) {
                System.out.println(PREFIX + "警告: 配置声明的 refmap 读不到，目标按原样校验: " + refmap);
                return Map.of();
            }
            Map<String, Object> root = com.newfogl.loader.util.Json.asObject(
                    com.newfogl.loader.util.Json.parse(
                            new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
            Map<String, Object> mappings = com.newfogl.loader.util.Json.object(root, "mappings");
            Map<String, String> result = new LinkedHashMap<>();
            for (Object section : mappings.values()) {
                for (Map.Entry<String, Object> entry
                        : com.newfogl.loader.util.Json.asObject(section).entrySet()) {
                    if (!(entry.getValue() instanceof String)) {
                        continue;
                    }
                    String key = entry.getKey();
                    String value = (String) entry.getValue();
                    if (isInternalClassName(key) && isInternalClassName(value)) {
                        result.put(key, value);
                    }
                }
            }
            return result;
        } catch (IOException | RuntimeException e) {
            System.out.println(PREFIX + "警告: refmap 解析失败，目标按原样校验: " + refmap + "，" + e);
            return Map.of();
        }
    }

    /**
     * 判断文本是不是一个内部类名
     *
     * 成员条目的值形如 Lowner;name(desc)，带分号或括号，直接排除。
     *
     * @param text 文本
     * @return 是内部类名返回 true
     */
    private static boolean isInternalClassName(String text) {
        return text != null && !text.isEmpty()
                && text.indexOf('/') >= 0
                && text.indexOf(';') < 0 && text.indexOf('(') < 0
                && !text.contains(":");
    }

    /**
     * 从房间环境读一个类的原始字节
     *
     * @param environment  房间环境
     * @param internalName 类内部名
     * @return 字节；没有返回 null
     */
    private static byte[] readRoomClassBytes(ClassLoader environment, String internalName) {
        if (environment == null || internalName == null || internalName.isEmpty()) {
            return null;
        }
        try (java.io.InputStream in = environment.getResourceAsStream(
                internalName + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Mixin 专用的聚合类加载器
     *
     * 父是共享父（原版类），自己从各房间读混入类字节并定义。
     * 这样 Mixin 用 loadClass 找混入类时也能成功，不依赖房间上下文。
     */
    private static final class MixinClassLoader extends ClassLoader {

        private final List<ClassLoader> sources;
        /** Fabric 房间；net.fabricmc.* 必须优先从这里取，避免拿到 Forge 房间的旧版库 */
        private final ClassLoader fabricSource;

        MixinClassLoader(ClassLoader parent, List<ClassLoader> sources) {
            this(parent, sources, null);
        }

        MixinClassLoader(ClassLoader parent, List<ClassLoader> sources,
                         ClassLoader fabricSource) {
            super(parent);
            this.sources = new ArrayList<>(sources);
            this.fabricSource = fabricSource;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // 父优先会先落到共享父，而共享父的非原版回退按房间顺序取，
            // 拿到的是 Forge 房间里的旧 fabric-loader（没有 setLauncher）。
            // Fabric 命名空间必须先问 Fabric 房间，保证插件看到的加载器
            // 与引导模组自身是同一份类
            if (fabricSource != null && isFabricNamespace(name)) {
                try {
                    return fabricSource.loadClass(name);
                } catch (ClassNotFoundException ignored) {
                    // Fabric 房间没有，交给正常父链
                }
            }
            return super.loadClass(name, resolve);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            // 先让房间自己定义：类身份必须和模组代码看到的完全一致。
            // 这里如果自己 defineClass，会和房间里的同名类变成两个 Class，
            // ServiceLoader 加载的提供者就会"不是接口的子类型"（happy_ghasts 就是这样炸的）
            if (fabricSource != null && isFabricNamespace(name)) {
                try {
                    return fabricSource.loadClass(name);
                } catch (ClassNotFoundException ignored) {
                    // 落到下面的房间顺序
                }
            }
            for (ClassLoader candidate : sources) {
                try {
                    return candidate.loadClass(name);
                } catch (ClassNotFoundException ignored) {
                    // 换下一个房间
                }
            }
            throw new ClassNotFoundException(name);
        }

        @Override
        protected URL findResource(String name) {
            // Mixin 读 *.mixins.json 走的就是这里；不委托给房间，
            // 配置会被判为 invalid or could not be read
            if (fabricSource != null && isFabricNamespace(name)) {
                URL preferred = fabricSource.getResource(name);
                if (preferred != null) {
                    return preferred;
                }
            }
            for (ClassLoader source : sources) {
                URL candidate = source.getResource(name);
                if (candidate != null) {
                    return candidate;
                }
            }
            return null;
        }

        /**
         * 汇总各房间的同名资源
         *
         * ServiceLoader 走的是 getResources（复数），默认实现只会查父链，
         * 模组 jar 里的 META-INF/services 完全看不见。Mixin 插件、
         * CustomSkinLoader 的规则提供者都靠它加载，索引为空会让插件直接失败。
         *
         * @param name 资源名
         * @return 去重后的资源枚举
         */
        @Override
        protected java.util.Enumeration<URL> findResources(String name) throws IOException {
            List<URL> result = new ArrayList<>();
            if (fabricSource != null && isFabricNamespace(name)) {
                collectResources(fabricSource, name, result);
            }
            for (ClassLoader source : sources) {
                collectResources(source, name, result);
            }
            return java.util.Collections.enumeration(result);
        }

        /**
         * 把一个房间的同名资源去重后追加到结果
         *
         * @param source 房间加载器
         * @param name   资源名
         * @param result 结果列表
         * @throws IOException 读取失败
         */
        private static void collectResources(ClassLoader source, String name,
                                             List<URL> result) throws IOException {
            java.util.Enumeration<URL> urls = source.getResources(name);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                if (!result.contains(url)) {
                    result.add(url);
                }
            }
        }

        /**
         * 是否 Fabric 命名空间的类或资源
         *
         * @param name 类名或资源名
         * @return 是返回 true
         */
        private static boolean isFabricNamespace(String name) {
            return name.startsWith("net.fabricmc.");
        }
    }

    /**
     * 已载入的 intermediary 映射表
     *
     * B2/B3 阶段的环境类加载器会用它做重映射；为空表示当前环境没有映射数据
     */
    /**
     * 在模组入口前完成原版 Bootstrap
     *
     * 官方 Fabric 的 KnotClient 也是先 Bootstrap.bootStrap() 再调用 main 入口。
     * 不先做这一步，fabric-registry-sync 这类入口会碰 BuiltInRegistries 并抛
     * "Not bootstrapped"。Main.main 内部再次调用 bootstrap 是幂等的。
     *
     * @param loader 共享父，原版类由它定义
     */
    private static void bootstrapVanilla(ClassLoader loader) {
        try {
            // 官方 Main.main 的顺序是"先确定版本，再 Bootstrap"。
            // 少了 tryDetectVersion，DataFixers 初始化会抛 "Game version not set"，
            // 所有注册表类都会连带初始化失败
            Class<?> sharedConstants = Class.forName(
                    "net.minecraft.SharedConstants", true, loader);
            Method tryDetectVersion = findMethod(sharedConstants,
                    "net/minecraft/SharedConstants", "tryDetectVersion", "()V");
            if (tryDetectVersion == null) {
                throw new IllegalStateException(
                        "找不到 SharedConstants.tryDetectVersion，无法在模组入口前完成原版引导");
            }
            tryDetectVersion.invoke(null);
            System.out.println(PREFIX + "原版版本信息已确定（"
                    + sharedConstants.getName() + "）");

            Class<?> bootstrap = Class.forName(
                    "net.minecraft.server.Bootstrap", true, loader);

            String srgName = null;
            if (mappings != null && srgMappings != null) {
                srgName = IntermediaryToOfficialMappings.of(mappings, srgMappings)
                        .srgMethodOfOfficial("net/minecraft/server/Bootstrap",
                                "bootStrap", "()V");
            }

            Method method = null;
            if (srgName != null) {
                try {
                    method = bootstrap.getDeclaredMethod(srgName);
                } catch (NoSuchMethodException ignored) {
                    // 映射可用但名字对不上，继续尝试官方名
                }
            }
            if (method == null) {
                try {
                    method = bootstrap.getDeclaredMethod("bootStrap");
                } catch (NoSuchMethodException e) {
                    throw new IllegalStateException(
                            "找不到原版 Bootstrap.bootStrap 方法，无法在模组入口前完成原版引导");
                }
            }

            method.setAccessible(true);
            method.invoke(null);
            System.out.println(PREFIX + "原版 Bootstrap 已完成（"
                    + (srgName == null ? "bootStrap" : srgName)
                    + "），模组入口可访问注册表");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("原版 Bootstrap 引导失败", e);
        }
    }

    /** Fabric 加载器版本；来自运行时清单，避免写死在代码里 */
    private static String fabricLoaderVersion;

    private static IntermediaryMappings mappings;

    /**
     * 已载入的 Mojang 官方名 + SRG 映射表
     *
     * B5 阶段：Forge / NeoForge 房间用它把模组的官方类名与 SRG 成员名翻成混淆名。
     * 为空表示没装 Forge / NeoForge，或安装产物里缺映射数据
     */
    private static MojangSrgMappings srgMappings;

    /**
     * Fabric 加载器版本
     *
     * @return 清单里的版本；清单缺失时用内置默认
     */
    private static String fabricLoaderVersion() {
        return fabricLoaderVersion == null || fabricLoaderVersion.isEmpty()
                ? "0.20.1" : fabricLoaderVersion;
    }

    /**
     * 载入 intermediary 映射表，顺带把 intermediary 与 SRG 两张表一起填好
     *
     * 说明：
     *   · 映射表来自 Fabric 安装产物里的 libraries\net\fabricmc\intermediary\*
     *   · 找不到只打一行日志，不阻断启动：重映射是 B 路线的增强，不是启动前提
     *   · SRG 表由同一个提供者产出（provider.load 的 srg 半边），
     *     没有第二条载入路径
     *
     * @param librariesDir libraries 目录，可为空
     */
    private static void prepareMappings(Path librariesDir) {
        if (librariesDir == null) {
            System.out.println(PREFIX + "计划里没有 libraries 目录，跳过映射表加载");
            return;
        }

        Path root = librariesDir.resolve("net").resolve("fabricmc").resolve("intermediary");
        if (!Files.isDirectory(root)) {
            System.out.println(PREFIX + "没有 intermediary 映射表，重映射暂不可用（未装 Fabric 时会这样）");
            return;
        }

        Path jar = null;
        try (Stream<Path> stream = Files.walk(root, 3)) {
            jar = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            System.out.println(PREFIX + "查找映射表失败: " + e.getMessage());
            return;
        }

        if (jar == null) {
            System.out.println(PREFIX + "intermediary 目录里没有 jar，重映射暂不可用");
            return;
        }

        try {
            long startedAt = System.nanoTime();
            // 只依赖 IMappingProvider：1.20.x 拿 SRG，未来换 Mojmap 只换提供者
            RuntimeCatalog catalog = RuntimeCatalog.load(librariesDir.getParent());
            IMappingProvider provider = MappingProviders.forGame(catalog.gameVersion());
            fabricLoaderVersion = catalog.fabricVersion();
            IMappingProvider.LoadedMappings loaded = provider.load(librariesDir, jar);
            mappings = loaded.intermediary;
            srgMappings = loaded.srg;
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println(PREFIX + "映射链已载入（" + provider.id() + "）: "
                    + loaded.summary() + "，耗时 " + millis + " ms（" + jar.getFileName() + "）");
        } catch (IOException | RuntimeException e) {
            // 映射表存在却解析失败，说明解析器或产物有缺口（L4）
            throw new IllegalStateException("映射链载入失败（" + jar.getFileName() + "）", e);
        }
    }

    /**
     * 取某个房间要用的名字翻译表
     *
     * @param loaderKey 房间键：forge / neoforge / fabric / newfog
     * @return 翻译表；该房间暂不做重映射时返回 null
     */
    private static NameMapper mapperFor(String remap) {
        // 计划里写明每个房间用哪种映射，这里只做种类到实现的映射，
        // 不猜房间键：换一家加载器、加一种映射都不用改这里
        if ("intermediary".equalsIgnoreCase(remap)) {
            return mappings;
        }
        if ("mojang_srg".equalsIgnoreCase(remap)) {
            return srgMappings;
        }
        return null;
    }

    /**
     * 取当前已载入的映射表
     *
     * @return 映射表；没载入时返回 null
     */
    static IntermediaryMappings mappings() {
        return mappings;
    }

    /**
     * 动态报告的落地路径：与沙盒计划放同一目录
     *
     * @param planFile 计划文件路径，可为空
     * @return 报告路径；没有计划文件时返回 null（只打摘要）
     */
    private static Path loadOrderFile(String planFile) {
        if (planFile == null || planFile.isEmpty()) {
            return null;
        }
        Path dir = Path.of(planFile).getParent();
        return dir == null ? null : dir.resolve(LoadOrderRecorder.FILE_NAME);
    }

    /**
     * 读取加载器侧写好的沙盒计划
     *
     * 计划文件约定见 launcher/SandboxPlanWriter：sharedLibs 加 rooms，
     * 每个房间给出 libs 与 mods 的绝对路径。
     * 文件缺失或解析失败时返回空计划，由调用方退回按目录扫描。
     *
     * @param planFile 计划文件路径，可为空
     * @return 计划；读不到时为空计划
     */
    private static Plan readPlan(String planFile) {
        if (planFile == null || planFile.isEmpty()) {
            return new Plan(null, List.of(), List.of());
        }

        Path file = Path.of(planFile);
        if (!Files.isRegularFile(file)) {
            // 拉起方明确传了计划路径却读不到，属于我们自己的缺口（L4）
            throw new IllegalStateException("沙盒计划不存在: " + planFile);
        }

        try {
            Map<String, Object> root = Json.parseObject(file);
            List<Path> sharedLibs = readPaths(Json.array(root, "sharedLibs"));

            // libraries 目录：后面几阶段要在这里找 intermediary 映射表与 ASM
            String librariesText = Json.string(root, "librariesDir", "");
            Path librariesDir = librariesText.isEmpty() ? null : Path.of(librariesText);

            List<Room> rooms = new ArrayList<>();
            // M07-002 修复：主链路与宿主路径同一口径——房间键重复时跳过
            // 重复项。多 fabric 房间会触发官方 FabricLoaderImpl 进程单例
            // 的二次 load/freeze，静态转接缓存也会绑到首房间，去重是最低成本防线
            java.util.Set<String> seenKeys = new java.util.HashSet<>();
            for (Object item : Json.array(root, "rooms")) {
                Map<String, Object> node = Json.asObject(item);
                if (node.isEmpty()) {
                    continue;
                }

                String key = Json.string(node, "loader", "newfog");
                if (!seenKeys.add(key.toLowerCase(Locale.ROOT))) {
                    System.out.println(PREFIX + "计划里房间键重复，跳过重复项: " + key);
                    continue;
                }
                String name = Json.string(node, "classLoaderName", "");
                if (name.isEmpty()) {
                    name = sandboxName(key);
                }

                List<Path> libs = readPaths(Json.array(node, "libs"));
                List<Path> mods = readPaths(Json.array(node, "mods"));
                if (libs.isEmpty() && mods.isEmpty()) {
                    continue;
                }
                rooms.add(new Room(key, name, libs, mods,
                        Json.string(node, "remap", "none"),
                        Json.bool(node, "hostOwned", false)));
            }

            // 审批单：存在才启用运行期审批，缺失时保持旧行为
            String approvalText = Json.string(root, "approvalPlan", "");
            Path approvalPlan = approvalText.isEmpty() ? null : Path.of(approvalText);

            System.out.println(PREFIX + "读取沙盒计划 " + file.getFileName()
                    + "：房间 " + rooms.size() + " 个");
            String gameVersion = Json.string(root, "gameVersion", "");
            String mappingsText = Json.string(root, "fabricMappings", "");
            Path fabricMappings = mappingsText.isEmpty() ? null : Path.of(mappingsText);
            Set<String> sharedWhitelist = readStrings(Json.array(root, "sharedWhitelist"));
            return new Plan(librariesDir, sharedLibs, approvalPlan, rooms,
                    gameVersion.isEmpty() ? null : gameVersion, fabricMappings,
                    sharedWhitelist);

        } catch (IOException | RuntimeException e) {
            // 计划由我们自己写出，解析失败说明读写两侧有缺口（L4）
            throw new IllegalStateException("读取沙盒计划失败: " + planFile, e);
        }
    }

    /**
     * JSON 字符串数组转字符串集合
     *
     * 与 readPaths 的区别：不做文件存在性过滤，白名单是一个纯名字表
     *
     * @param array JSON 数组
     * @return 字符串集合
     */
    private static Set<String> readStrings(List<Object> array) {
        Set<String> result = new LinkedHashSet<>();
        if (array == null) {
            return result;
        }
        for (Object item : array) {
            if (item instanceof String && !((String) item).isEmpty()) {
                result.add((String) item);
            }
        }
        return result;
    }

    /**
     * JSON 数组转路径列表
     *
     * 只保留真实存在的文件：模组被删掉后旧计划里还留着路径，
     * 直接进类路径会得到一个指向空气的 URL
     *
     * @param array JSON 数组
     * @return 路径列表
     */
    private static List<Path> readPaths(List<Object> array) {
        List<Path> result = new ArrayList<>();
        for (Object item : array) {
            if (!(item instanceof String)) {
                continue;
            }
            String text = (String) item;
            if (text.isEmpty()) {
                continue;
            }
            Path path = Path.of(text);
            if (Files.isRegularFile(path)) {
                result.add(path);
            }
        }
        return result;
    }

    /**
     * 计划文件缺失时的兜底：按部署区子目录自己划房间
     *
     * @param modsDir 部署区根目录
     * @return 计划；没有模组时为空计划
     */
    private static Plan planFromDirs(String modsDir) {
        List<Room> rooms = new ArrayList<>();
        for (Map.Entry<String, List<Path>> entry : collectSandboxes(modsDir).entrySet()) {
            rooms.add(new Room(entry.getKey(), sandboxName(entry.getKey()),
                    List.of(), entry.getValue()));
        }
        return new Plan(null, List.of(), rooms);
    }

    /**
     * 这个房间是否用官方 fabric-loader
     *
     * 官方加载器只负责 Fabric；Forge / NeoForge 的官方宿主是 ModLauncher + FML，
     * 还没接，仍走 NewFog 自己的发现与入口调用。
     *
     * @param room 房间
     * @return Fabric 房间返回 true
     */
    private static boolean isOfficialFabric(Room room) {
        return room != null && "fabric".equalsIgnoreCase(room.key);
    }

    /**
     * 找到 Forge 房间（若有）
     *
     * @param rooms 房间列表
     * @return Forge 房间；没有返回 null
     */
    private static Room forgeRoomOf(List<Room> rooms) {
        for (Room room : rooms) {
            if ("forge".equalsIgnoreCase(room.key)) {
                return room;
            }
        }
        return null;
    }

    /**
     * 交给官方 ModLauncher 转接层的参数
     *
     * 键名与 newfogl.forgeroom.ForgeRoomLoader 的常量一致；
     * 这里刻意用字面量，避免系统类加载器链接到带 forge 依赖的类。
     *
     * @param room      Forge 房间
     * @param baseJars  共享层（含官方补丁基座，其中的基座 jar 作原版加入 GAME 层）
     * @param gameArgs  游戏参数
     * @param modulePath 官方核心 jar 的模块路径（Windows 分隔符），来自启动器；
     *                   官方加载器与启动插件全部由这条模块路径提供，
     *                   进程 -cp 里没有它们（11 号文档 5.1.1 节），
     *                   M08-006 的死形参 supportJars 已删除
     * @return 参数表
     */
    private static Map<String, Object> officialForgeParams(Room room,
                                                           List<Path> baseJars,
                                                           List<String> gameArgs,
                                                           Path librariesDir,
                                                           String modulePath,
                                                           String gameVersion) {
        Map<String, Object> params = new LinkedHashMap<>();
        // M08-005 修复：forgeVersion 不再写死。版本 json 是运行时版本的唯一入口
        // （RuntimeCatalog 契约），librariesDir 的上层就是 .minecraft 根，与
        // prepareMappings 里读 catalog 用的是同一个位置
        Path mcDir = librariesDir == null ? null : librariesDir.getParent();
        RuntimeCatalog catalog = RuntimeCatalog.load(mcDir);
        String forgeVersion = catalog.forgeVersion();
        params.put("forgeVersion", forgeVersion);
        // M07-009 修复：mcVersion 由计划 gameVersion 注入，缺省回退 1.20.1
        String mcVersion = gameVersion == null || gameVersion.isEmpty()
                ? "1.20.1" : gameVersion;
        params.put("mcVersion", mcVersion);
        params.put("modulePath", modulePath == null ? "" : modulePath);
        params.put("vanillaJar", baseJars.isEmpty()
                ? "" : baseJars.get(0).toAbsolutePath().normalize().toString());
        params.put("modsDir", officialForgeModsDir(room).toString());
        params.put("gameDir", findGameDir(room));
        params.put("librariesDir", librariesDir == null
                ? null : librariesDir.toAbsolutePath().normalize().toString());
        // FML 的 arguments 注册了必填的 forgeVersion / mcVersion / mcpVersion，
        // 启动目标必须是 forgeclient；这里保证它们都在参数里。
        // M08-005：mcpVersion 不在这里写死 —— ForgeRoomLoader 从已装
        // libraries/de/oceanlabs/mcp/mcp_config 目录推导并补进参数，
        // 与它写入官方坐标用的是同一个值；这里给硬编码会让两边脱钩
        List<String> fmlArgs = new ArrayList<>(gameArgs);
        fmlArgs.add("--launchTarget=forgeclient");
        fmlArgs.add("--forgeVersion=" + forgeVersion);
        fmlArgs.add("--mcVersion=" + mcVersion);
        params.put("args", fmlArgs.toArray(new String[0]));
        return params;
    }

    /**
     * 计划里的游戏版本（M07-009）
     *
     * 沙盒计划 gameVersion 字段读出后贯穿到合成 minecraft 容器与
     * 官方 Forge / Fabric 房间参数；计划未写时回退内置默认 1.20.1
     *
     * @param plan 沙盒计划
     * @return 游戏版本字符串，非空
     */
    private static String planGameVersion(Plan plan) {
        if (plan != null && plan.gameVersion != null && !plan.gameVersion.isEmpty()) {
            return plan.gameVersion;
        }
        return "1.20.1";
    }

    /**
     * 官方 ModLauncher 只从一个模组目录发现模组
     *
     * 与 Fabric 一致：所有模组必须落在同一目录，否则官方会漏读。
     *
     * @param room Forge 房间
     * @return 模组目录
     */
    private static Path officialForgeModsDir(Room room) {
        Path dir = null;
        for (Path mod : room.mods) {
            Path parent = mod.toAbsolutePath().normalize().getParent();
            if (parent == null) {
                throw new IllegalStateException("Forge 模组路径没有父目录: " + mod);
            }
            if (dir == null) {
                dir = parent;
            } else if (!dir.equals(parent)) {
                throw new IllegalStateException("Forge 模组分散在多个目录（"
                        + dir + " / " + parent + "），官方加载器只扫一个目录");
            }
        }
        if (dir == null) {
            throw new IllegalStateException("Forge 房间没有模组，无法交给官方加载器");
        }
        return dir;
    }

    /**
     * 找游戏目录：优先取 room 模组目录的上级若干层
     */
    private static String findGameDir(Room room) {
        for (Path mod : room.mods) {
            Path p = mod.toAbsolutePath().normalize().getParent();
            if (p == null) {
                continue;
            }
            // 模组目录通常是 <gameDir>/mods/<...>/mods 或 <gameDir>/mods
            Path candidate = p.getParent() != null ? p.getParent() : p;
            return candidate.toString();
        }
        return System.getProperty("user.dir");
    }


    /**
     * 官方加载器只从"一个模组目录"发现模组
     *
     * 计划里的模组必须都落在同一个目录下；分散部署时官方会漏读，
     * 这属于部署侧接线问题（L4），直接失败而不是静默少加载。
     *
     * @param room Fabric 房间
     * @return 模组目录
     */
    private static Path officialFabricModsDir(Room room) {
        Path dir = null;
        for (Path mod : room.mods) {
            Path parent = mod.toAbsolutePath().normalize().getParent();
            if (parent == null) {
                throw new IllegalStateException("Fabric 模组路径没有父目录: " + mod);
            }
            if (dir == null) {
                dir = parent;
            } else if (!dir.equals(parent)) {
                throw new IllegalStateException("Fabric 模组分散在多个目录（"
                        + dir + " / " + parent + "），官方加载器只扫一个目录");
            }
        }
        if (dir == null) {
            throw new IllegalStateException("Fabric 房间没有模组，无法交给官方加载器");
        }
        return dir;
    }

    /**
     * 交给官方加载器转接层的参数
     *
     * 键名与 newfogl.fabricroom.FabricRoomLoader 的常量一致；
     * 这里刻意用字面量，避免系统类加载器链接到带 fabric-loader 依赖的类。
     *
     * @param plan      沙盒计划
     * @param room      Fabric 房间
     * @param modsDir   模组目录
     * @param gameDir   游戏目录
     * @param gameArgs  游戏参数
     * @return 参数表
     */
    private static Map<String, Object> officialFabricParams(Room room, Path modsDir,
                                                            Path mappings, Path gameDir,
                                                            List<String> gameArgs,
                                                            String gameVersion) {
        List<String> libs = new ArrayList<>();
        for (Path lib : room.libs) {
            libs.add(lib.toAbsolutePath().normalize().toString());
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("gameDir", gameDir.toString());
        params.put("modsDir", modsDir.toString());
        params.put("libs", libs);
        params.put("mappingPath", mappings == null ? null : mappings.toString());
        params.put("args", gameArgs.toArray(new String[0]));
        params.put("entrypoint", MAIN_CLASS);
        // M07-009 修复：gameVersion 由计划注入，缺省回退 1.20.1
        params.put("gameVersion", gameVersion == null || gameVersion.isEmpty()
                ? "1.20.1" : gameVersion);
        return params;
    }

    /**
     * 运行期映射文件：官方加载器查名字要用
     *
     * 计划里给了就用计划的；否则用已载入的两张表现场生成一份放在计划文件旁边。
     * 任一张表缺失时返回 null，官方会打印 "Mappings not present!"，不影响加载。
     *
     * @param plan     沙盒计划
     * @param planFile 计划文件路径，可为空
     * @return 映射文件路径；不可用时返回 null
     */
    private static Path runtimeMappingsFile(Plan plan, String planFile) {
        if (plan.fabricMappings != null) {
            return plan.fabricMappings;
        }
        if (mappings == null || srgMappings == null || planFile == null) {
            return null;
        }
        Path dir = Path.of(planFile).toAbsolutePath().getParent();
        if (dir == null) {
            return null;
        }
        try {
            return RuntimeMappingFile.writeIfMissing(mappings, srgMappings, dir);
        } catch (IOException e) {
            throw new IllegalStateException("运行期映射文件生成失败: " + dir, e);
        }
    }

    /**
     * 从游戏参数里取 --gameDir
     *
     * @param gameArgs 游戏参数
     * @return 游戏根目录；参数缺失时返回当前工作目录
     */
    private static Path gameDirOf(List<String> gameArgs) {
        for (int i = 0; i + 1 < gameArgs.size(); i++) {
            if ("--gameDir".equals(gameArgs.get(i))) {
                return Path.of(gameArgs.get(i + 1)).toAbsolutePath().normalize();
            }
        }
        // 缺省也不能是相对路径：模组会把 config 拼在它下面
        return Path.of(".").toAbsolutePath().normalize();
    }

    /**
     * 在房间 jar 列表里找模组对应的根文件
     *
     * @param jars    房间 jar
     * @param jarName 发现结果里的 jar 名；内嵌模组形如 外层.jar!/META-INF/jars/x.jar
     * @return 顶层 jar 的绝对路径；找不到返回 null
     */
    private static Path findModRoot(List<Path> jars, String jarName) {
        if (jarName == null || jarName.isEmpty() || jars == null) {
            return null;
        }
        // 内嵌模组的根路径取外层 jar：内嵌条目没有独立文件
        int separator = jarName.indexOf("!/");
        String outer = separator < 0 ? jarName : jarName.substring(0, separator);
        for (Path jar : jars) {
            Path fileName = jar.getFileName();
            if (fileName != null && fileName.toString().equals(outer)) {
                return jar.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    /**
     * 登记合成容器（fabricloader / minecraft / java）
     *
     * 说明：
     *   · 这些不是真实 mod jar，根路径为空，但版本号对模组兼容判断很重要
     *   · 已存在同 id 时跳过，避免覆盖真实模组
     *
     * @param containers 容器列表
     * @param byId       id → 容器
     * @param container  待登记容器，可为 null
     */
    private static void addSyntheticContainer(List<ModContainer> containers,
                                              Map<String, ModContainer> byId,
                                              ModContainer container) {
        if (container == null) {
            return;
        }
        String id = container.getMetadata().getId();
        if (id == null || id.isEmpty() || byId.containsKey(id)) {
            return;
        }
        containers.add(container);
        byId.put(id, container);
    }

    /**
     * 按部署区的加载器子目录收集沙盒
     *
     * 只收集真实存在的子目录，空目录不进链，避免造出空沙盒。
     * 根目录直接放 jar 时（旧版部署区）按单个 newfog 沙盒处理。
     *
     * @param modsDir 部署区根目录
     * @return 加载器子目录名 → jar 路径列表；无模组时返回空 Map
     */
    private static Map<String, List<Path>> collectSandboxes(String modsDir) {
        Map<String, List<Path>> sandboxes = new LinkedHashMap<>();

        if (modsDir == null || modsDir.isEmpty()) {
            return sandboxes;
        }

        Path root = Path.of(modsDir);
        if (!Files.isDirectory(root)) {
            System.out.println(PREFIX + "部署区不存在: " + modsDir);
            return sandboxes;
        }

        for (String loader : SANDBOX_ORDER) {
            Path dir = root.resolve(loader);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            List<Path> jars = listJars(dir);
            if (!jars.isEmpty()) {
                sandboxes.put(loader, jars);
            }
        }

        if (sandboxes.isEmpty()) {
            List<Path> jars = listJars(root);
            if (!jars.isEmpty()) {
                sandboxes.put("newfog", jars);
            }
        }

        return sandboxes;
    }

    /**
     * 列出目录里的模组 jar
     *
     * @param dir 目录
     * @return jar 路径列表；目录读取失败返回空列表
     */
    private static List<Path> listJars(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (Exception e) {
            System.out.println(PREFIX + "读取部署区失败: " + dir + "，" + e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * jar 路径转 URL 数组
     *
     * @param jars jar 路径
     * @return URL 数组
     */
    private static URL[] toUrls(List<Path> jars) {
        List<URL> urls = new ArrayList<>();
        for (Path jar : jars) {
            try {
                urls.add(jar.toUri().toURL());
            } catch (Exception e) {
                System.out.println(PREFIX + "模组路径无效: " + jar);
            }
        }
        return urls.toArray(new URL[0]);
    }

    /**
     * 加载器子目录名 → 沙盒类加载器名
     *
     * 与 SandboxPlanner 的命名保持一致，便于日志对照
     *
     * @param loaderDir 子目录名
     * @return 沙盒名称
     */
    private static String sandboxName(String loaderDir) {
        switch (loaderDir) {
            case "forge":
                return "NewFogSandboxClassLoader-Forge-1";
            case "neoforge":
                return "NewFogSandboxClassLoader-NeoForge-1";
            case "fabric":
                return "NewFogSandboxClassLoader-Fabric-1";
            default:
                return "NewFogSandboxClassLoader-NewFog-1";
        }
    }

    /**
     * 判断异常链是否属于运行环境问题，并给出类别
     *
     * 典型场景：内置精简 JRE 缺模块、JDK 版本过低、标准字符集缺失
     *
     * 注意：
     *   · 只有缺失的类属于 JDK 命名空间时才算环境问题
     *   · 模组缺前置、模组入口类不存在同样是 ClassNotFoundException，
     *     但那是模组问题，不能发 [NEWFOG_ENV]
     *
     * @param throwable 待检查的异常
     * @return 环境问题类别；不属于环境问题时返回 null
     */
    private static String envErrorKind(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof InvocationTargetException) {
                current = current.getCause();
                continue;
            }

            String name = current.getClass().getName();
            if (name.equals("java.lang.UnsupportedClassVersionError")) {
                return "UNSUPPORTED_VERSION";
            }
            if (name.equals("java.lang.module.FindException")) {
                return "MISSING_MODULE";
            }
            if (name.equals("java.nio.charset.UnsupportedCharsetException")) {
                return "BROKEN_CHARSET";
            }
            if (name.equals("java.lang.NoClassDefFoundError")
                    || name.equals("java.lang.ClassNotFoundException")) {
                if (missingJdkClass(current.getMessage())) {
                    return "MISSING_CLASS";
                }
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * 判断缺失的类是否属于 JDK 命名空间
     *
     * @param message 异常消息，可能是 com/foo/Bar 或 com.foo.Bar
     * @return 属于 java / javax / jdk / sun / com.sun 时返回 true
     */
    private static boolean missingJdkClass(String message) {
        if (message == null) return false;

        String text = message.trim();
        if (text.isEmpty()) return false;

        // 类初始化失败通常是模组静态代码抛异常，不能算环境缺失
        if (text.startsWith("Could not initialize class ")) return false;

        // NoClassDefFoundError 可能带前缀，例如 "wrong name: ..."，
        // 这里只取第一个空格之后的内容；取错时宁可漏报，
        // 也不能把模组缺前置误判成运行环境缺失
        int space = text.indexOf(' ');
        if (space >= 0) text = text.substring(space + 1).trim();

        int colon = text.indexOf(':');
        if (colon >= 0) text = text.substring(0, colon).trim();

        text = text.replace('/', '.');

        return text.startsWith("java.")
                || text.startsWith("javax.")
                || text.startsWith("jdk.")
                || text.startsWith("sun.")
                || text.startsWith("com.sun.");
    }

    /**
     * 拼一句可读的缺失描述
     *
     * @param throwable 异常
     * @return "类名: 消息" 形式
     */
    private static String describe(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current.getCause() != null && depth < 8; depth++) {
            current = current.getCause();
        }

        String message = current.getMessage();
        String text = current.getClass().getName();
        if (message != null && !message.isEmpty()) {
            text += ": " + message;
        }
        return text;
    }
}
