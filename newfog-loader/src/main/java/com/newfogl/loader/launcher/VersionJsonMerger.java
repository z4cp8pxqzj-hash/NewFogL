package com.newfogl.loader.launcher;

import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * VersionJsonMerger - 原版与加载器版本 json 合并
 *
 * 文档依据：03 号文档 12.3 节（启动路径接管）
 *
 * 职责：
 *   · 合并原版 1.20.1 与 Forge / NeoForge / Fabric 生成的版本 json
 *   · 按库坐标去重，加载器库优先，并排在原版库之前
 *   · 拼接 arguments，父（原版）在前、子（加载器）在后
 *
 * 不负责：
 *   · 规则（rules）过滤与占位符替换（由 LaunchCommandBuilder 负责）
 *   · 判断库文件是否已经下载（由启动器或启动前的补全流程负责）
 *
 * 依赖：
 *   · Json - 版本 json 读取
 *
 * 被依赖：
 *   · LaunchCommandBuilder - 用合并结果拼 classpath 与启动参数
 */
public final class VersionJsonMerger {

    /** 原版版本号 */
    private static final String VANILLA_VERSION = "1.20.1";

    private VersionJsonMerger() {
    }

    /**
     * 合并结果
     *
     * 字段全部为合并后的最终值，调用方不再回读原始 json
     */
    public static final class Result {
        /** 版本 id，取加载器 json 的 id */
        public final String id;
        /** 原版版本 id，用于定位客户端 jar */
        public final String vanillaId;
        /** 主类 */
        public final String mainClass;
        /** 资源目录名 */
        public final String assets;
        /** 资源索引对象，原样保留 */
        public final Map<String, Object> assetIndex;
        /** Java 主版本号 */
        public final int javaMajor;
        /** 库列表，已去重且加载器库在前 */
        public final List<Map<String, Object>> libraries;
        /** JVM 参数片段，保留 rules 结构 */
        public final List<Object> jvmArgs;
        /** 游戏参数片段，保留 rules 结构 */
        public final List<Object> gameArgs;
        /** 日志配置，原版独有，原样保留 */
        public final Map<String, Object> logging;

        private Result(String id,
                       String vanillaId,
                       String mainClass,
                       String assets,
                       Map<String, Object> assetIndex,
                       int javaMajor,
                       List<Map<String, Object>> libraries,
                       List<Object> jvmArgs,
                       List<Object> gameArgs,
                       Map<String, Object> logging) {
            this.id = id;
            this.vanillaId = vanillaId;
            this.mainClass = mainClass;
            this.assets = assets;
            this.assetIndex = assetIndex;
            this.javaMajor = javaMajor;
            this.libraries = libraries;
            this.jvmArgs = jvmArgs;
            this.gameArgs = gameArgs;
            this.logging = logging;
        }
    }

    /**
     * 合并两份版本 json
     *
     * @param vanillaJson 原版版本 json 路径
     * @param loaderJson  加载器版本 json 路径
     * @return 合并结果
     * @throws IOException 读取失败
     */
    public static Result merge(Path vanillaJson, Path loaderJson) throws IOException {
        Map<String, Object> vanilla = Json.parseObject(vanillaJson);
        Map<String, Object> loader = Json.parseObject(loaderJson);

        String vanillaId = Json.string(vanilla, "id", VANILLA_VERSION);
        String id = Json.string(loader, "id", vanillaId);

        String mainClass = Json.string(loader, "mainClass",
                Json.string(vanilla, "mainClass", "net.minecraft.client.main.Main"));

        String assets = Json.string(vanilla, "assets",
                Json.string(loader, "assets", "1.20.1"));

        Map<String, Object> assetIndex = Json.object(vanilla, "assetIndex");
        if (assetIndex.isEmpty()) {
            assetIndex = Json.object(loader, "assetIndex");
        }

        Map<String, Object> logging = Json.object(vanilla, "logging");

        int javaMajor = resolveJavaMajor(vanilla, loader);

        List<Map<String, Object>> libraries = mergeLibraries(vanilla, loader);

        List<Object> jvmArgs = new ArrayList<>();
        jvmArgs.addAll(argumentList(vanilla, "jvm"));
        jvmArgs.addAll(argumentList(loader, "jvm"));

        List<Object> gameArgs = new ArrayList<>();
        gameArgs.addAll(argumentList(vanilla, "game"));
        gameArgs.addAll(argumentList(loader, "game"));

        return new Result(id, vanillaId, mainClass, assets, assetIndex, javaMajor,
                libraries, jvmArgs, gameArgs, logging);
    }

    /**
     * 合并库列表
     *
     * 加载器库先入表，原版库只在坐标不重复时追加。
     * 顺序很关键：启动器拼 classpath 时先出现的优先加载。
     *
     * @param vanilla 原版 json
     * @param loader  加载器 json
     * @return 去重后的库列表
     */
    private static List<Map<String, Object>> mergeLibraries(Map<String, Object> vanilla,
                                                            Map<String, Object> loader) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();

        int index = 0;
        for (Object item : Json.array(loader, "libraries")) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> library = Json.asObject(item);
            String key = libraryKey(library, index++);
            merged.putIfAbsent(key, library);
        }

        for (Object item : Json.array(vanilla, "libraries")) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> library = Json.asObject(item);
            String key = libraryKey(library, index++);
            merged.putIfAbsent(key, library);
        }

        return new ArrayList<>(merged.values());
    }

    /**
     * 生成库的去重键
     *
     * @param library 库对象
     * @param index   序号，用于 name 缺失时兜底
     * @return 小写坐标；name 缺失时返回带序号唯一键
     */
    private static String libraryKey(Map<String, Object> library, int index) {
        String name = Json.string(library, "name", "");
        if (name.isEmpty()) {
            return "unknown-" + index;
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * 取某一份 json 的参数片段
     *
     * @param json 版本 json
     * @param key  jvm 或 game
     * @return 参数片段；旧格式 minecraftArguments 会被拆成 game 片段
     */
    private static List<Object> argumentList(Map<String, Object> json, String key) {
        Map<String, Object> arguments = Json.object(json, "arguments");
        List<Object> list = Json.array(arguments, key);
        if (!list.isEmpty()) {
            return new ArrayList<>(list);
        }

        if ("game".equals(key)) {
            String legacy = Json.string(json, "minecraftArguments", "");
            if (!legacy.isEmpty()) {
                List<Object> result = new ArrayList<>();
                for (String token : legacy.split("\\s+")) {
                    if (!token.isEmpty()) {
                        result.add(token);
                    }
                }
                return result;
            }
        }
        return new ArrayList<>();
    }

    /**
     * 解析 Java 主版本号
     *
     * 加载器的 javaVersion 优先，因为它知道自己需要什么运行时。
     *
     * @param vanilla 原版 json
     * @param loader  加载器 json
     * @return 主版本号，缺省 17
     */
    private static int resolveJavaMajor(Map<String, Object> vanilla, Map<String, Object> loader) {
        Map<String, Object> loaderJava = Json.object(loader, "javaVersion");
        if (!loaderJava.isEmpty()) {
            return Json.integer(loaderJava, "majorVersion", 17);
        }
        Map<String, Object> vanillaJava = Json.object(vanilla, "javaVersion");
        return Json.integer(vanillaJava, "majorVersion", 17);
    }
}