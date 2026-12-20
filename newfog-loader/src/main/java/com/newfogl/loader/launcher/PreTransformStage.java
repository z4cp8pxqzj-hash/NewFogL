package com.newfogl.loader.launcher;

import com.newfogl.loader.approval.AccessTransformer;
import com.newfogl.loader.approval.ApprovalEngine;
import com.newfogl.loader.approval.ApprovalPlan;
import com.newfogl.loader.approval.ApprovalPlanWriter;
import com.newfogl.loader.approval.ClassHierarchy;
import com.newfogl.loader.approval.ConflictDetector;
import com.newfogl.loader.approval.ModApproval;
import com.newfogl.loader.approval.MixinInjection;
import com.newfogl.loader.approval.NamespaceMapper;
import com.newfogl.loader.approval.PreTransformer;
import com.newfogl.loader.approval.TransformRequest;
import com.newfogl.loader.approval.TransformScanner;
import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.MappingProviders;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;
import com.newfogl.loader.installer.LoaderKind;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.version.RuntimeCatalog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * PreTransformStage - 预转换阶段（PRE_TRANSFORMED 模式）
 *
 * 文档依据：11 号文档 3.5 节（可选预转换）、3.8 节（命名空间统一）、3.3 节（目标名统一）
 *
 * 职责：
 *   · 把 fabric 房间的模组 jar 预先转换到 SRG 命名空间，产物写到
 *     {cacheDir}\transformed\{房间}\
 *   · 同时改写 refmap.json 与 .accesswidener 里的名字
 *   · 统计产物里残留的 intermediary 名字，写进 pretransform-report.json
 *
 * 不负责：
 *   · 改写基线原版类（AW 作用到 MC 的那一半属于后续步骤）
 *   · 改写 Forge / NeoForge 房间（它们本来就是 SRG，无需转换）
 *   · 拉起游戏（由 LaunchStage 负责）
 *
 * 依赖：
 *   · IntermediaryToOfficialMappings - intermediary → 官方名 + SRG
 *   · NamespaceMapper               - refmap 与 accesswidener 的文本改写
 *   · NewFogClassRemapper           - class 字节码改写
 *
 * 被依赖：
 *   · LoaderPipeline - 部署之后、安装之前调用
 *
 * 为什么默认关闭：
 *   · 文档 3.5 节明确"第一阶段先用 RUNTIME_TRANSFORM，预转换作为后续选项"
 *   · 预转换产物只有在运行期基座换成 SRG 之后才可用；在此之前打开会破坏现有启动链
 *   · 打开方式：-Dnewfogl.pretransform=true
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class PreTransformStage {

    /** 打开预转换的系统属性 */
    public static final String ENABLED_PROPERTY = "newfogl.pretransform";

    /** 产物目录名，位于 cacheDir 下 */
    private static final String OUTPUT_DIR = "transformed";

    /** 报告文件名 */
    private static final String REPORT_NAME = "pretransform-report.json";

    /** 需要转换的房间；其余房间原样不动 */
    private static final String TRANSFORM_ROOM = LoaderKind.FABRIC.getKey();

    /** 参与审批扫描的房间：Fabric 要翻译目标，Forge / NeoForge 已经是 SRG */
    private static final String[] APPROVAL_ROOMS = {
            LoaderKind.FABRIC.getKey(),
            LoaderKind.FORGE.getKey(),
            LoaderKind.NEOFORGE.getKey()
    };

    private PreTransformStage() {
    }

    /**
     * 一个房间的预转换结果
     */
    public static final class RoomResult {
        /** 房间键 */
        public final String room;
        /** 转换后的 jar 数量 */
        public final int jars;
        /** 递归转换的内嵌 jar 数 */
        public final int nestedJars;
        /** 内嵌 jar 里转换的类数 */
        public final int nestedClasses;
        /** 内嵌 jar 读取失败数 */
        public final int nestedFailed;
        /** fabric.mod.json 的 jars 字段读不出来的模组数 */
        public final int manifestUnread;
        /** 发生改名的类数量 */
        public final int remappedClasses;
        /** 改写的名字处数 */
        public final int remappedNames;
        /** 改写成功后仍残留 intermediary 名字的处数 */
        public final int residues;
        /** refmap 改写条数 */
        public final int refmapRewritten;
        /** refmap 未能解析的条数 */
        public final int refmapUnresolved;
        /** accesswidener 直接改写行数 */
        public final int awRewritten;
        /** accesswidener 经父链回退命中的行数 */
        public final int awInherited;
        /** accesswidener 经签名兜底命中的行数 */
        public final int awSignature;
        /** accesswidener 未能解析的行数 */
        public final int awUnresolved;

        RoomResult(String room, int jars, int nestedJars, int nestedClasses,
                   int nestedFailed, int manifestUnread,
                   int remappedClasses, int remappedNames,
                   int residues, int refmapRewritten, int refmapUnresolved,
                   int awRewritten, int awInherited, int awSignature, int awUnresolved) {
            this.room = room;
            this.jars = jars;
            this.nestedJars = nestedJars;
            this.nestedClasses = nestedClasses;
            this.nestedFailed = nestedFailed;
            this.manifestUnread = manifestUnread;
            this.remappedClasses = remappedClasses;
            this.remappedNames = remappedNames;
            this.residues = residues;
            this.refmapRewritten = refmapRewritten;
            this.refmapUnresolved = refmapUnresolved;
            this.awRewritten = awRewritten;
            this.awInherited = awInherited;
            this.awSignature = awSignature;
            this.awUnresolved = awUnresolved;
        }
    }

    /**
     * 执行预转换
     *
     * 未打开开关时只打一行日志并返回空结果，不改变任何现有行为。
     *
     * @param context 加载器上下文
     * @return 各房间的结果；未启用时返回空列表
     */
    public static List<RoomResult> run(LoaderContext context) {
        // 多加载器共存必须先统一命名空间：两个以上房间有模组时，
        // 单纯靠原生 Mixin 无法让两家共用同一份原版类，强制开启
        // 预转换 + SRG 基座，并留下启动器可识别的标记行
        int roomsWithMods = countRoomsWithMods(context);
        if (roomsWithMods >= 2 && !Boolean.getBoolean(ENABLED_PROPERTY)) {
            System.setProperty(ENABLED_PROPERTY, "true");
            System.setProperty(SrgBase.ENABLED_PROPERTY, "true");
            context.logger.warn(LogModule.Deploy,
                    "[PreTransform] 检测到 " + roomsWithMods + " 个加载器房间都有模组，"
                    + "已强制开启深度预转换与 SRG 基座（单进程共存前提）");
            System.out.println("[NEWFOG_FORCE_PRETRANSFORM] rooms=" + roomsWithMods);
            System.out.flush();
        }

        // 冲突检测与预转换彻底分离：只读扫描无条件运行，不受开关控制
        checkConflicts(context);

        if (!Boolean.getBoolean(ENABLED_PROPERTY)) {
            context.logger.info(LogModule.Deploy,
                    "预转换未启用（-D" + ENABLED_PROPERTY + "=true 可打开），运行期仍按映射表转换");
            return List.of();
        }

        List<RoomResult> results = new ArrayList<>();

        // 每次预转换前清空 Fabric 产物目录：
        // 模组被删掉或禁用后，上一次的产物如果留着，SrgBase.roomDir 仍会
        // 把旧 jar 当成这个房间的模组，导致能力评估和实际模组集合对不上
        clearTransformedRoom(context);

        Map<String, ClassHierarchy.Node> hierarchy = loadHierarchy(context);
        PreTransformer.Stats stats = new PreTransformer.Stats();
        IntermediaryToOfficialMappings chain = null;

        // Fabric 房间需要预转换到 SRG；Forge / NeoForge 本来就是 SRG，
        // 只参与审批单扫描，不碰字节码
        Path roomDir = context.paths.deployedModsDir.resolve(TRANSFORM_ROOM);
        if (!Files.isDirectory(roomDir)) {
            context.logger.info(LogModule.Deploy,
                    "fabric 房间不存在，跳过 Fabric 预转换（Forge / NeoForge 仍按 SRG 原生）");
        } else {
            Path intermediaryJar = findIntermediaryJar(context.paths.librariesDir);
            if (intermediaryJar == null) {
                // 有 Fabric 模组却没有映射表：预转换链根本建立不起来，
                // 继续启动只会让模组一碰原版类就缺类（L4）
                throw new IllegalStateException(
                        "找不到 intermediary 映射表，无法预转换 Fabric 房间");
            }

            long mappingStart = System.nanoTime();
            try {
                // 只依赖 IMappingProvider：换版本只换提供者，流程不动
                chain = MappingProviders.forGame(gameVersionOf(context))
                        .load(context.paths.librariesDir, intermediaryJar).chain;
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("预转换映射链载入失败", e);
            }
            context.logger.info(LogModule.Deploy,
                    "[PreTransform] 统一映射完成，耗时 "
                    + ((System.nanoTime() - mappingStart) / 1_000_000) + " ms");

            NamespaceMapper mapper = new NamespaceMapper(chain, hierarchy);
            NewFogClassRemapper remapper = new NewFogClassRemapper(chain);

            Path outDir = context.paths.cacheDir.resolve(OUTPUT_DIR).resolve(TRANSFORM_ROOM);
            List<Path> jars = listJars(roomDir);
            int transformed = 0;

            try {
                Files.createDirectories(outDir);
            } catch (IOException e) {
                throw new IllegalStateException("预转换输出目录创建失败", e);
            }

            context.logger.info(LogModule.Deploy,
                    "预转换开始: " + jars.size() + " 个 jar → " + outDir);

            for (Path jar : jars) {
                transformed++;
                // 进度按 jar 计数，启动器据此换算玩家文案
                StateReporter.progress("PRETRANSFORM", transformed, jars.size());
                try {
                    PreTransformer.Stats one = PreTransformer.transformJar(
                            jar, outDir.resolve(jar.getFileName().toString()),
                            remapper, mapper);
                    stats.add(one);
                } catch (IOException e) {
                    // 模组 jar 本身读不开：模组侧问题，计数并跳过这一个 jar
                    context.logger.warn(LogModule.Deploy,
                            "预转换失败: " + jar.getFileName() + "，" + e.getMessage());
                } catch (RuntimeException e) {
                    // 转换代码自身抛异常：L4，不降级
                    throw new IllegalStateException(
                            "预转换内部错误: " + jar.getFileName(), e);
                }
            }

            RoomResult result = new RoomResult(TRANSFORM_ROOM, jars.size(),
                    stats.nestedJars, stats.nestedClasses, stats.nestedFailed,
                    stats.manifestUnread,
                    remapper.remappedClasses(), remapper.remappedNames(),
                    stats.residues, stats.refmapRewritten, stats.refmapUnresolved,
                    stats.awRewritten, stats.awInherited, stats.awSignature,
                    stats.awUnresolved);
            results.add(result);

            context.logger.info(LogModule.Deploy,
                    "预转换完成: 类 " + result.remappedClasses
                            + " / 内嵌 " + result.nestedJars + " jar（" + result.nestedClasses
                            + " 类，失败 " + result.nestedFailed
                            + "，清单读不出 " + result.manifestUnread + "）"
                            + " / 名字 " + result.remappedNames
                            + " / 残留 " + result.residues
                            + " / refmap " + result.refmapRewritten
                            + "（未解析 " + result.refmapUnresolved + "）"
                            + " / AW " + result.awRewritten
                            + "（父链回退 " + result.awInherited
                            + "，签名兜底 " + result.awSignature
                            + "，未解析 " + result.awUnresolved + "）");

            if (!stats.awInheritedSamples.isEmpty()) {
                context.logger.info(LogModule.Deploy,
                        "AW 回退命中示例: " + stats.awInheritedSamples.get(0));
            }
        }

        transformBase(context, stats);

        writeApprovalPlan(context, chain, hierarchy);

        writeReport(context, results);

        return results;
    }

    // ------------------------------------------------------------------
    // 冲突检测（无条件）
    // ------------------------------------------------------------------

    /**
     * 无条件执行 Mixin 冲突检测
     *
     * 文档依据：12 号文档安全线 B、11 号文档 3.4 节
     *
     * 只读扫描：不改字节码、不写产物。缺基线或映射表时记录原因并跳过，
     * 不把"没能力检测"伪装成"检测通过"。
     *
     * @param context 加载器上下文
     */
    private static void checkConflicts(LoaderContext context) {
        Map<String, ClassHierarchy.Node> hierarchy;
        try {
            hierarchy = loadHierarchy(context);
        } catch (RuntimeException e) {
            context.logger.warn(LogModule.Deploy,
                    "冲突检测跳过：缺少基线类层级（" + e.getMessage() + "）");
            return;
        }

        IntermediaryToOfficialMappings chain = null;
        if (Files.isDirectory(context.paths.deployedModsDir.resolve(TRANSFORM_ROOM))) {
            Path intermediaryJar = findIntermediaryJar(context.paths.librariesDir);
            if (intermediaryJar == null) {
                context.logger.warn(LogModule.Deploy,
                        "冲突检测：找不到 intermediary 映射表，Fabric 目标按原样判定");
            } else {
                try {
                    chain = MappingProviders.forGame(gameVersionOf(context))
                            .load(context.paths.librariesDir, intermediaryJar).chain;
                } catch (IOException | RuntimeException e) {
                    // 红线：映射链载入失败属于预转换核心能力缺失，
                    // 明确失败（崩溃），不静默降级，避免"没能力判定"伪装成"通过"
                    throw new IllegalStateException("冲突检测映射链载入失败", e);
                }
            }
        }

        List<MixinInjection> injections = new ArrayList<>();
        for (String room : APPROVAL_ROOMS) {
            Path dir = context.paths.deployedModsDir.resolve(room);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            List<Path> jars = listJars(dir);
            if (jars.isEmpty()) {
                continue;
            }
            TransformScanner.Result scan = TransformScanner.scan(
                    jars, room, TRANSFORM_ROOM.equals(room) ? chain : null, hierarchy);
            injections.addAll(scan.injections);
        }

        ConflictDetector.Result conflict = ConflictDetector.detect(injections);
        ConflictDetector.enforce(conflict);
        for (ConflictDetector.Conflict warning : conflict.warnings) {
            context.logger.warn(LogModule.Deploy,
                    "高危 Mixin 冲突: " + warning.describe());
        }
        context.logger.info(LogModule.Deploy,
                "冲突检测完成: 修改点 " + injections.size()
                        + "，致命 " + conflict.fatal.size()
                        + "，高危 " + conflict.warnings.size()
                        + "，安全组 " + conflict.safeGroups);
    }

    /**
     * 统计有模组的加载器房间数
     *
     * @param context 加载器上下文
     * @return 至少有一个 jar 的房间数
     */
    private static int countRoomsWithMods(LoaderContext context) {
        int rooms = 0;
        for (LoaderKind kind : LoaderKind.values()) {
            Path dir = context.paths.deployedModsDir.resolve(kind.getKey());
            if (Files.isDirectory(dir) && !listJars(dir).isEmpty()) {
                rooms++;
            }
        }
        return rooms;
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /**
     * 清空 Fabric 预转换产物目录
     *
     * 目录不存在时什么都不做；删除失败属于我们自己的缓存问题（L4），直接抛出。
     *
     * @param context 上下文
     */
    private static void clearTransformedRoom(LoaderContext context) {
        Path roomDir = context.paths.cacheDir.resolve(OUTPUT_DIR).resolve(TRANSFORM_ROOM);
        if (!Files.exists(roomDir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(roomDir)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder())
                    .collect(Collectors.toList());
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
            context.logger.info(LogModule.Deploy,
                    "已清理上次的预转换产物: " + roomDir);
        } catch (IOException e) {
            throw new IllegalStateException("清理预转换产物失败: " + roomDir, e);
        }
    }

    // ------------------------------------------------------------------
    // 基座访问转换
    // ------------------------------------------------------------------

    /**
     * 生成应用了访问转换的 SRG 基座
     *
     * 文档依据：11 号文档 3.3 节（ACCESS_TRANSFORMER）、3.5 节（可选预转换）
     *
     * 说明：
     *   · 只改 access_flags，不改类结构，输入输出类数必须一致
     *   · 找不到 srg jar 或没有任何 AW 时只打日志跳过，不影响其他产物
     *
     * @param context 上下文
     * @param stats   房间转换统计，其中带着已统一到 SRG 的 AW 文本
     */
    private static void transformBase(LoaderContext context, PreTransformer.Stats stats) {
        Path srgJar = findSrgJar(context.paths.librariesDir);
        if (srgJar == null) {
            context.logger.warn(LogModule.Deploy,
                    "找不到 client-*-srg.jar，跳过基座（未装 Forge 时会这样）");
            return;
        }

        if (stats.awTexts.isEmpty()) {
            // 没有 AW 也必须产出基座：SrgBase.find 只认 client-srg-at.jar，
            // 不复制的话 srgbase 会静默退回混淆基座
            Path outDir = context.paths.cacheDir.resolve(OUTPUT_DIR).resolve("base");
            Path outJar = outDir.resolve("client-srg-at.jar");
            try {
                Files.createDirectories(outDir);
                Files.copy(srgJar, outJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                context.logger.info(LogModule.Deploy,
                        "没有 accesswidener，基座直接复制 srg jar → " + outJar.getFileName());
            } catch (IOException e) {
                throw new IllegalStateException("复制基座 srg jar 失败", e);
            }
            return;
        }

        Path outDir = context.paths.cacheDir.resolve(OUTPUT_DIR).resolve("base");
        Path outJar = outDir.resolve("client-srg-at.jar");
        try {
            Files.createDirectories(outDir);
            AccessTransformer.Stats base = AccessTransformer.apply(
                    srgJar, outJar, stats.awTexts);

            if (base.classesIn != base.classesOut) {
                context.logger.error(LogModule.Deploy,
                        "基座访问转换后类数不一致: " + base.classesIn
                                + " → " + base.classesOut + "，产物不可用");
                return;
            }

            context.logger.info(LogModule.Deploy,
                    "基座访问转换完成: 规则 " + base.rules
                            + " / 应用 " + base.applied
                            + " / 未命中 " + base.missed
                            + " / 变动类 " + base.classesChanged
                            + " → " + outJar.getFileName());

            if (!base.missedSamples.isEmpty()) {
                context.logger.warn(LogModule.Deploy,
                        "基座未命中示例: " + base.missedSamples.get(0));
            }
        } catch (IOException | RuntimeException e) {
            // 基座转换是我们自己的步骤，失败会让后续审批单与基座不一致（L4）
            throw new IllegalStateException("基座访问转换失败", e);
        }
    }

    /**
     * 生成审批单
     *
     * 文档依据：11 号文档 3.4 节（审批单是预检的输出、运行期的输入）、3.3 节（转换请求）
     *
     * 说明：
     *   · 基线取共享父将要读取的那份 jar（有基座产物就用产物，否则用原始 srg jar）
     *   · 步骤来自 TransformScanner：目标在基线里的请求按类归并，不在基线里的记进外部目标
     *   · 每个模组的通过/拒绝汇总进 mods，全部被拒的模组也要出现，不静默丢弃
     *
     * @param context   上下文
     * @param chain     名字翻译链
     * @param hierarchy 基线类层级，可为空
     */
    /** 合成后的 Forge 基座文件名 */
    private static final String FORGE_BASE_NAME = "client-srg-forge.jar";

    /** AT 之后的 Forge 基座文件名 */
    private static final String FORGE_AT_BASE_NAME = "client-srg-forge-at.jar";

    /**
     * 在合成基座上应用 Forge 的 accesstransformer
     *
     * 文档依据：11 号文档 3.9 节（Access Transformer 优先于 Mixin 与 coremod）
     *
     * @param context 上下文
     * @param baseJar 合成后的基座
     * @return AT 之后的基座；没有规则或失败时返回 null
     */
    private static Path applyForgeAccessTransformers(LoaderContext context, Path baseJar) {
        if (baseJar == null || !Files.isRegularFile(baseJar)) {
            return null;
        }
        Path universal = findForgeJar(context.paths.librariesDir, "-universal.jar");
        if (universal == null) {
            return null;
        }
        try {
            List<String> rules = ForgeAccessTransformer.readRules(universal);
            if (rules.isEmpty()) {
                return null;
            }
            Path out = baseJar.getParent().resolve(FORGE_AT_BASE_NAME);
            ForgeAccessTransformer.Stats stats = ForgeAccessTransformer.apply(baseJar, out, rules);
            context.logger.info(LogModule.Deploy,
                    "Forge AT 已应用: " + out.getFileName() + "（类规则 " + stats.classRules
                            + "，改动 " + stats.changed + " 个类，跳过 "
                            + stats.skipped + " 条成员规则）");
            return out;
        } catch (IOException e) {
            context.logger.warn(LogModule.Deploy,
                    "Forge AT 应用失败，沿用未 AT 基座: " + e.getMessage());
            return null;
        }
    }

    /**
     * 取本次运行的游戏版本
     *
     * @param context 上下文
     * @return 游戏版本；配置缺失时返回默认值
     */
    private static String gameVersionOf(LoaderContext context) {
        return RuntimeCatalog.load(context.paths.mcDir).gameVersion();
    }

    /**
     * 原子替换文件
     *
     * @param tmp    临时文件
     * @param target 目标
     * @throws IOException 移动失败
     */
    private static void moveInto(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 找 Forge 官方产物
     *
     * @param librariesDir libraries 目录，可为空
     * @param suffix       文件名后缀
     * @return 找到的 jar；没有返回 null
     */
    private static Path findForgeJar(Path librariesDir, String suffix) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve("net").resolve("minecraftforge").resolve("forge");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 2)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(suffix))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 合成 Forge 基座：官方补丁产物覆盖原 base
     *
     * 文档依据：11 号文档 2.6 节（共享层基线取 Forge 补丁结果）、
     *           3.1 节（补丁后的类进共享层）
     *
     * 说明：
     *   · forge-client 只含被补丁改过的类与补丁新增的内部类，不是完整原版，
     *     所以必须叠加：先写覆盖 jar 的类，再写 base 里剩下的类
     *   · 产物按输入修改时间缓存，源 jar 没变就不重复合成
     *
     * @param context 上下文
     * @param baseJar 原 SRG 基座
     * @return 合成后的 jar；失败或没有 Forge 时返回 null
     */
    private static Path composeForgeBase(LoaderContext context, Path baseJar) {
        if (baseJar == null || !Files.isRegularFile(baseJar)) {
            return null;
        }
        Path forgeClient = findForgeClient(context.paths.librariesDir);
        if (forgeClient == null) {
            return null;
        }
        Path outDir = context.paths.cacheDir.resolve(OUTPUT_DIR).resolve("base");
        Path out = outDir.resolve(FORGE_BASE_NAME);
        try {
            if (Files.isRegularFile(out)
                    && Files.getLastModifiedTime(out).toMillis()
                    >= Math.max(Files.getLastModifiedTime(baseJar).toMillis(),
                    Files.getLastModifiedTime(forgeClient).toMillis())) {
                return out;
            }
            Files.createDirectories(outDir);

            Set<String> written = new HashSet<>();
            int overlaid;
            int total;
            // 先写临时文件再原子替换，避免玩家在部署时改动库目录把写入打断
            Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
            try (ZipFile base = new ZipFile(baseJar.toFile());
                 ZipFile overlay = new ZipFile(forgeClient.toFile());
                 ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
                overlaid = copyClasses(overlay, zos, written);
                total = overlaid + copyClasses(base, zos, written);
            }
            moveInto(tmp, out);
            context.logger.info(LogModule.Deploy,
                    "Forge 基座已合成: " + out.getFileName() + "（覆盖 " + overlaid
                            + " 个类，合计 " + total + " 个类）");
            return out;
        } catch (IOException e) {
            context.logger.warn(LogModule.Deploy,
                    "Forge 基座合成失败，沿用原 base: " + e.getMessage());
            return null;
        }
    }

    /**
     * 把一个 jar 里的类条目写进输出流
     *
     * @param source   来源 jar
     * @param out      输出流
     * @param written  已写过的条目名
     * @return 本次写入的类数
     * @throws IOException 读写失败
     */
    private static int copyClasses(ZipFile source, ZipOutputStream out,
                                   Set<String> written) throws IOException {
        int count = 0;
        Enumeration<? extends ZipEntry> entries = source.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory() || !name.endsWith(".class")) {
                continue;
            }
            if (!written.add(name)) {
                continue;
            }
            out.putNextEntry(new ZipEntry(name));
            try (InputStream in = source.getInputStream(entry)) {
                out.write(in.readAllBytes());
            }
            out.closeEntry();
            count++;
        }
        return count;
    }

    /**
     * 找官方 Forge 补丁产物
     *
     * @param librariesDir libraries 目录，可为空
     * @return forge-*-client.jar；找不到返回 null
     */
    private static Path findForgeClient(Path librariesDir) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve("net").resolve("minecraftforge").resolve("forge");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 2)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith("-client.jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeApprovalPlan(LoaderContext context,
                                          IntermediaryToOfficialMappings chain,
                                          Map<String, ClassHierarchy.Node> hierarchy) {
        Path baseJar = context.paths.cacheDir.resolve(OUTPUT_DIR)
                .resolve("base").resolve("client-srg-at.jar");
        if (!Files.isRegularFile(baseJar)) {
            baseJar = findSrgJar(context.paths.librariesDir);
        }
        if (baseJar == null) {
            context.logger.warn(LogModule.Deploy,
                    "找不到基线 jar，审批单跳过（未装 Forge 时会这样）");
            return;
        }

        // 官方补丁产物覆盖原 base：审批与共享层必须用同一份字节，
        // 否则运行期哈希必然对不上（HASH_MISMATCH）。
        // 无 Forge 时 composeForgeBase / applyForgeAccessTransformers 均返回 null，
        // base 保持不变，对纯 Fabric 实例无副作用（无需开关）。
        Path forgeBase = composeForgeBase(context, baseJar);
        if (forgeBase != null) {
            baseJar = forgeBase;
        }
        // Forge 的 accesstransformer 必须在基座上应用：官方客户端里
        // ExtraCodecs$EitherCodec 这类包私有类是被 AT 提为 public 的，
        // 不应用就会在 Bootstrap 阶段 IllegalAccessError
        Path atBase = applyForgeAccessTransformers(context, baseJar);
        if (atBase != null) {
            baseJar = atBase;
        }

        List<TransformRequest> requests = new ArrayList<>();
        Map<String, Path> modJars = new java.util.LinkedHashMap<>();
        Map<String, String> modVersions = new java.util.LinkedHashMap<>();
        int scannedRooms = 0;
        int totalTargets = 0;
        int approvedRequests = 0;
        int rejectedRequests = 0;
        int unverifiedRequests = 0;

        for (String room : APPROVAL_ROOMS) {
            Path dir = context.paths.deployedModsDir.resolve(room);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            List<Path> roomJars = listJars(dir);
            if (roomJars.isEmpty()) {
                continue;
            }

            // Fabric 目标还是 intermediary，需要翻译；Forge / NeoForge 的
            // 目标本来就是官方 + SRG，传 null 让扫描器按原样判定
            TransformScanner.Result scan = TransformScanner.scan(
                    roomJars, room,
                    TRANSFORM_ROOM.equals(room) ? chain : null, hierarchy);

            // 冲突检测已在 run 开头的 checkConflicts 无条件完成，
            // 这里只负责生成审批单，避免同一批模组被扫描两次
            requests.addAll(scan.requests);
            modJars.putAll(scan.modJars);
            modVersions.putAll(scan.modVersions);
            scannedRooms++;
            totalTargets += scan.stats.targets;
            approvedRequests += scan.stats.approved;
            rejectedRequests += scan.stats.rejected;
            unverifiedRequests += scan.stats.unverified;

            context.logger.info(LogModule.Deploy,
                    "审批扫描 " + room + ": 模组 " + roomJars.size()
                            + " / 目标 " + scan.stats.targets
                            + "（通过 " + scan.stats.approved
                            + "，拒绝 " + scan.stats.rejected
                            + "，无法验证 " + scan.stats.unverified + "）");
        }

        if (scannedRooms == 0) {
            context.logger.info(LogModule.Deploy,
                    "没有可扫描的房间，审批单只登记基线");
        }

        try {
            // 版本号同样来自 newfogl-runtime.json，审批单里记实际版本用于防错配
            final RuntimeCatalog catalog =
                    RuntimeCatalog.load(context.paths.mcDir);
            final String gameVersion = catalog.gameVersion();
            // M06-002：三家加载器版本进指纹（11 号文档 3.4 节算法）
            final List<String> loaderVersions = List.of(
                    "forge=" + catalog.forgeVersion(),
                    "neoforge=" + catalog.neoforgeVersion(),
                    "fabric=" + catalog.fabricVersion());
            ApprovalPlan plan = ApprovalEngine.build(
                    baseJar, gameVersion, loaderVersions, requests,
                    modJars, modVersions);
            Path file = ApprovalPlanWriter.write(context.paths.cacheDir, plan);

            int approved = 0;
            int rejected = 0;
            for (ModApproval mod : plan.mods()) {
                approved += mod.approved;
                rejected += mod.rejected;
            }
            context.logger.info(LogModule.Deploy,
                    "审批单: 类 " + plan.size()
                            + " / 步骤 " + plan.stepCount()
                            + " / 模组 " + plan.mods().size()
                            + "（通过 " + approved + "，拒绝 " + rejected + "）"
                            + " / 外部目标 " + plan.externalTargets().size()
                            + " / 指纹 " + plan.fingerprint.substring(0, 8)
                            + " → " + file.getFileName());

            if (scannedRooms > 0) {
                context.logger.info(LogModule.Deploy,
                        "审批请求合计: 房间 " + scannedRooms
                                + " / 目标 " + totalTargets
                                + "（通过 " + approvedRequests
                                + "，拒绝 " + rejectedRequests
                                + "，无法验证 " + unverifiedRequests + "）");
            }

            // M06-004（11 号文档 3.5 节 SKIPPED）：依赖传播改判的步骤必须计数，
            // 否则"依赖被拒"看起来像从未提过这条修改
            int skipped = plan.skippedStepCount();
            if (skipped > 0) {
                context.logger.warn(LogModule.Deploy,
                        "依赖传播跳过 " + skipped + " 步: " + plan.skippedSamples());
            }

            // M06-003（11 号文档 3.4 节 finalHash）：有通过步骤却推不出执行后哈希，
            // 原因是试用 TransformTrial 尚未实现（阶段缺口）。AGENTS 6.1 第 4 条
            // 要求计数 + 前 5 样例，不允许静默保留
            int unverifiedHash = plan.unverifiedStepHashCount();
            if (unverifiedHash > 0) {
                context.logger.warn(LogModule.Deploy,
                        "未验证步骤哈希 " + unverifiedHash + " 个类（试用未实现）: "
                                + plan.unverifiedStepHashSamples());
            }
        } catch (IOException | RuntimeException e) {
            // 审批单写不出来，运行期就没有这道关卡，属于我们自己的缺口（L4）
            throw new IllegalStateException("审批单生成失败", e);
        }
    }

    /**
     * 载入基线类层级，供 accesswidener 的父链回退使用
     *
     * 依据：11 号文档 3.3 节。AW 可以指向继承成员，只按声明类精确查表会漏。
     * 层级取自未转换的 srg jar：访问转换只改 access_flags、不改成员，
     * 与产物层级一致，同时避免"产物还没生成"的先后依赖。
     *
     * @param context 上下文
     * @return 层级表；找不到 srg jar 或解析失败返回 null（回退自动关闭）
     */
    private static Map<String, ClassHierarchy.Node> loadHierarchy(LoaderContext context) {
        Path srgJar = findSrgJar(context.paths.librariesDir);
        if (srgJar == null) {
            context.logger.info(LogModule.Deploy,
                    "找不到 client-*-srg.jar，accesswidener 不做父链回退（未装 Forge 时会这样）");
            return null;
        }
        try {
            Map<String, ClassHierarchy.Node> table = ClassHierarchy.load(srgJar);
            context.logger.info(LogModule.Deploy,
                    "类层级已载入: " + table.size() + " 个类（来源 "
                            + srgJar.getFileName() + "）");
            return table;
        } catch (IOException | RuntimeException e) {
            context.logger.warn(LogModule.Deploy, "类层级载入失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 在 libraries 下找 Forge 产出的 srg jar
     *
     * @param librariesDir libraries 根目录
     * @return jar 路径；找不到返回 null
     */
    private static Path findSrgJar(Path librariesDir) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve("net").resolve("minecraft").resolve("client");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 3)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith("-srg.jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 在 libraries 下找 intermediary 映射 jar
     *
     * @param librariesDir libraries 根目录
     * @return jar 路径；找不到返回 null
     */
    private static Path findIntermediaryJar(Path librariesDir) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve("net").resolve("fabricmc").resolve("intermediary");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 3)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 列出目录里的 jar
     *
     * @param dir 目录
     * @return jar 列表
     */
    private static List<Path> listJars(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * 写预转换报告
     *
     * @param context 上下文
     * @param results 结果
     */
    private static void writeReport(LoaderContext context, List<RoomResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"mode\": \"pre_transformed\",\n");
        sb.append("  \"rooms\": [\n");

        for (int i = 0; i < results.size(); i++) {
            RoomResult r = results.get(i);
            sb.append("    {\n");
            sb.append("      \"room\": \"").append(r.room).append("\",\n");
            sb.append("      \"jars\": ").append(r.jars).append(",\n");
            sb.append("      \"nestedJars\": ").append(r.nestedJars).append(",\n");
            sb.append("      \"nestedClasses\": ").append(r.nestedClasses).append(",\n");
            sb.append("      \"nestedFailed\": ").append(r.nestedFailed).append(",\n");
            sb.append("      \"manifestUnread\": ").append(r.manifestUnread).append(",\n");
            sb.append("      \"remappedClasses\": ").append(r.remappedClasses).append(",\n");
            sb.append("      \"remappedNames\": ").append(r.remappedNames).append(",\n");
            sb.append("      \"residues\": ").append(r.residues).append(",\n");
            sb.append("      \"refmapRewritten\": ").append(r.refmapRewritten).append(",\n");
            sb.append("      \"refmapUnresolved\": ").append(r.refmapUnresolved).append(",\n");
            sb.append("      \"accessWidenerRewritten\": ").append(r.awRewritten).append(",\n");
            sb.append("      \"accessWidenerInherited\": ").append(r.awInherited).append(",\n");
            sb.append("      \"accessWidenerSignature\": ").append(r.awSignature).append(",\n");
            sb.append("      \"accessWidenerUnresolved\": ").append(r.awUnresolved).append("\n");
            sb.append("    }");
            if (i < results.size() - 1) {
                sb.append(",");
            }
            sb.append("\n");
        }

        sb.append("  ]\n");
        sb.append("}\n");

        try {
            Path file = context.paths.cacheDir.resolve(REPORT_NAME);
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            context.logger.info(LogModule.Deploy, "预转换报告: " + file.getFileName());
        } catch (IOException e) {
            context.logger.warn(LogModule.Deploy, "预转换报告写入失败: " + e.getMessage());
        }
    }
}
