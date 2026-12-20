package com.newfogl.loader.launcher;

import com.newfogl.loader.util.Json;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * LibraryChecker - 启动前库完整性校验
 *
 * 文档依据：03 号文档 12.3 节、02 号接口文档 3 节（退出码）
 *
 * 职责：
 *   · 按合并后的库清单逐项检查 libraries 目录
 *   · 文件不存在或大小为 0 都算缺失
 *   · 缺失清单最多展示 20 条，避免刷屏
 *
 * 不负责：
 *   · 下载缺失的库（由启动器的补全流程负责）
 *   · 拼接 classpath（由 LaunchCommandBuilder 负责）
 *   · rules 的完整语义（这里只判断 Windows 与 features，够本平台使用）
 *
 * 依赖：
 *   · Json - 库结构读取
 *
 * 被依赖：
 *   · LaunchStage - 三大加载器启动前调用
 */
public final class LibraryChecker {

    /** 缺失清单最多展示条数 */
    private static final int MAX_REPORTED = 20;

    private LibraryChecker() {
    }

    /**
     * 校验结果
     */
    public static final class Result {
        /** 需要检查的库数量 */
        public final int total;
        /** 已找到的数量 */
        public final int found;
        /** 缺失库的相对路径 */
        public final List<String> missing;

        private Result(int total, int found, List<String> missing) {
            this.total = total;
            this.found = found;
            this.missing = missing;
        }

        /**
         * 是否全部齐备
         *
         * @return 没有缺失时返回 true
         */
        public boolean isComplete() {
            return missing.isEmpty();
        }

        /**
         * 生成可读摘要
         *
         * @return 通过时一行，失败时多行清单
         */
        public String summary() {
            if (missing.isEmpty()) {
                return "库校验通过: " + found + "/" + total;
            }

            StringBuilder sb = new StringBuilder();
            sb.append("库缺失 ").append(missing.size()).append(" / ").append(total).append(" 项");
            int limit = Math.min(missing.size(), MAX_REPORTED);
            for (int i = 0; i < limit; i++) {
                sb.append(System.lineSeparator()).append("  - ").append(missing.get(i));
            }
            if (missing.size() > MAX_REPORTED) {
                sb.append(System.lineSeparator())
                        .append("  ...（其余 ").append(missing.size() - MAX_REPORTED).append(" 项省略）");
            }
            return sb.toString();
        }
    }

    /**
     * 校验库清单
     *
     * @param librariesDir libraries 根目录
     * @param libraries    合并后的库列表
     * @return 校验结果
     */
    public static Result check(Path librariesDir, List<Map<String, Object>> libraries) {
        int total = 0;
        int found = 0;
        List<String> missing = new ArrayList<>();

        for (Map<String, Object> library : libraries) {
            if (!allowsWindows(library)) {
                continue;
            }

            String path = resolvePath(library);
            if (path.isEmpty()) {
                continue;
            }

            total++;
            Path file = librariesDir.resolve(path.replace('/', File.separatorChar));
            if (isUsable(file)) {
                found++;
            } else {
                missing.add(path);
            }
        }

        return new Result(total, found, missing);
    }

