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
        /** 方法级修改点，供 ConflictDetector 裁决 */
        public final List<MixinInjection> injections;

        Result(List<TransformRequest> requests, Stats stats, Map<String, Path> modJars,
               List<MixinInjection> injections) {
            this.requests = List.copyOf(requests);
            this.stats = stats;
            this.modJars = Map.copyOf(modJars);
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

        Set<String> modClasses = collectModClasses(jars, stats);

        for (Path jar : jars) {
            stats.jars++;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                String modId = readModId(zip, jar);
                List<String> configs = collectConfigs(zip, stats);
                if (configs.isEmpty()) {
                    continue;
                }
                stats.modsWithConfigs++;
                modJars.putIfAbsent(modId, jar);
                int before = requests.size();
                for (String configEntry : configs) {
                    scanConfig(zip, jar, modId, loader, configEntry, mapper, base,
                            modClasses, requests, injections, stats);
                }
                if (requests.size() == before) {
                    // 有清单但没有任何请求：要么只声明了服务端混入，要么配置里没有目标
                    stats.modsWithoutRequests++;
                    stats.sample("配置未产生请求: " + modId);
                }
            } catch (IOException e) {
                stats.sample("读取失败: " + jar.getFileName() + "，" + e.getMessage());
            }
        }
        return new Result(requests, stats, modJars, injections);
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
        Set<String> names = new LinkedHashSet<>();
        Stats ignored = new Stats();
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                names.addAll(collectConfigs(zip, ignored));
                NestedJars.Result nested = NestedJars.load(zip);
                for (NestedJars.NestedJar child : nested.jars) {
                    for (String entry : child.entries.keySet()) {
                        String lower = entry.toLowerCase(Locale.ROOT);
                        if (lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json")) {
                            names.add(entry);
                        }
                    }
                }
            } catch (IOException e) {
                // 单个 jar 读失败由调用方的加载日志体现，这里不阻断
            }
        }
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * 扫描一份配置
     *
     * @param zip         外层 jar
     * @param jar         外层 jar 路径（日志用）
     * @param modId       模组 id
     * @param loader      加载器键
     * @param configEntry 配置路径
     * @param mapper      名字翻译器
     * @param base        基线层级
     * @param modClasses  模组集合提供的类名
     * @param requests    输出：请求
     * @param injections  输出：方法级修改点
     * @param stats       统计
     */
    private static void scanConfig(ZipFile zip, Path jar, String modId, String loader,
                                   String configEntry, NameMapper mapper,
                                   Map<String, ClassHierarchy.Node> base,
                                   Set<String> modClasses, List<TransformRequest> requests,
                                   List<MixinInjection> injections, Stats stats) {
        String json = readText(zip, configEntry);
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
            byte[] bytes = readBytes(zip, path);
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
                // 单个 jar 读失败已在外层计数，这里只跳过
            }
        }
        return classes;
    }

    /**
     * 收集一个 jar 里的 mixin 配置路径
     *
     * @param zip   外层 jar
     * @param stats 统计（按来源累加）
     * @return 配置路径列表，已去重并按文件名排序
     */
    private static List<String> collectConfigs(ZipFile zip, Stats stats) {
        Set<String> configs = new LinkedHashSet<>();

        // 1. fabric.mod.json 的 mixins 字段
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
                // 清单格式不对由扫描阶段计数，这里不阻断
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
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json")) {
                if (configs.add(name)) {
                    stats.sourceFile++;
                }
            }
        }

        // 3. Forge / NeoForge 的 [[mixins]] 配置
        for (String toml : new String[]{FORGE_TOML, NEOFORGE_TOML}) {
            String text = readText(zip, toml);
            if (text == null) {
                continue;
            }
            Matcher matcher = TOML_MIXIN_CONFIG.matcher(text);
            while (matcher.find()) {
                if (configs.add(matcher.group(1))) {
                    stats.sourceToml++;
                }
            }
        }

        // 4. 清单属性 MixinConfigs，逗号分隔
        String manifest = readManifestMixinConfigs(zip);
        if (manifest != null) {
            for (String part : manifest.split(",")) {
                String name = part.trim();
                if (!name.isEmpty() && configs.add(name)) {
                    stats.sourceManifest++;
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
            return null;
        }
    }
}
