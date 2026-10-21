package com.newfogl.loader;

import com.newfogl.loader.deploy.CacheValidator;
import com.newfogl.loader.deploy.DeployManifestWriter;
import com.newfogl.loader.deploy.FingerprintGenerator;
import com.newfogl.loader.deploy.ModDeployer;
import com.newfogl.loader.launcher.GameProcessLauncher;
import com.newfogl.loader.launcher.JvmArgsBuilder;
import com.newfogl.loader.launcher.LaunchPlanWriter;
import com.newfogl.loader.launcher.ScriptGenerator;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.preflight.FatalArbitrationError;
import com.newfogl.loader.preflight.PreFlightChecker;
import com.newfogl.loader.resolver.CycleGroupResolver;
import com.newfogl.loader.resolver.DependencyGraph;
import com.newfogl.loader.resolver.LoaderPrioritySorter;
import com.newfogl.loader.resolver.TarjanSCC;
import com.newfogl.loader.resolver.TopologicalSorter;
import com.newfogl.loader.sandbox.SandboxPlanner;
import com.newfogl.loader.sandbox.SharedLibraryResolver;
import com.newfogl.loader.scanner.MetadataScanner;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Main - 加载器程序入口
 *
 * 阶段进度：
 *   [1] 扫描 mods        ✅
 *   [2] 分配短编号        ✅
 *   [3] 静态预检          ✅
 *   [4] 依赖解析          ✅
 *   [5] 加载器优先级      ✅
 *   [6] 指纹比对          ✅
 *   [7] 部署              ✅
 *   [8] 沙盒规划          ✅
 *   [9] 生成启动脚本      ✅
 *   [10] 拉起游戏         ✅（原版 1.20.1，不含加载器核心）
 */
public class Main {

    // ============ 启动窗口开关 ============
    // 修改下面两行控制下次启动：
    private static final boolean FULLSCREEN = true;        // true = 全屏，false = 窗口
    private static final String LANGUAGE = "zh_cn";        // "zh_cn" / "en_us"，null = 不改