    /**
     * 按版本 json 声明的库清单直接定位 jar
     *
     * M04-017 修复：旧实现用 Files.walk 全量遍历 libraries 目录，再拿每个
     * jar 的相对路径去 json 原文里做子串匹配，启动耗时随库数量线性放大。
     * 库路径本来就写死在 json 里（downloads.artifact.path，缺失时由
     * coordinateToPath 按 Maven 坐标推导），逐个 resolve 就能定位，
     * 不需要看目录里有什么。
     *
     * 顺带补上旧实现缺的两件事：
     *   · 按 rules 过滤不适用于 Windows 的库，避免把 linux/mac natives 挂进 -cp
     *   · 声明了但磁盘上不存在的库计入 missingOut 交回调用方计数，
     *     旧实现是"找不到就从 classpath 里静默消失"，属于没有留痕的降级
     *
     * @param librariesDir libraries 根目录
     * @param versionJson  已解析的版本 json
     * @param missingOut   输出参数：声明存在但实际缺失的库相对路径
     * @return 存在且适用于 Windows 的 jar 列表，顺序与 json 声明顺序一致
     */
    public static List<Path> declaredJars(Path librariesDir,
                                          Map<String, Object> versionJson,
                                          List<String> missingOut) {
        List<Path> result = new ArrayList<>();

        for (Object raw : Json.array(versionJson, "libraries")) {
            Map<String, Object> library = Json.asObject(raw);
            if (library.isEmpty()) {
                continue;
            }
            if (!allowsWindows(library)) {
                continue;
            }

            String path = resolvePath(library);
            if (path.isEmpty()) {
                // 坐标非法或没有 downloads：无法定位，计数交回调用方
                if (missingOut != null) {
                    missingOut.add("(无法推导路径) " + Json.string(library, "name", "?"));
                }
                continue;
            }

            // 本项目只发布 64 位：arm64 / x86 的 natives 一律不上类路径，
            // 同名 DLL 互相覆盖会让游戏加载到错误架构
            //（与 NativeExtractor.isWrongArch 同一口径）
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.contains("natives-windows-arm64") || lower.contains("natives-windows-x86")) {
                continue;
            }

            Path file = librariesDir.resolve(path.replace('/', File.separatorChar));
            if (isUsable(file)) {
                result.add(file);
            } else if (missingOut != null) {
                missingOut.add(path);
            }
        }

        return result;
    }

    /**
     * 判断库是否适用于 Windows
     *
     * 规则与 LaunchCommandBuilder.matchesRules 保持一致：
     * 默认不通过，命中 allow 才通过，命中 disallow 拒绝。
     *
     * @param library 库对象
     * @return 适用返回 true
     */
    private static boolean allowsWindows(Map<String, Object> library) {
        List<Object> rules = Json.array(library, "rules");
        if (rules.isEmpty()) {
            return true;
        }

        boolean allowed = false;
        for (Object raw : rules) {
            Map<String, Object> rule = Json.asObject(raw);
            if (rule.isEmpty()) {
                continue;
            }

            Map<String, Object> os = Json.object(rule, "os");
            String name = Json.string(os, "name", "");
            if (!name.isEmpty() && !name.equalsIgnoreCase("windows")) {
                continue;
            }

            if (!matchesFeatures(rule)) {
                continue;
            }

            String action = Json.string(rule, "action", "allow");
            allowed = "allow".equalsIgnoreCase(action);
        }
        return allowed;
    }

    /**
     * 判断 features 条件是否匹配
     *
     * @param rule 规则
     * @return 匹配返回 true
     */
    private static boolean matchesFeatures(Map<String, Object> rule) {
        Map<String, Object> features = Json.object(rule, "features");
        if (features.isEmpty()) {
            return true;
        }
        for (Object value : features.values()) {
            if (Boolean.TRUE.equals(value)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 取库的相对路径
     *
     * @param library 库对象
     * @return 相对 libraries 的路径；无法确定返回空串
     */
    private static String resolvePath(Map<String, Object> library) {
        Map<String, Object> artifact = Json.object(
                Json.object(library, "downloads"), "artifact");
        String path = Json.string(artifact, "path", "");
        if (!path.isEmpty()) {
            return path;
        }
        return coordinateToPath(Json.string(library, "name", ""));
    }

    /**
     * 按 Maven 坐标推导库路径
     *
     * @param name 坐标
     * @return 相对路径；坐标非法返回空串
     */
    private static String coordinateToPath(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }

        String coordinate = name;
        String extension = "jar";
        int at = coordinate.indexOf('@');
        if (at > 0) {
            extension = coordinate.substring(at + 1);
            coordinate = coordinate.substring(0, at);
        }

        String[] parts = coordinate.split(":");
        if (parts.length < 3) {
            return "";
        }

        String group = parts[0];
        String artifact = parts[1];
        String version = parts[2];
        String classifier = (parts.length >= 4) ? parts[3] : "";

        String fileName = artifact + "-" + version
                + (classifier.isEmpty() ? "" : "-" + classifier)
                + "." + extension;

        return group.replace('.', '/') + "/" + artifact + "/" + version + "/" + fileName;
    }

    /**
     * 判断文件是否可用
     *
     * @param file 文件
     * @return 存在且大小大于 0 返回 true
     */
    private static boolean isUsable(Path file) {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return Files.size(file) > 0;
        } catch (IOException e) {
            return false;
        }
    }
}