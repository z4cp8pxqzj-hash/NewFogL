package com.newfogl.loader.preflight;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.version.ModVersion;
import com.newfogl.loader.version.VersionPredicate;
import com.newfogl.loader.version.VersionStyle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MultiVersionReport - 多版本冲突报告
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.2 节
 *
 * 职责：
 *   · 收集同一加载器下同 modid 的全部重复版本
 *   · 找出声明了该 modid 的依赖方及其版本区间
 *   · 逐个候选判断能否满足依赖方，并给出推荐保留项
 *   · 输出启动器可读取的 JSON 报告
 *
 * 不负责：
 *   · 中止启动（由 MultiVersionChecker 抛 FatalArbitrationError）
 *   · 改名或删除文件（由启动器在玩家确认后执行）
 *   · 跨加载器重复（由 DuplicateChecker 负责）
 *
 * 推荐规则：
 *   · 先找满足全部硬依赖方区间的候选，取版本最高者
 *   · 没有候选满足全部时，取满足硬依赖方数量最多者，再取版本最高者
 *   · 没有硬依赖方时，直接取版本最高者
 *   · 软依赖只展示区间，不参与"是否满足全部"的判定
 *
 * 被依赖：
 *   · MultiVersionChecker - 红线1
 */
public final class MultiVersionReport {

    /** 报告文件名，启动器按同名文件读取 */
    public static final String FILE_NAME = "multi-version-report.json";

    /** 当前报告结构版本 */
    private static final int SCHEMA_VERSION = 1;

    private final List<Conflict> conflicts;

    private MultiVersionReport(List<Conflict> conflicts) {
        this.conflicts = conflicts;
    }

    /**
     * 收集全部多版本冲突
     *
     * @param mods 所有已解析的模组
     * @return 报告对象；没有冲突时 {@link #isEmpty()} 为 true
     */
    public static MultiVersionReport collect(List<ModDescriptor> mods) {
        Map<String, List<ModDescriptor>> groups = new LinkedHashMap<>();

        for (ModDescriptor mod : mods) {
            if (mod == null || mod.getModId() == null || mod.getModId().isEmpty()) {
                continue;
            }
            String key = mod.getLoaderType().name() + ":" + mod.getModId();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(mod);
        }

        List<Conflict> conflicts = new ArrayList<>();
        for (List<ModDescriptor> group : groups.values()) {
            if (group.size() > 1) {
                conflicts.add(buildConflict(mods, group));
            }
        }
        return new MultiVersionReport(conflicts);
    }

    /**
     * 是否存在多版本冲突
     *
     * @return 存在返回 true
     */
    public boolean isEmpty() {
        return conflicts.isEmpty();
    }

    /**
     * 全部冲突组
     *
     * @return 只读列表
     */
    public List<Conflict> getConflicts() {
        return Collections.unmodifiableList(conflicts);
    }