    public static void main(String[] args) {
        // 文档依据：02 接口文档 6.2（统一 UTF-8 无 BOM）
        // Windows 控制台默认按系统代码页解释字节，中文日志会乱码；
        // 固定标准输出与标准错误的编码，保证启动器按 UTF-8 读取时不会出现乱码
        System.setOut(new PrintStream(
                new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(
                new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));

        try {
            if (args.length < 1) {
                System.err.println("用法: java com.newfogl.loader.Main <mods目录>");
                System.exit(6);
            }
            Path modsDir = Path.of(args[0]);

            Path logPath = Path.of("newfog-loader/build/logs/runtime.log");
            NewFogLogger logger = new NewFogLogger(logPath);
            logger.info(LogModule.Launcher, "New Fog Loader v1.0.0 (Java 21)");
            logger.info(LogModule.Launcher, "mods 目录: " + modsDir.toAbsolutePath());

            // 阶段1：扫描
            MetadataScanner scanner = new MetadataScanner(logger);
            List<ModDescriptor> mods = scanner.scan(modsDir);

            logger.info(LogModule.Launcher, "========== 扫描结果 ==========");
            for (ModDescriptor mod : mods) {
                logger.info(LogModule.Launcher,
                        "[" + mod.getLoaderType().name() + "] "
                        + mod.getModId() + " v" + mod.getVersion()
                        + "  (" + mod.getJarFileName() + ")");
            }
            logger.info(LogModule.Launcher, "总计 " + mods.size() + " 个模组");

            // 阶段2：分配短编号
            assignShortIds(mods, logger);

            // 阶段3：静态预检
            Path cacheDir = Path.of("newfog-loader/build/cache");
            PreFlightChecker preFlight = new PreFlightChecker(logger);
            try {
                preFlight.check(mods, cacheDir);
            } catch (FatalArbitrationError e) {
                logger.fatal(LogModule.Launcher, "预检失败，中止启动");
                logger.close();
                System.exit(1);
            }

            // 阶段4：依赖解析
            DependencyGraph graph = buildGraph(mods, logger);
            TopologicalSorter.Result sortResult = TopologicalSorter.sort(graph);

            List<CycleGroupResolver.CycleGroup> cycleGroups = new ArrayList<>();

            if (sortResult.hasCycle()) {
                logger.warn(LogModule.Resolver, "检测到循环依赖");
                TarjanSCC tarjan = new TarjanSCC(graph);
                List<List<String>> cycles = tarjan.findCycleGroups();
                CycleGroupResolver.Result cycleResult = CycleGroupResolver.resolve(cycles);
                cycleGroups = cycleResult.getGroups();
                logger.warn(LogModule.Resolver,
                        "发现 " + cycleGroups.size() + " 个环组");
            } else {
                logger.info(LogModule.Resolver,
                        "拓扑排序完成，共 " + sortResult.getSorted().size() + " 个节点");
            }

            // 阶段5：加载器优先级
            Map<LoaderTag, Integer> counts = LoaderPrioritySorter.countByLoader(mods);
            StringBuilder statLine = new StringBuilder();
            for (Map.Entry<LoaderTag, Integer> entry : counts.entrySet()) {
                if (statLine.length() > 0) statLine.append(", ");
                statLine.append(entry.getKey().name()).append("=").append(entry.getValue());
            }
            logger.info(LogModule.Resolver, "加载器统计: " + statLine);

            List<LoaderTag> priority = LoaderPrioritySorter.sort(mods);
            logger.info(LogModule.Resolver, "加载器优先级: " + priority);

            // 阶段8：沙盒规划
            SharedLibraryResolver.Result sharedResult = SharedLibraryResolver.resolve(mods);
            logger.info(LogModule.Arbiter,
                    "共享库识别: " + sharedResult.getSharedLibs().size() + " 个");

            List<SandboxPlanner.SandboxPlan> plans = SandboxPlanner.plan(mods);
            logger.info(LogModule.Arbiter, "沙盒规划完成");
            for (SandboxPlanner.SandboxPlan plan : plans) {
                logger.info(LogModule.Arbiter,
                        "沙盒 [" + plan.getClassLoaderName() + "]: "
                        + plan.getMods().size() + " 个模组");
            }

            // 阶段6：指纹生成 + 比对
            String fingerprint = FingerprintGenerator.generate(mods);
            logger.info(LogModule.Deploy, "计算指纹: " + fingerprint.substring(0, 16) + "...");

            CacheValidator.Verdict verdict = CacheValidator.validate(cacheDir, fingerprint);
            logger.info(LogModule.Deploy, "缓存判定: " + verdict.name());

            if (verdict == CacheValidator.Verdict.MATCH) {
                logger.info(LogModule.Deploy, "指纹一致，跳过部署");
            } else {
                ModDeployer deployer = new ModDeployer(logger);
                ModDeployer.Result deployResult = deployer.deploy(mods, cacheDir);
                DeployManifestWriter.write(cacheDir, deployResult.getMappings(), logger);
                CacheValidator.writeFingerprint(cacheDir, fingerprint);
            }

            // 阶段9：JVM 参数 + 启动计划 + 启动脚本
            String instanceName = "test";
            Path mcDir = Path.of("test-mc");
            Path scriptDir = Path.of("newfog-loader/build/scripts");
            Path gameDir = Path.of("newfog-loader/build/cache/game");
            Path assetsDir = mcDir.resolve("assets");
            Path javaPath = mcDir.resolve("runtime/jre-17/bin/java.exe");
            Path configDir = cacheDir.resolve("configs");

            List<String> jvmArgs = JvmArgsBuilder.build("4G", "2G", configDir, null);

            Path scriptPath = ScriptGenerator.generate(
                    scriptDir,
                    instanceName,
                    gameDir,
                    cacheDir.resolve("mods-deployed"),
                    configDir,
                    assetsDir,
                    javaPath.toString(),
                    jvmArgs,
                    logger);

            LaunchPlanWriter.write(
                    cacheDir,
                    instanceName,
                    "1.20.1",
                    17,
                    javaPath.toString(),
                    scriptPath.toString(),
                    plans,
                    sortResult.getSorted(),
                    cycleGroups,
                    mods,
                    logger);

            // 阶段10：拉起游戏（原版 1.20.1）
            if (Files.exists(javaPath)) {
                logger.info(LogModule.Launcher, "拉起游戏进程（原版 1.20.1）");
                int exitCode = GameProcessLauncher.launch(
                        javaPath,
                        mcDir,
                        gameDir,
                        assetsDir,
                        jvmArgs,
                        "Player",
                        FULLSCREEN,
                        LANGUAGE,
                        logger);
                logger.info(LogModule.Launcher, "游戏退出码: " + exitCode);
            } else {
                logger.warn(LogModule.Launcher,
                        "Java 17 不存在，跳过阶段10: " + javaPath);
            }

            logger.info(LogModule.Launcher, "加载器完成（阶段1~10 全部实现）");
            logger.close();

        } catch (Exception e) {
            System.err.println("加载器异常: " + e.getMessage());
            e.printStackTrace();
            System.exit(5);
        }
    }

    private static void assignShortIds(List<ModDescriptor> mods, NewFogLogger logger) {
        int forgeCount = 1;
        int neoForgeCount = 1;
        int fabricCount = 1;

        for (ModDescriptor mod : mods) {
            String prefix;
            int num;

            switch (mod.getLoaderType()) {
                case FORGE:
                    prefix = "F"; num = forgeCount++; break;
                case NEOFORGE:
                    prefix = "N"; num = neoForgeCount++; break;
                case FABRIC:
                    prefix = "B"; num = fabricCount++; break;
                default:
                    continue;
            }

            mod.setShortId(String.format("%s-%03d", prefix, num));
        }

        logger.info(LogModule.Launcher, "短编号分配完成");
    }

    private static DependencyGraph buildGraph(List<ModDescriptor> mods, NewFogLogger logger) {
        Map<String, ModDescriptor> byModId = new HashMap<>();
        for (ModDescriptor mod : mods) {
            if (mod.getModId() != null) {
                byModId.put(mod.getModId(), mod);
            }
        }

        DependencyGraph graph = new DependencyGraph();

        for (ModDescriptor mod : mods) {
            if (mod.getShortId() == null) continue;
            graph.addNode(mod.getShortId());

            for (Dependency dep : mod.getHardDeps()) {
                ModDescriptor depMod = byModId.get(dep.getModId());
                if (depMod == null || depMod.getShortId() == null) continue;
                graph.addEdge(depMod.getShortId(), mod.getShortId());
            }
        }

        logger.info(LogModule.Resolver, "构建依赖图，共 " + graph.size() + " 个节点");
        return graph;
    }
}