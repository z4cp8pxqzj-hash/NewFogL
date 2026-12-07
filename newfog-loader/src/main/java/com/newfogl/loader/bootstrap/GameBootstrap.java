package com.newfogl.loader.bootstrap;

import com.newfogl.loader.approval.ApprovalPlan;
import com.newfogl.loader.approval.ApprovalPlanReader;
import com.newfogl.loader.approval.TransformScanner;
import com.newfogl.loader.bootstrap.mapping.IntermediaryMappings;
import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.MojangSrgMappings;
import com.newfogl.loader.bootstrap.mapping.NameMapper;
import com.newfogl.loader.mixin.MixinEngine;
import com.newfogl.loader.mixin.NewFogMixinService;
import com.newfogl.loader.sandbox.NewFogEnvironmentClassLoader;
import com.newfogl.loader.sandbox.NewFogSharedClassLoader;
import com.newfogl.loader.sandbox.RuntimeApprovalGate;
import com.newfogl.loader.util.Json;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * GameBootstrap - 游戏进程内的引导入口
 *
 * 文档依据：03 号文档 11.2 节（沙盒隔离）、12.3 节（拉起游戏）、04 号文档 13.8 节（环境缺失处理）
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

        Plan(Path librariesDir, List<Path> sharedLibs, List<Room> rooms) {
            this(librariesDir, sharedLibs, null, rooms);
        }

        Plan(Path librariesDir, List<Path> sharedLibs, Path approvalPlan,
             List<Room> rooms) {
            this.librariesDir = librariesDir;
            this.sharedLibs = sharedLibs;
            this.approvalPlan = approvalPlan;
            this.rooms = rooms;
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
        prepareSrgMappings(plan.librariesDir);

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
                    ShimMods.container("fabricloader", "0.20.1",
                            "Fabric Loader", null));
            addSyntheticContainer(containers, containersById,
                    ShimMods.container("minecraft", "1.20.1",
                            "Minecraft", null));
            addSyntheticContainer(containers, containersById,
                    ShimMods.container("java",
                            System.getProperty("java.version", "17"),
                            "Java", null));

            for (Room room : plan.rooms) {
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

            FabricLoader.getInstance().newfoglRegister(gameDirOf(gameArgs), containers);

            // 共享父只建一个：原版类、共享接口和后续转换后的类都由它定义。
            // 审批单存在时，defineClass 之前多一道校验（文档 3.6 节）
            ApprovalPlan approval = readApprovalPlan(plan.approvalPlan);
            RuntimeApprovalGate gate = approval == null
                    ? null : new RuntimeApprovalGate(approval);
            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "NewFogSharedClassLoader-1", toUrls(plan.sharedLibs),
                    gameLoader, gate);
            gameLoader = shared;

            System.out.println(PREFIX + "共享父已建立，房间 " + plan.rooms.size()
                    + " 个，共享层 jar " + plan.sharedLibs.size() + " 个");
            reportApprovalOnExit(shared);

            // 模组的 main 入口会直接访问注册表（例如 fabric-registry-sync），
            // 官方 Fabric 也是在原版 Bootstrap 之后才调用 main 入口。
            // 必须先完成原版引导，再实例化模组；Main.main 里的 bootstrap 是幂等的
            if (!plan.sharedLibs.isEmpty()) {
                bootstrapVanilla(shared);
            }

            List<NewFogEnvironmentClassLoader> environments = new ArrayList<>();
            for (Room room : plan.rooms) {
                // 每家一个环境，parent 都是共享父，彼此不可见；
                // 名字空间各用各的：Fabric 房间走 pretransform 后的 SRG，
                // Forge / NeoForge 的 Mojang + SRG 映射在 B5 阶段接
                NewFogEnvironmentClassLoader environment =
                        new NewFogEnvironmentClassLoader(
                                room.name, toUrls(room.classpath()), shared,
                                mapperFor(room.remap));
                environments.add(environment);

                System.out.println(PREFIX + "沙盒 " + room.name
                        + " 装载 " + room.mods.size() + " 个模组、"
                        + room.libs.size() + " 个加载器库");
            }

            // 入口点登记：容器与房间类加载器都就绪后、任何入口实例化之前完成。
            // 模组或 Fabric API 调 getEntrypointContainers 时返回的就是这一批
            for (int i = 0; i < plan.rooms.size(); i++) {
                NewFogEnvironmentClassLoader environment = environments.get(i);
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

            // 所有房间的配置一次性登记到同一个引擎，再开始初始化模组；
            // 原版类只由共享父定义，织入点也在共享父
            prepareMixins(plan, approval, shared, environments);

            for (int i = 0; i < plan.rooms.size(); i++) {
                Room room = plan.rooms.get(i);
                NewFogEnvironmentClassLoader environment = environments.get(i);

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
     *   · 命中后在游戏主线程调用 Minecraft.stop()，让存档与资源正常收尾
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
     * 在游戏主线程请求安全停机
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
     *     主线程随后要交给宿主，动了会干扰它的类加载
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
        prepareSrgMappings(plan.librariesDir);

        // 父加载器用系统类加载器：宿主进程的原版类与加载器库都在系统类路径上
        NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                "NewFogSharedClassLoader-Host-1",
                toUrls(plan.sharedLibs),
                ClassLoader.getSystemClassLoader());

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
                            mapperFor(room.remap));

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
            attached++;
        }

        if (attached == 0) {
            return false;
        }

        recorder.write(loadOrderFile(planFile.toString()));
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

    /** Mixin 引擎是进程级单例，只能绑定一个房间的类加载器 */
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
                                      List<NewFogEnvironmentClassLoader> environments) {
        Set<String> allTargets = new HashSet<>();
        List<String> allConfigs = new ArrayList<>();
        StringBuilder detail = new StringBuilder();

        for (int i = 0; i < plan.rooms.size(); i++) {
            Room room = plan.rooms.get(i);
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

            List<String> configs = TransformScanner.collectConfigNames(room.mods);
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
        }

        if (allTargets.isEmpty()) {
            return;
        }

        MixinClassLoader mixinLoader = new MixinClassLoader(
                shared, new ArrayList<>(environments));
        NewFogMixinService.ByteSource source = name -> {
            byte[] bytes = shared.bytesOf(name);
            if (bytes != null) {
                return bytes;
            }
            for (ClassLoader environment : environments) {
                byte[] candidate = readRoomClassBytes(environment, name);
                if (candidate != null) {
                    return candidate;
                }
            }
            return null;
        };

        // 引擎只初始化一次，绑定共享父；所有房间的配置在模组初始化前登记完
        MixinEngine.initialize(mixinLoader, source, allTargets);
        for (String config : allConfigs) {
            MixinEngine.addConfiguration(config);
        }

        mixinReady = true;
        mixinRoom = "all";
        System.out.println(PREFIX + "[Weave] " + detail);
        System.out.println(PREFIX + "[Weave] 合计目标 " + allTargets.size()
                + " 个，配置 " + allConfigs.size() + " 份");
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

        MixinClassLoader(ClassLoader parent, List<ClassLoader> sources) {
            super(parent);
            this.sources = new ArrayList<>(sources);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            String path = name.replace('.', '/') + ".class";
            for (ClassLoader source : sources) {
                try (java.io.InputStream in = source.getResourceAsStream(path)) {
                    if (in == null) {
                        continue;
                    }
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException ignored) {
                    // 换下一个来源
                }
            }
            throw new ClassNotFoundException(name);
        }

        @Override
        protected URL findResource(String name) {
            // Mixin 读 *.mixins.json 走的就是这里；不委托给房间，
            // 配置会被判为 invalid or could not be read
            for (ClassLoader source : sources) {
                URL candidate = source.getResource(name);
                if (candidate != null) {
                    return candidate;
                }
            }
            return null;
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

    private static IntermediaryMappings mappings;

    /**
     * 已载入的 Mojang 官方名 + SRG 映射表
     *
     * B5 阶段：Forge / NeoForge 房间用它把模组的官方类名与 SRG 成员名翻成混淆名。
     * 为空表示没装 Forge / NeoForge，或安装产物里缺映射数据
     */
    private static MojangSrgMappings srgMappings;

    /**
     * 载入 intermediary 映射表
     *
     * 说明：
     *   · 映射表来自 Fabric 安装产物里的 libraries\net\fabricmc\intermediary\*
     *   · 找不到只打一行日志，不阻断启动：重映射是 B 路线的增强，不是启动前提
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
            mappings = IntermediaryMappings.load(jar);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println(PREFIX + "映射表已载入: 类 " + mappings.classCount()
                    + " / 字段 " + mappings.fieldCount()
                    + " / 方法 " + mappings.methodCount()
                    + "，耗时 " + millis + " ms（" + jar.getFileName() + "）");
        } catch (IOException | RuntimeException e) {
            // 映射表存在却解析失败，说明解析器或产物有缺口（L4）
            throw new IllegalStateException("intermediary 映射表解析失败", e);
        }
    }

    /**
     * 载入 Mojang 官方名 + SRG 映射表
     *
     * 说明：
     *   · 数据来自 Forge / NeoForge 安装产物：
     *     libraries\de\oceanlabs\mcp\mcp_config\* 的 joined.tsrg
     *     libraries\net\minecraft\client\* 的 client-*-mappings.txt
     *   · 找不到只打一行日志，不阻断启动：没装 Forge 时本来就该没有
     *
     * @param librariesDir libraries 目录，可为空
     */
    private static void prepareSrgMappings(Path librariesDir) {
        if (librariesDir == null) {
            System.out.println(PREFIX + "计划里没有 libraries 目录，跳过 SRG 映射表加载");
            return;
        }

        if (!MojangSrgMappings.isAvailable(librariesDir)) {
            // 没装 Forge / NeoForge 时本来就没有这些文件，属于正常缺席
            System.out.println(PREFIX + "没有 SRG 映射数据，跳过（未装 Forge / NeoForge 时会这样）");
            return;
        }

        try {
            long startedAt = System.nanoTime();
            srgMappings = MojangSrgMappings.load(librariesDir);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println(PREFIX + "SRG 映射表已载入: 类 " + srgMappings.classCount()
                    + " / 字段 " + srgMappings.fieldCount()
                    + " / 方法 " + srgMappings.methodCount()
                    + "，耗时 " + millis + " ms");
        } catch (IOException | RuntimeException e) {
            // 文件齐全却解析失败，说明解析器或产物有缺口（L4）
            throw new IllegalStateException("SRG 映射表解析失败", e);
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
            for (Object item : Json.array(root, "rooms")) {
                Map<String, Object> node = Json.asObject(item);
                if (node.isEmpty()) {
                    continue;
                }

                String key = Json.string(node, "loader", "newfog");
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
            return new Plan(librariesDir, sharedLibs, approvalPlan, rooms);

        } catch (IOException | RuntimeException e) {
            // 计划由我们自己写出，解析失败说明读写两侧有缺口（L4）
            throw new IllegalStateException("读取沙盒计划失败: " + planFile, e);
        }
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
