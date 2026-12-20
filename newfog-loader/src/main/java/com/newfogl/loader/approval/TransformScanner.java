package com.newfogl.loader.approval;

import com.newfogl.loader.bootstrap.mapping.NameMapper;
import com.newfogl.loader.jij.NestedJars;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.stream.Collectors;

/**
 * TransformScanner - 预检阶段的转换请求扫描
 *
 * 文档依据：11 号文档 3.3 节（转换请求与来源）、5.1 节交付 4
 *           （TransformScanner 支持 Fabric 和 Forge 的 Mixin 配置）
 *
 * 职责：
 *   · 从模组 jar 里找出 Mixin 配置：fabric.mod.json 的 mixins 字段、
 *     jar 里的 *.mixins.json / *.mixin.json、mods.toml 的 [[mixins]]、清单属性 MixinConfigs
 *   · 读每个混入类的 @Mixin 注解，取出目标类
 *   · 把目标统一到运行时命名空间（SRG），并按"是否存在于基线或模组集合"裁决
 *   · 产出 TransformRequest 列表与分布统计
 *
 * 不负责：
 *   · 注入点的解析与试用（需要 ASM 与 Mixin 运行时，属于 S5）
 *   · coremod 与 Access Transformer 的扫描（文档 5.2 交付 1）
 *   · 冲突检测与排序执行（ConflictDetector，尚未实现）
 *
 * 依赖：
 *   · MixinConfig / MixinTargetReader - 读配置与 @Mixin 注解
 *   · ClassHierarchy / NameMapper - 目标判定
 *   · NestedJars - 内嵌 jar 里的类与配置
 *
 * 被依赖：
 *   · PreTransformStage - 生成审批单
 *   · GameBootstrap - 列出运行期要登记的配置名
 *
 * 目标判定顺序（3.3 节"目标解析"）：
 *   1. 目标名已在基线层级表里 → 通过（Forge 目标本身就是 SRG/官方名）
 *   2. 经 NameMapper 翻成 SRG 且基线里有 → 通过（Fabric 的 intermediary 目标）
 *   3. 目标由扫描集合里的某个模组提供 → 通过（混入别的模组是合法用法）
 *   4. 其余一律拒绝并记原因，不进入试用
 *
 * 说明：
 *   · 没有基线层级时无法校验，判 UNVERIFIED（文档 3.5：无法验证默认拒绝）
 *   · 任何跳过都计数：配置解析失败、混入类缺失、缺少注解、服务端专用类
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class TransformScanner {

    /** Fabric 平台清单 */
    private static final String FABRIC_MOD_JSON = "fabric.mod.json";

    /** Forge / NeoForge 平台清单 */
    private static final String FORGE_TOML = "META-INF/mods.toml";
    private static final String NEOFORGE_TOML = "META-INF/neoforge.mods.toml";

    /** 清单属性里的 mixin 配置列表 */
    private static final String MANIFEST_MIXIN_CONFIGS = "MixinConfigs";

    /** mods.toml 里 [[mixins]] 块的 config 字段 */
    private static final Pattern TOML_MIXIN_CONFIG =
            Pattern.compile("(?m)^\\s*config\\s*=\\s*[\"']([^\"']+)[\"']");

    /** mods.toml 顶层 version= 行（单行形式 version = "1.2.3"），读模组版本用（M06-002） */
    private static final Pattern TOML_ASSIGN_VERSION =
            Pattern.compile("version\\s*=\\s*[\"']([^\"']+)[\"']");

    /** 样例上限 */
    private static final int MAX_SAMPLES = 10;

    private TransformScanner() {
    }

    /**
     * 扫描统计
     */
    public static final class Stats {

        /** 扫描的 jar 数 */
        public int jars;
        /** 内嵌 jar 数（去重后） */
        public int nestedJars;
        /** 内嵌 jar 提供的类数 */
        public int nestedClasses;
        /** 声明了 mixin 配置的模组数 */
        public int modsWithConfigs;
        /** 有配置但没有产生任何请求的模组数 */
        public int modsWithoutRequests;
        /** 生效的配置数 */
        public int configs;
        /** 来源：fabric.mod.json 声明 */
        public int sourceFabric;
        /** 来源：jar 内文件名发现 */
        public int sourceFile;
        /** 来源：mods.toml [[mixins]] */
        public int sourceToml;
        /** 来源：清单属性 MixinConfigs */
        public int sourceManifest;
        /** 解析失败的配置数 */
        public int configsUnparsed;
        /** 只服务端生效、已跳过的混入类数 */
        public int serverSkipped;
        /** 混入类总数 */
        public int mixinClasses;
        /** 带有 @Mixin 注解的混入类数 */
        public int annotatedClasses;
        /** 缺少 @Mixin 注解的混入类数 */
        public int classesWithoutAnnotation;
        /** jar 里找不到类文件的混入类数 */
        public int classesMissing;
        /** 有注解但没有目标的混入类数 */
        public int classesWithoutTarget;
        /** 目标总数（= 请求数） */
        public int targets;
        /** 通过的请求数 */
        public int approved;
        /** 拒绝的请求数 */
        public int rejected;
        /** 无法验证的请求数 */
        public int unverified;
        /** 拒绝原因分布 */
        public final Map<String, Integer> rejectedReasons = new LinkedHashMap<>();
        /** 跳过与拒绝样例，最多 10 条 */
        public final List<String> samples = new ArrayList<>();

        /**
         * 记一条拒绝原因
         *
         * @param category 原因分类
         */
        void reject(String category) {
            rejected++;
            rejectedReasons.merge(category, 1, Integer::sum);
        }

        /**
         * 记一条样例
         *
         * @param text 描述
         */
        void sample(String text) {
            if (samples.size() < MAX_SAMPLES) {
                samples.add(text);
            }
        }
    }

    /**
     * 扫描结果
     */
    public static final class Result {

        /** 请求列表，按 jar → 配置 → 混入类 → 目标的发现顺序 */
        public final List<TransformRequest> requests;
        /** 分布统计 */
        public final Stats stats;
        /** 有配置的模组 id → jar，供审批单计算 jarHash */
        public final Map<String, Path> modJars;
        /** 模组 id → 版本（来自模组清单，读不到为空串）；进审批单与指纹（M06-002） */
        public final Map<String, String> modVersions;
        /** 方法级修改点，供 ConflictDetector 裁决 */
        public final List<MixinInjection> injections;

        Result(List<TransformRequest> requests, Stats stats, Map<String, Path> modJars,
               Map<String, String> modVersions, List<MixinInjection> injections) {
            this.requests = List.copyOf(requests);
            this.stats = stats;
            this.modJars = Map.copyOf(modJars);
            this.modVersions = Map.copyOf(modVersions);
            this.injections = List.copyOf(injections);
        }
    }

    /**
     * 扫描一组模组 jar
     *
     * 文档依据：11 号文档 3.3 节（转换请求与来源）
     *
     * @param jars   模组 jar
     * @param loader 加载器键：fabric / forge / neoforge / newfog
     * @param mapper 本房间的名字翻译器，可为空（为空时只按原样判目标）
     * @param base   基线类层级，可为空（为空时无法验证的目标判 UNVERIFIED）
     * @return 扫描结果
     */
    public static Result scan(List<Path> jars, String loader, NameMapper mapper,
                              Map<String, ClassHierarchy.Node> base) {
        Stats stats = new Stats();
        List<TransformRequest> requests = new ArrayList<>();
        List<MixinInjection> injections = new ArrayList<>();
        Map<String, Path> modJars = new LinkedHashMap<>();
        Map<String, String> modVersions = new LinkedHashMap<>();

        Set<String> modClasses = collectModClasses(jars, stats);

        for (Path jar : jars) {
            stats.jars++;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                String modId = readModId(zip, jar);
                List<ConfigSource> configs = collectSources(zip, modId, loader, stats);
                if (configs.isEmpty()) {
                    continue;
                }
                stats.modsWithConfigs++;
                modJars.putIfAbsent(modId, jar);
                modVersions.putIfAbsent(modId, readModVersion(zip));
                int before = requests.size();
                for (ConfigSource source : configs) {
                    // 内嵌模组有自己的 id，审批单按它汇总，jar 仍记外层 jar
                    modJars.putIfAbsent(source.modId, jar);
                    modVersions.putIfAbsent(source.modId,
                            readNestedModVersion(source));
                    scanConfig(source, loader, mapper, base,
                            modClasses, requests, injections, stats);
                }
                if (requests.size() == before) {
                    // 有清单但没有任何请求：要么只声明了服务端混入，要么配置里没有目标
                    stats.modsWithoutRequests++;
                    stats.sample("配置未产生请求: " + modId);
                }
            } catch (IOException e) {
                // 读不开模组 jar 意味着它的混入整份丢失，不能当作"没有配置"
                throw new IllegalStateException(
                        "扫描模组 jar 失败: " + jar.getFileName() + "（" + e.getMessage() + "）", e);
            }
        }
        return new Result(requests, stats, modJars, modVersions, injections);
    }

    /**
     * 一份配置及其条目读取来源
     *
     * 外层 jar 的配置直接从 ZipFile 读；内嵌 jar（Fabric 的 jar-in-jar、
     * Forge 的 jarjar）的配置从已读进内存的条目表读，两者的混入类也都在
     * 同一来源里，保证"配置 + 混入类"成套解析。
     */
    private static final class ConfigSource {

        /** 配置条目名，作为运行期登记名 */
        final String configName;
        /** 这份配置所属的模组 id */
        final String modId;
        /** 外层 jar，内嵌来源时用来兜底（内嵌配置偶尔引用外层资源） */
        final ZipFile zip;
        /** 内嵌条目表；外层配置时为 null */
        final Map<String, byte[]> entries;

        ConfigSource(String configName, String modId, ZipFile zip,
                     Map<String, byte[]> entries) {
            this.configName = configName;
            this.modId = modId;
            this.zip = zip;
            this.entries = entries;
        }

        /**
         * 读一个条目的字节
         *
         * @param name 条目名
         * @return 字节；没有返回 null
         */
        byte[] bytes(String name) {
            if (entries != null) {
                byte[] bytes = entries.get(name);
                if (bytes != null) {
                    return bytes;
                }
            }
            return readBytes(zip, name);
        }

        /**
         * 读一个条目的文本
         *
         * @param name 条目名
         * @return 文本；没有返回 null
         */
        String text(String name) {
            byte[] bytes = bytes(name);
            return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * 收集外层 jar 与内嵌 jar 里的全部 mixin 配置
     *
     * fabric-api 这类聚合 jar 的配置全住在 META-INF/jars 的子模块里，
     * 只扫外层会把整家的目标漏掉（审批单里 Fabic 目标只剩个位数），
     * 因此这里与 collectConfigNames 保持同一递归口径。
     *
     * @param zip     外层 jar
     * @param outerId 外层模组 id
     * @param loader  房间加载器键，用来剔除别的加载器变体
     * @param stats   统计
     * @return 配置来源列表，按外层 → 内嵌顺序，配置名去重
     */
    private static List<ConfigSource> collectSources(ZipFile zip, String outerId,
                                                     String loader, Stats stats) {
        List<ConfigSource> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        for (String name : collectConfigs(zip, loader, stats)) {
            if (seen.add(name)) {
                sources.add(new ConfigSource(name, outerId, zip, null));
            }
        }

        NestedJars.Result nested;
        try {
            nested = NestedJars.load(zip);
        } catch (IOException e) {
            // 内嵌 jar 读不出来会导致这批模组的混入整份丢失，不能当作"没有"
            throw new IllegalStateException(
                    "读取内嵌 jar 失败: " + zip.getName() + "（" + e.getMessage() + "）", e);
        }
        for (NestedJars.NestedJar child : nested.jars) {
            String childId = child.modId.isEmpty() ? outerId : child.modId;
            for (String name : collectNestedConfigs(child, loader, stats)) {
                if (seen.add(name)) {
                    sources.add(new ConfigSource(name, childId, zip, child.entries));
                }
            }
        }
        return sources;
    }

    /**
     * 收集一个内嵌 jar 里的 mixin 配置路径
     *
     * @param child  内嵌 jar
     * @param loader 房间加载器键
     * @param stats  统计
     * @return 配置路径列表，已排序
     */
    private static List<String> collectNestedConfigs(NestedJars.NestedJar child,
                                                     String loader, Stats stats) {
        String platform = platformOf(child.entries);
        if (!matchesRoom(loader, platform)) {
            // 子模块是另一家的变体（如 Forge 房间里的 fabric 子 jar），
            // 它的配置对本房间没有意义，剔除不影响功能
            return List.of();
        }
        Set<String> configs = new LinkedHashSet<>();

        // 1. 内嵌模组自己的 fabric.mod.json 声明的 mixins，
        //    只在 Fabric 侧房间采用；Forge 房间里的同名声明属于另一家变体
        byte[] manifestBytes = child.entries.get(FABRIC_MOD_JSON);
        if (manifestBytes != null && acceptsFabricDeclaration(loader)) {
            try {
                Map<String, Object> root = Json.asObject(
                        Json.parse(new String(manifestBytes, StandardCharsets.UTF_8)));
                for (Object item : Json.array(root, "mixins")) {
                    if (item instanceof String && !((String) item).isEmpty()
                            && configs.add((String) item)) {
                        stats.sourceFabric++;
                    }
                }
            } catch (RuntimeException e) {
                // 清单格式不对时靠文件名发现兜底，不影响功能
                stats.sample("内嵌清单解析失败: " + child.path);
            }
        }

        // 2. 内嵌 jar 内的配置文件名，与运行期登记口径一致；
        //    文件名带另一家标记的（taczt.fabric.mixins.json）按房间剔除
        for (String name : child.entries.keySet()) {
            if (!isMixinConfigName(name) || isForeignVariant(loader, name)) {
                continue;
            }
            if (configs.add(name)) {
                stats.sourceFile++;
            }
        }

        List<String> sorted = new ArrayList<>(configs);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * 列出若干 jar 声明的 Mixin 配置名
     *
     * 文档依据：11 号文档 3.3 节（配置来源四路合并）
     *
     * 用途：运行期把这些名字登记给 Mixin 引擎。只读清单与文件名，
     * 不解析配置内容、不读混入类，因此比 scan 便宜得多。
     *
     * 内嵌 jar 里的配置文件同样列出（fabric-api 的配置就住在
     * META-INF/jars 下的子模块里），由环境加载器的资源查找负责读取。
     *
     * @param jars 模组 jar
     * @return 配置名列表，已排序去重
     */
    public static List<String> collectConfigNames(List<Path> jars) {
        return collectConfigNames(jars, null);
    }

    /**
     * 列出若干 jar 声明的 Mixin 配置名，并按房间剔除别的加载器变体
     *
     * 文档依据：11 号文档 3.3 节（配置来源四路合并）、2.6 节（路线甲兼容层）
     *
     * 为什么要按房间过滤：
     *   · 通用 jar 里经常同时带 fabric / forge / neoforge 三份配置，
     *     在 Forge 房间里登记 fabric 变体，Mixin 初始化必然失败
     *   · 这些失败不影响本房间功能（那份配置本来就不该用），
     *     但会掩盖真正的失败，所以从源头剔除而不是运行期吞掉
     *
     * @param jars   模组 jar
     * @param loader 房间加载器键；为空表示不过滤
     * @return 配置名列表，已排序去重
     * @throws IllegalStateException jar 读不开（混入整份丢失，不能当作没有）
     */
    public static List<String> collectConfigNames(List<Path> jars, String loader) {
        Set<String> names = new LinkedHashSet<>();
        Stats ignored = new Stats();
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                names.addAll(collectConfigs(zip, loader, ignored));
                NestedJars.Result nested = NestedJars.load(zip);
                for (NestedJars.NestedJar child : nested.jars) {
                    names.addAll(collectNestedConfigs(child, loader, ignored));
                }
            } catch (IOException e) {
                throw new IllegalStateException(
                        "读取模组 jar 失败: " + jar.getFileName() + "（" + e.getMessage() + "）", e);
            }
        }
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * 条目名是否是 mixin 配置
     *
     * @param name 条目名
     * @return 是返回 true
     */
    private static boolean isMixinConfigName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json");
    }

    /**
     * 判断一个 jar 属于哪家
     *
     * @param zip 外层 jar
     * @return fabric / forge / neoforge / mixed / unknown
     */
    private static String platformOf(ZipFile zip) {
        return platformOf(zip.getEntry(FABRIC_MOD_JSON) != null,
                zip.getEntry(NEOFORGE_TOML) != null,
                zip.getEntry(FORGE_TOML) != null);
    }

    /**
     * 判断一个内嵌 jar 属于哪家
     *
     * @param entries 内嵌条目表
     * @return fabric / forge / neoforge / mixed / unknown
     */
    private static String platformOf(Map<String, byte[]> entries) {
        return platformOf(entries.containsKey(FABRIC_MOD_JSON),
                entries.containsKey(NEOFORGE_TOML),
                entries.containsKey(FORGE_TOML));
    }

    /**
     * 按清单文件判断平台
     *
     * @param fabric  有 fabric.mod.json
     * @param neoforge 有 neoforge.mods.toml
     * @param forge   有 mods.toml
     * @return 平台键
     */
    private static String platformOf(boolean fabric, boolean neoforge, boolean forge) {
        int kinds = (fabric ? 1 : 0) + (neoforge ? 1 : 0) + (forge ? 1 : 0);
        if (kinds == 0) {
            return "unknown";
        }
        if (kinds > 1) {
            return "mixed";
        }
        return fabric ? "fabric" : neoforge ? "neoforge" : "forge";
    }

    /**
     * jar 的平台是否属于这个房间
     *
     * @param loader   房间加载器键；为空不过滤
     * @param platform jar 平台
     * @return 属于返回 true
     */
    private static boolean matchesRoom(String loader, String platform) {
        if (loader == null || "newfog".equalsIgnoreCase(loader)) {
            return true;
        }
        if ("mixed".equals(platform) || "unknown".equals(platform)) {
            return true;
        }
        return loader.equalsIgnoreCase(platform);
    }

    /**
     * 这个房间是否采用 fabric.mod.json 的 mixins 声明
     *
     * @param loader 房间加载器键
     * @return 采用返回 true
     */
    private static boolean acceptsFabricDeclaration(String loader) {
        return loader == null || "fabric".equalsIgnoreCase(loader)
                || "newfog".equalsIgnoreCase(loader);
    }

    /**
     * 这个房间是否采用 Forge 系声明（mods.toml / 清单属性）
     *
     * @param loader 房间加载器键
     * @return 采用返回 true
     */
    private static boolean acceptsForgeDeclaration(String loader) {
        return loader == null || "forge".equalsIgnoreCase(loader)
                || "neoforge".equalsIgnoreCase(loader)
                || "newfog".equalsIgnoreCase(loader);
    }

    /**
     * 配置名是否带另一家加载器的标记
     *
     * 用于剔除通用 jar 里的其它变体配置（taczt.fabric.mixins.json）。
     *
     * @param loader     房间加载器键；为空不过滤
     * @param configName 配置名
     * @return 是另一家的返回 true
     */
    private static boolean isForeignVariant(String loader, String configName) {
        if (loader == null || "newfog".equalsIgnoreCase(loader)) {
            return false;
        }
        String lower = configName.toLowerCase(Locale.ROOT);
        if ("fabric".equalsIgnoreCase(loader)) {
            return hasMarker(lower, "forge") || hasMarker(lower, "neoforge");
        }
        if ("neoforge".equalsIgnoreCase(loader)) {
            return hasMarker(lower, "fabric") || hasMarker(lower, "forge");
        }
        return hasMarker(lower, "fabric") || hasMarker(lower, "neoforge");
    }

    /**
     * 文件名里是否带某个加载器标记
     *
     * @param lower  小写文件名
     * @param marker 标记，如 fabric
     * @return 带返回 true
     */
    private static boolean hasMarker(String lower, String marker) {
        return lower.matches(".*(^|[._/-])" + marker + "([._/-]|$).*")
                || lower.startsWith(marker + ".") || lower.startsWith(marker + "-")
                || lower.contains("." + marker + ".") || lower.contains("_" + marker + ".")
                || lower.contains("-" + marker + ".");
    }

    /**
     * 扫描一份配置
     *
     * @param source      配置与条目读取来源（外层或内嵌 jar）
     * @param loader      加载器键
     * @param mapper      名字翻译器
     * @param base        基线层级
     * @param modClasses  模组集合提供的类名
     * @param requests    输出：请求
     * @param injections  输出：方法级修改点
     * @param stats       统计
     */
    private static void scanConfig(ConfigSource source, String loader, NameMapper mapper,
                                   Map<String, ClassHierarchy.Node> base,
                                   Set<String> modClasses, List<TransformRequest> requests,
                                   List<MixinInjection> injections, Stats stats) {
        String configEntry = source.configName;
        String modId = source.modId;
        String json = source.text(configEntry);
        if (json == null) {
            stats.configsUnparsed++;
            stats.sample("配置读不到: " + modId + " " + configEntry);
            return;
        }
        MixinConfig config = MixinConfig.parse(configEntry, json);
        if (config == null) {
            stats.configsUnparsed++;
            stats.sample("配置解析失败: " + modId + " " + configEntry);
            return;
        }

        stats.configs++;
        stats.serverSkipped += config.serverClasses.size();

        for (String className : config.classes) {
            stats.mixinClasses++;
            String path = className.replace('.', '/') + ".class";
            byte[] bytes = source.bytes(path);
            if (bytes == null) {
                stats.classesMissing++;
                stats.sample("混入类缺失: " + modId + " " + className);
                continue;
            }

            MixinTargetReader.Result mixin = MixinTargetReader.read(bytes);
            if (!mixin.annotated) {
                stats.classesWithoutAnnotation++;
                stats.sample("缺少 @Mixin 注解: " + modId + " " + className);
                continue;
            }
            stats.annotatedClasses++;

            if (mixin.targets.isEmpty()) {
                stats.classesWithoutTarget++;
                stats.sample("没有目标类: " + modId + " " + className);
                continue;
            }

            for (String target : mixin.targets) {
                stats.targets++;
                Resolution resolution = resolve(target, mapper, base, modClasses);
                if (resolution.verdict == TransformVerdict.APPROVED) {
                    stats.approved++;
                    // 只收集能落到基线的修改点，避免把无效目标带进冲突裁决
                    injections.addAll(MixinInjectionReader.read(bytes, modId, loader,
                            className.replace('.', '/'), resolution.targetClass));
                } else if (resolution.verdict == TransformVerdict.UNVERIFIED) {
                    stats.unverified++;
                    stats.sample("无法验证: " + modId + " " + className + " → " + target);
                } else {
                    stats.reject(resolution.category);
                    stats.sample("拒绝: " + modId + " " + className + " → "
                            + target + "（" + resolution.reason + "）");
                }

                requests.add(new TransformRequest(
                        modId + '#' + configEntry + '#' + className + '#' + requests.size(),
                        modId, loader, TransformKind.MIXIN,
                        resolution.targetClass, "", configEntry, config.priority,
                        configEntry, List.of(), resolution.verdict, resolution.reason));
            }
        }
    }

    /**
     * 解析一个目标类
     *
     * @param target     混入目标（模组命名空间的内部名）
     * @param mapper     名字翻译器，可为空
     * @param base       基线层级，可为空
     * @param modClasses 模组集合提供的类名
     * @return 解析结果
     */
    private static Resolution resolve(String target, NameMapper mapper,
                                      Map<String, ClassHierarchy.Node> base,
                                      Set<String> modClasses) {
        if (base == null) {
            return new Resolution(target, TransformVerdict.UNVERIFIED,
                    "没有基线层级，无法校验", "缺基线");
        }
        if (base.containsKey(target)) {
            return new Resolution(target, TransformVerdict.APPROVED, "", "");
        }

        String mapped = mapper == null ? null : mapper.mapClass(target);
        if (mapped != null && base.containsKey(mapped)) {
            return new Resolution(mapped, TransformVerdict.APPROVED, "", "");
        }
        if (modClasses.contains(target)) {
            return new Resolution(target, TransformVerdict.APPROVED, "", "");
        }
        // M06-017 修复：mapped 落在其他模组的类集合里也按跨模组目标放行——
        // 与上面"原名在模组集合"分支同口径，此前这种边缘被当成"映射后
        // 不在基线"拒绝，混入别的模组类名（带映射命名空间差异）会误伤
        if (mapped != null && modClasses.contains(mapped)) {
            return new Resolution(mapped, TransformVerdict.APPROVED, "", "");
        }
        if (mapped != null) {
            return new Resolution(target, TransformVerdict.REJECTED,
                    "映射到 " + mapped + "，但基线里没有", "映射后不在基线");
        }
        return new Resolution(target, TransformVerdict.REJECTED,
                "目标类不在基线，也不在模组集合", "无映射且不在模组集合");
    }

    /**
     * 一个目标的解析结果
     */
    private static final class Resolution {

        /** 落地到运行时命名空间的类名 */
        final String targetClass;
        /** 裁决 */
        final TransformVerdict verdict;
        /** 原因 */
        final String reason;
        /** 原因分类 */
        final String category;

        Resolution(String targetClass, TransformVerdict verdict, String reason,
                   String category) {
            this.targetClass = targetClass;
            this.verdict = verdict;
            this.reason = reason;
            this.category = category;
        }
    }

    // ------------------------------------------------------------------
    // jar 读取
    // ------------------------------------------------------------------

    /**
     * 收集所有模组 jar 提供的类名
     *
     * 用于判定"目标由模组提供"：混入别的模组是合法用法，不能因为基线里没有就拒绝。
     *
     * @param jars 模组 jar
     * @return 类内部名集合
     */
    private static Set<String> collectModClasses(List<Path> jars, Stats stats) {
        Set<String> classes = new LinkedHashSet<>();
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.endsWith(".class")) {
                        classes.add(name.substring(0, name.length() - ".class".length()));
                    }
                }
                // 内嵌 jar 里的类同样属于"模组集合"（Fabric 的 jar-in-jar）
                NestedJars.Result nested = NestedJars.load(zip);
                stats.nestedJars += nested.jars.size();
                for (NestedJars.NestedJar child : nested.jars) {
                    for (String name : child.entries.keySet()) {
                        if (name.endsWith(".class")) {
                            classes.add(name.substring(0, name.length() - ".class".length()));
                            stats.nestedClasses++;
                        }
                    }
                }
            } catch (IOException e) {
                // 读不开 jar 会让"目标由模组提供"的判断失真，直接炸
                throw new IllegalStateException(
                        "读取模组 jar 失败: " + jar.getFileName() + "（" + e.getMessage() + "）", e);
            }
        }
        return classes;
    }

    /**
     * 收集一个 jar 里的 mixin 配置路径
     *
     * 按房间剔除另一家的声明：Forge 房间不采用 fabric.mod.json 的 mixins
     * （通用 jar 里那份属于 Fabric 变体），带 fabric / neoforge 标记的
     * 文件名同样剔除。这些配置对本房间没有意义，剔除不影响功能。
     *
     * @param zip    外层 jar
     * @param loader 房间加载器键；为空不过滤
     * @param stats  统计（按来源累加）
     * @return 配置路径列表，已去重并按文件名排序
     */
    private static List<String> collectConfigs(ZipFile zip, String loader, Stats stats) {
        String platform = platformOf(zip);
        if (!matchesRoom(loader, platform)) {
            return List.of();
        }
        Set<String> configs = new LinkedHashSet<>();

        // 1. fabric.mod.json 的 mixins 字段
        if (acceptsFabricDeclaration(loader)) {
            String fabricJson = readText(zip, FABRIC_MOD_JSON);
            if (fabricJson != null) {
                try {
                    Map<String, Object> root = Json.asObject(Json.parse(fabricJson));
                    for (Object item : Json.array(root, "mixins")) {
                        if (item instanceof String && !((String) item).isEmpty()) {
                            configs.add((String) item);
                            stats.sourceFabric++;
                        }
                    }
                } catch (RuntimeException e) {
                    // 清单格式不对时靠文件名发现兜底，不影响功能
                }
            }
        }

        // 2. jar 内的配置文件名
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            if (!isMixinConfigName(name) || isForeignVariant(loader, name)) {
                continue;
            }
            if (configs.add(name)) {
                stats.sourceFile++;
            }
        }

        // 3. Forge / NeoForge 的 [[mixins]] 配置
        if (acceptsForgeDeclaration(loader)) {
            for (String toml : new String[]{FORGE_TOML, NEOFORGE_TOML}) {
                String text = readText(zip, toml);
                if (text == null) {
                    continue;
                }
                Matcher matcher = TOML_MIXIN_CONFIG.matcher(text);
                while (matcher.find()) {
                    String declared = matcher.group(1);
                    // 通用 jar 的 mods.toml 会把三家变体一起声明（tacz 就是），
                    // 别的加载器的变体不能进本房间，否则必然初始化失败
                    if (isForeignVariant(loader, declared)) {
                        continue;
                    }
                    if (configs.add(declared)) {
                        stats.sourceToml++;
                    }
                }
            }

            // 4. 清单属性 MixinConfigs，逗号分隔
            String manifest = readManifestMixinConfigs(zip);
            if (manifest != null) {
                for (String part : manifest.split(",")) {
                    String name = part.trim();
                    if (name.isEmpty() || isForeignVariant(loader, name)) {
                        continue;
                    }
                    if (configs.add(name)) {
                        stats.sourceManifest++;
                    }
                }
            }
        }

        return configs.stream().sorted().collect(Collectors.toList());
    }

    /**
     * 读清单属性 MixinConfigs
     *
     * @param zip 外层 jar
     * @return 属性值；没有返回 null
     */
    private static String readManifestMixinConfigs(ZipFile zip) {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            Manifest manifest = new Manifest(in);
            return manifest.getMainAttributes().getValue(MANIFEST_MIXIN_CONFIGS);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 读模组 id
     *
     * @param zip 外层 jar
     * @param jar jar 路径
     * @return fabric.mod.json 的 id；读不到时用文件名
     */
    private static String readModId(ZipFile zip, Path jar) {
        String json = readText(zip, FABRIC_MOD_JSON);
        if (json != null) {
            try {
                Map<String, Object> root = Json.asObject(Json.parse(json));
                String id = Json.string(root, "id", "");
                if (!id.isEmpty()) {
                    return id;
                }
            } catch (RuntimeException e) {
                // 落到文件名兜底
            }
        }
        String name = jar.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 读外层模组的版本（M06-002：进审批单与指纹）
     *
     * 双路：fabric.mod.json 的 version 字段 → mods.toml / neoforge.mods.toml
     * 的 version= 行；都读不到返回空串（指纹按空版本参与摘要，不猜）
     */
    private static String readModVersion(ZipFile zip) {
        String json = readText(zip, FABRIC_MOD_JSON);
        if (json != null) {
            try {
                Map<String, Object> root = Json.asObject(Json.parse(json));
                String version = Json.string(root, "version", "");
                if (!version.isEmpty()) {
                    return version;
                }
            } catch (RuntimeException e) {
                // 清单格式不对，落到 toml 路径
            }
        }
        for (String toml : new String[]{FORGE_TOML, NEOFORGE_TOML}) {
            String text = readText(zip, toml);
            if (text == null) {
                continue;
            }
            for (String line : text.split("\n", -1)) {
                String trimmed = line.trim();
                if (trimmed.startsWith("version")) {
                    Matcher matcher = TOML_ASSIGN_VERSION.matcher(trimmed);
                    if (matcher.matches()) {
                        return matcher.group(1).trim();
                    }
                }
            }
        }
        return "";
    }

    /**
     * 读内嵌模组的版本（M06-002）：内嵌条目表里查 fabric.mod.json 的
     * version 字段；内嵌清单缺失或读不到时返回空串
     */
    private static String readNestedModVersion(ConfigSource source) {
        if (source.entries == null) {
            return "";
        }
        byte[] manifest = source.entries.get(FABRIC_MOD_JSON);
        if (manifest == null) {
            return "";
        }
        try {
            Map<String, Object> root = Json.asObject(
                    Json.parse(new String(manifest, StandardCharsets.UTF_8)));
            return Json.string(root, "version", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 读 jar 内一个文本条目
     *
     * @param zip  外层 jar
     * @param name 条目名
     * @return 文本；不存在返回 null
     */
    private static String readText(ZipFile zip, String name) {
        byte[] bytes = readBytes(zip, name);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 读 jar 内一个条目的字节
     *
     * @param zip  外层 jar
     * @param name 条目名
     * @return 字节；不存在返回 null
     */
    private static byte[] readBytes(ZipFile zip, String name) {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        } catch (IOException e) {
            // M06-012 修复：条目存在但读不出（jar 局部损坏）不再静默等同
            // 于缺失——两者在扫描结果里要能区分：缺失是正常剔除，读不出
            // 意味着这个配置可能丢了一半内容，必须可见
            System.err.println("[NewFog] 警告: jar 条目读取失败（存在但不可读）: "
                    + name + "（" + e + "）");
            return null;
        }
    }
}