    /**
     * 写报告到缓存目录
     *
     * @param cacheDir 缓存目录
     * @param instance 实例名，可为空
     * @return 报告文件路径
     * @throws IOException 创建目录或写文件失败
     */
    public Path write(Path cacheDir, String instance) throws IOException {
        Files.createDirectories(cacheDir);
        Path file = cacheDir.resolve(FILE_NAME);
        Files.writeString(file, toJson(instance), StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 生成给玩家看的摘要
     *
     * @return 形如"检测到 1 组重复版本：geckolib（4.7.2、4.8.3）"
     */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("检测到 ").append(conflicts.size()).append(" 组重复版本：");

        for (int i = 0; i < conflicts.size(); i++) {
            if (i > 0) {
                sb.append("；");
            }
            Conflict conflict = conflicts.get(i);
            sb.append(conflict.modId).append("（");
            for (int j = 0; j < conflict.candidates.size(); j++) {
                if (j > 0) {
                    sb.append("、");
                }
                sb.append(emptyToUnknown(conflict.candidates.get(j).version));
            }
            sb.append("）");
        }

        sb.append("。请在启动器中确认要保留的版本。");
        return sb.toString();
    }

    /**
     * 冲突组涉及的全部 jar 文件名
     *
     * @return jar 文件名列表
     */
    public List<String> affectedJarFiles() {
        List<String> names = new ArrayList<>();
        for (Conflict conflict : conflicts) {
            for (Candidate candidate : conflict.candidates) {
                names.add(candidate.jarFile);
            }
        }
        return names;
    }

    /**
     * 构造一个冲突组
     *
     * @param all   全部模组
     * @param group 同加载器同 modid 的候选
     * @return 冲突组
     */
    private static Conflict buildConflict(List<ModDescriptor> all,
                                          List<ModDescriptor> group) {
        ModDescriptor first = group.get(0);
        VersionStyle style = versionStyle(first.getLoaderType());

        Conflict conflict = new Conflict();
        conflict.loader = first.getLoaderType().name();
        conflict.loaderLabel = first.getLoaderType().getLabel();
        conflict.modId = first.getModId();
        conflict.displayName = first.getDisplayName() == null
                ? ""
                : first.getDisplayName();

        // 1. 找出同一加载器下声明了这个 modid 的依赖方
        List<Dependent> dependents = new ArrayList<>();
        for (ModDescriptor mod : all) {
            if (mod.getLoaderType() != first.getLoaderType()) {
                continue;
            }
            if (first.getModId().equals(mod.getModId())) {
                continue;
            }
            collectDependents(mod, first.getModId(), dependents);
        }
        conflict.dependents = dependents;

        // 2. 候选按版本从高到低排序，版本相同时按文件名稳定排序
        List<ModDescriptor> sorted = new ArrayList<>(group);
        sorted.sort((left, right) -> {
            int compare = ModVersion.parse(right.getVersion(), style)
                    .compareTo(ModVersion.parse(left.getVersion(), style));
            if (compare != 0) {
                return compare;
            }
            return safe(left.getJarFileName()).compareTo(safe(right.getJarFileName()));
        });

        int requiredCount = 0;
        for (Dependent dependent : dependents) {
            if (dependent.mandatory) {
                requiredCount++;
            }
        }

        // 3. 逐个候选判断是否满足依赖方
        List<Candidate> candidates = new ArrayList<>();
        int maxSatisfied = -1;

        for (ModDescriptor mod : sorted) {
            Candidate candidate = new Candidate();
            candidate.jarFile = safe(mod.getJarFileName());
            candidate.jarPath = mod.getJarPath() == null
                    ? ""
                    : mod.getJarPath().toAbsolutePath().toString();
            candidate.version = safe(mod.getVersion());
            candidate.requiredCount = requiredCount;
            candidate.unsatisfied = new ArrayList<>();

            int satisfied = 0;
            for (Dependent dependent : dependents) {
                boolean matched = VersionPredicate.matches(
                        mod.getVersion(),
                        dependent.range,
                        versionStyle(dependent.loaderTag));

                if (!dependent.mandatory) {
                    continue;
                }
                if (matched) {
                    satisfied++;
                } else {
                    candidate.unsatisfied.add(dependent.modId
                            + " 需要 " + dependent.range);
                }
            }

            candidate.satisfiedCount = satisfied;
            candidate.satisfiesAll = requiredCount == 0 || satisfied == requiredCount;
            maxSatisfied = Math.max(maxSatisfied, satisfied);

            candidates.add(candidate);
        }

        // 4. 先找满足全部硬依赖的候选，再退到满足数量最多的候选
        Candidate recommended = null;
        for (Candidate candidate : candidates) {
            if (candidate.satisfiesAll) {
                recommended = candidate;
                break;
            }
        }
        if (recommended == null) {
            for (Candidate candidate : candidates) {
                if (candidate.satisfiedCount == maxSatisfied) {
                    recommended = candidate;
                    break;
                }
            }
        }
        if (recommended == null && !candidates.isEmpty()) {
            recommended = candidates.get(0);
        }
        if (recommended != null) {
            recommended.recommended = true;
        }

        conflict.candidates = candidates;
        conflict.recommendedJar = recommended == null ? "" : recommended.jarFile;
        conflict.recommendedReason = buildReason(recommended, dependents, requiredCount);

        // 5. 标记推荐版本是否满足每个依赖方的区间
        for (Dependent dependent : dependents) {
            dependent.recommendedSatisfies = recommended != null
                    && VersionPredicate.matches(
                            recommended.version,
                            dependent.range,
                            versionStyle(dependent.loaderTag));
        }

        return conflict;
    }

    /**
     * 收集单个模组对目标 modid 的依赖
     *
     * @param mod       声明方
     * @param targetId  目标 modid
     * @param dependents 输出列表
     */
    private static void collectDependents(ModDescriptor mod,
                                          String targetId,
                                          List<Dependent> dependents) {
        boolean hasHard = false;
        for (Dependency dependency : mod.getHardDeps()) {
            if (targetId.equals(dependency.getModId())) {
                dependents.add(buildDependent(mod, dependency));
                hasHard = true;
            }
        }

        // 同一模组已经把目标列为硬依赖时，不再重复统计软依赖
        if (hasHard) {
            return;
        }
        for (Dependency dependency : mod.getSoftDeps()) {
            if (targetId.equals(dependency.getModId())) {
                dependents.add(buildDependent(mod, dependency));
            }
        }
    }

    /**
     * 构造依赖方条目
     *
     * @param mod        声明方
     * @param dependency 依赖声明
     * @return 依赖方条目
     */
    private static Dependent buildDependent(ModDescriptor mod, Dependency dependency) {
        Dependent dependent = new Dependent();
        dependent.modId = safe(mod.getModId());
        dependent.displayName = mod.getDisplayName() == null
                ? ""
                : mod.getDisplayName();
        dependent.jarFile = safe(mod.getJarFileName());
        dependent.range = decodeUnicode(dependency.getVersionRange());
        if (dependent.range == null || dependent.range.isEmpty()) {
            dependent.range = "*";
        }
        dependent.mandatory = dependency.isMandatory();
        dependent.loaderTag = mod.getLoaderType();
        return dependent;
    }

    /**
     * 生成推荐理由
     *
     * @param recommended   推荐候选，可为空
     * @param dependents    依赖方
     * @param requiredCount 硬依赖方数量
     * @return 中文理由
     */
    private static String buildReason(Candidate recommended,
                                      List<Dependent> dependents,
                                      int requiredCount) {
        if (recommended == null) {
            return "没有可用的候选版本。";
        }
        if (dependents.isEmpty()) {
            return "没有其他模组声明对它的版本要求，保留版本最高的候选。";
        }
        if (requiredCount == 0) {
            return "其他模组只声明了软依赖，不强制版本；保留版本最高的候选。";
        }
        if (recommended.satisfiesAll) {
            return "满足全部 " + requiredCount
                    + " 个硬依赖方的版本要求，且在可用版本中最高。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("没有候选能同时满足全部硬依赖方，推荐满足 ")
                .append(recommended.satisfiedCount).append(" / ")
                .append(requiredCount)
                .append(" 个硬依赖方且版本最高的候选。");
        if (!recommended.unsatisfied.isEmpty()) {
            sb.append("不满足：")
                    .append(String.join("；", recommended.unsatisfied))
                    .append("。");
        }
        return sb.toString();
    }

    /**
     * 按加载器选择版本比较语义
     *
     * @param tag 加载器标签
     * @return Fabric 或 Maven 语义
     */
    private static VersionStyle versionStyle(LoaderTag tag) {
        return tag == LoaderTag.FABRIC ? VersionStyle.FABRIC : VersionStyle.MAVEN;
    }

    /**
     * 把报告序列化成 JSON
     *
     * @param instance 实例名
     * @return JSON 文本
     */
    private String toJson(String instance) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n");
        sb.append("  \"generatedAt\": ").append(System.currentTimeMillis()).append(",\n");
        sb.append("  \"instance\": ").append(quote(instance == null ? "" : instance)).append(",\n");
        sb.append("  \"conflicts\": [");

        for (int i = 0; i < conflicts.size(); i++) {
            Conflict conflict = conflicts.get(i);
            if (i > 0) {
                sb.append(",");
            }
            sb.append("\n    {\n");
            sb.append("      \"loader\": ").append(quote(conflict.loader)).append(",\n");
            sb.append("      \"loaderLabel\": ").append(quote(conflict.loaderLabel)).append(",\n");
            sb.append("      \"modId\": ").append(quote(conflict.modId)).append(",\n");
            sb.append("      \"displayName\": ").append(quote(conflict.displayName)).append(",\n");
            sb.append("      \"recommendedJar\": ").append(quote(conflict.recommendedJar)).append(",\n");
            sb.append("      \"recommendationReason\": ").append(quote(conflict.recommendedReason)).append(",\n");

            sb.append("      \"candidates\": [");
            for (int j = 0; j < conflict.candidates.size(); j++) {
                Candidate candidate = conflict.candidates.get(j);
                if (j > 0) {
                    sb.append(",");
                }
                sb.append("\n        {\n");
                sb.append("          \"jarFile\": ").append(quote(candidate.jarFile)).append(",\n");
                sb.append("          \"jarPath\": ").append(quote(candidate.jarPath)).append(",\n");
                sb.append("          \"version\": ").append(quote(candidate.version)).append(",\n");
                sb.append("          \"recommended\": ").append(candidate.recommended).append(",\n");
                sb.append("          \"satisfiesAll\": ").append(candidate.satisfiesAll).append(",\n");
                sb.append("          \"satisfiedCount\": ").append(candidate.satisfiedCount).append(",\n");
                sb.append("          \"requiredCount\": ").append(candidate.requiredCount).append(",\n");
                sb.append("          \"unsatisfied\": [");
                for (int k = 0; k < candidate.unsatisfied.size(); k++) {
                    if (k > 0) {
                        sb.append(", ");
                    }
                    sb.append(quote(candidate.unsatisfied.get(k)));
                }
                sb.append("]\n");
                sb.append("        }");
            }
            sb.append("\n      ],\n");

            sb.append("      \"dependents\": [");
            for (int j = 0; j < conflict.dependents.size(); j++) {
                Dependent dependent = conflict.dependents.get(j);
                if (j > 0) {
                    sb.append(",");
                }
                sb.append("\n        {\n");
                sb.append("          \"modId\": ").append(quote(dependent.modId)).append(",\n");
                sb.append("          \"displayName\": ").append(quote(dependent.displayName)).append(",\n");
                sb.append("          \"jarFile\": ").append(quote(dependent.jarFile)).append(",\n");
                sb.append("          \"range\": ").append(quote(dependent.range)).append(",\n");
                sb.append("          \"mandatory\": ").append(dependent.mandatory).append(",\n");
                sb.append("          \"recommendedSatisfies\": ").append(dependent.recommendedSatisfies).append("\n");
                sb.append("        }");
            }
            sb.append("\n      ]\n");
            sb.append("    }");
        }

        sb.append("\n  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * JSON 字符串转义
     *
     * @param value 原始文本
     * @return 带引号的 JSON 字符串
     */
    private static String quote(String value) {
        StringBuilder sb = new StringBuilder();
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /**
     * 还原 JSON 里的四位十六进制转义
     *
     * @param input 原始文本
     * @return 还原后的文本
     */
    private static String decodeUnicode(String input) {
        if (input == null) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '\\' && i + 5 < input.length() && input.charAt(i + 1) == 'u') {
                try {
                    int code = Integer.parseInt(input.substring(i + 2, i + 6), 16);
                    sb.append((char) code);
                    i += 6;
                    continue;
                } catch (NumberFormatException e) {
                    // 不是合法转义，按原样保留
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    /**
     * 空字符串转"未知版本"
     *
     * @param value 版本
     * @return 展示文本
     */
    private static String emptyToUnknown(String value) {
        return value == null || value.isEmpty() ? "未知版本" : value;
    }

    /**
     * 空字符串转空串
     *
     * @param value 原始值
     * @return 非 null 文本
     */
    private static String safe(String value) {
        return value == null ? "" : value;
    }

    /**
     * 冲突组
     */
    public static final class Conflict {
        public String loader;
        public String loaderLabel;
        public String modId;
        public String displayName;
        public String recommendedJar;
        public String recommendedReason;
        public List<Candidate> candidates;
        public List<Dependent> dependents;
    }

    /**
     * 候选版本
     */
    public static final class Candidate {
        public String jarFile;
        public String jarPath;
        public String version;
        public boolean recommended;
        public boolean satisfiesAll;
        public int satisfiedCount;
        public int requiredCount;
        public List<String> unsatisfied;
    }

    /**
     * 依赖方
     */
    public static final class Dependent {
        public String modId;
        public String displayName;
        public String jarFile;
        public String range;
        public boolean mandatory;
        public boolean recommendedSatisfies;
        public LoaderTag loaderTag;
    }
}
