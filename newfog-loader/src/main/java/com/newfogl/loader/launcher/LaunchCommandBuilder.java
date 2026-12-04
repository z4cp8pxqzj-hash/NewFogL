package com.newfogl.loader.launcher;

import com.newfogl.loader.util.Json;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * LaunchCommandBuilder - 启动命令构建
 *
 * 文档依据：03 号文档 12.3 节、02 号接口文档 2.2 节
 *
 * 职责：
 *   · 按 rules 过滤 JVM 参数、游戏参数与库
 *   · 替换 ${...} 占位符
 *   · 按库坐标拼接 classpath
 *   · 输出可直接交给 ProcessBuilder 的命令行
 *
 * 不负责：
 *   · 版本 json 合并（由 VersionJsonMerger 负责）
 *   · natives 解压（由 NativeExtractor 负责）
 *   · 拉起进程（由 GameProcessLauncher 负责）
 *
 * 依赖：
 *   · Json                  - rules 与库结构读取
 *   · VersionJsonMerger.Result - 合并后的版本描述
 *
 * 被依赖：
 *   · LaunchStage - 三大加载器启动路径
 */
public final class LaunchCommandBuilder {

    private static final String DEFAULT_LAUNCHER_NAME =
            com.newfogl.loader.version.LoaderVersion.NAME;
    private static final String DEFAULT_LAUNCHER_VERSION =
            com.newfogl.loader.version.LoaderVersion.VERSION;
    private static final int DEFAULT_WIDTH = 854;
    private static final int DEFAULT_HEIGHT = 480;
    /** 残留占位符清理，避免把 ${xxx} 原样交给游戏 */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{[^}]+}");

    private LaunchCommandBuilder() {
    }

    /**
     * 构建所需的环境信息
     */
    public static final class Environment {
        /** .minecraft 根 */
        public final Path mcDir;
        /** 游戏工作目录 */
        public final Path gameDir;
        /** assets 目录 */
        public final Path assetsDir;
        /** natives 目录 */
        public final Path nativesDir;
        /** 玩家名 */
        public final String username;
        /** 玩家 UUID（32 位无横线） */
        public final String uuid;
        /** 访问令牌，正版为真实值，离线为占位值 */
        public final String accessToken;
        /** 用户类型，正版为 msa，离线为 legacy */
        public final String userType;
        /** 版本类型显示名 */
        public final String versionType;
        /** 客户端 id，可空 */
        public final String clientId;
        /** Xbox 用户 id，可空 */
        public final String xuid;
        /** 启动器名 */
        public final String launcherName;
        /** 启动器版本 */
        public final String launcherVersion;
        /** 窗口宽 */
        public final int width;
        /** 窗口高 */
        public final int height;

        /**
         * @param mcDir     .minecraft 根
         * @param gameDir   游戏工作目录
         * @param assetsDir assets 目录
         * @param nativesDir natives 目录
         * @param username  玩家名
         * @param uuid      玩家 UUID
         * @param accessToken 访问令牌
         * @param userType  用户类型
         */
        public Environment(Path mcDir,
                           Path gameDir,
                           Path assetsDir,
                           Path nativesDir,
                           String username,
                           String uuid,
                           String accessToken,
                           String userType) {
            this(mcDir, gameDir, assetsDir, nativesDir,
                    username, uuid, accessToken, userType,
                    "NewFogL", "", "", DEFAULT_LAUNCHER_NAME, DEFAULT_LAUNCHER_VERSION,
                    DEFAULT_WIDTH, DEFAULT_HEIGHT);
        }

        /**
         * 完整构造
         */
        public Environment(Path mcDir,
                           Path gameDir,
                           Path assetsDir,
                           Path nativesDir,
                           String username,
                           String uuid,
                           String accessToken,
                           String userType,
                           String versionType,
                           String clientId,
                           String xuid,
                           String launcherName,
                           String launcherVersion,
                           int width,
                           int height) {
            this.mcDir = mcDir;
            this.gameDir = gameDir;
            this.assetsDir = assetsDir;
            this.nativesDir = nativesDir;
            this.username = username;
            this.uuid = uuid;
            this.accessToken = accessToken;
            this.userType = userType;
            this.versionType = versionType;
            this.clientId = clientId;
            this.xuid = xuid;
            this.launcherName = launcherName;
            this.launcherVersion = launcherVersion;
            this.width = width;
            this.height = height;
        }
    }

    /**
     * 构建结果
     */
    public static final class Command {
        /** 主类 */
        public final String mainClass;
        /** 完整 classpath */
        public final String classpath;
        /** JVM 参数，已包含 -cp */
        public final List<String> jvmArgs;
        /** 游戏参数 */
        public final List<String> gameArgs;

        private Command(String mainClass,
                        String classpath,
                        List<String> jvmArgs,
                        List<String> gameArgs) {
            this.mainClass = mainClass;
            this.classpath = classpath;
            this.jvmArgs = jvmArgs;
            this.gameArgs = gameArgs;
        }

        /**
         * 拼成完整命令行
         *
         * @param javaPath 游戏 Java
         * @return java + JVM 参数 + 主类 + 游戏参数
         */
        public List<String> toCommandLine(Path javaPath) {
            List<String> command = new ArrayList<>();
            command.add(javaPath.toString());
            command.addAll(jvmArgs);
            command.add(mainClass);
            command.addAll(gameArgs);
            return command;
        }
    }

    /**
     * 构建启动命令
     *
     * @param merged    合并后的版本描述
     * @param env       环境信息
     * @param clientJar 原版客户端 jar
     * @return 启动命令
     */
    public static Command build(VersionJsonMerger.Result merged,
                                Environment env,
                                Path clientJar) {
        String classpath = buildClasspath(merged, env.mcDir, clientJar);

        String assetIndexId = Json.string(merged.assetIndex, "id", "5");

        Map<String, String> vars = new HashMap<>();
        vars.put("auth_player_name", env.username);
        vars.put("version_name", merged.id);
        vars.put("game_directory", env.gameDir.toString());
        vars.put("assets_root", env.assetsDir.toString());
        vars.put("assets_index_name", assetIndexId);
        vars.put("auth_uuid", env.uuid);
        vars.put("auth_access_token", env.accessToken);
        vars.put("clientid", env.clientId);
        vars.put("auth_xuid", env.xuid);
        vars.put("user_type", env.userType);
        vars.put("version_type", env.versionType);
        vars.put("natives_directory", env.nativesDir.toString());
        vars.put("launcher_name", env.launcherName);
        vars.put("launcher_version", env.launcherVersion);
        vars.put("classpath", classpath);
        vars.put("classpath_separator", File.pathSeparator);
        vars.put("library_directory", env.mcDir.resolve("libraries").toString());
        vars.put("resolution_width", String.valueOf(env.width));
        vars.put("resolution_height", String.valueOf(env.height));
        vars.put("user_properties", "{}");
        vars.put("game_assets", env.assetsDir.toString());
        vars.put("auth_session", "");
        vars.put("quickPlayPath", "");
        vars.put("quickPlaySingleplayer", "");
        vars.put("quickPlayMultiplayer", "");
        vars.put("quickPlayRealms", "");

        List<String> jvmArgs = new ArrayList<>();
        for (Object element : merged.jvmArgs) {
            appendArgument(jvmArgs, element, vars);
        }

        // 极少数加载器 json 不自带 -cp，这里兜底补齐，否则主类找不到
        boolean hasClasspath = false;
        for (String arg : jvmArgs) {
            if ("-cp".equals(arg) || "-classpath".equals(arg)) {
                hasClasspath = true;
                break;
            }
        }
        if (!hasClasspath) {
            jvmArgs.add("-Djava.library.path=" + env.nativesDir);
            jvmArgs.add("-cp");
            jvmArgs.add(classpath);
        }

        List<String> gameArgs = new ArrayList<>();
        for (Object element : merged.gameArgs) {
            appendArgument(gameArgs, element, vars);
        }

        return new Command(merged.mainClass, classpath, jvmArgs, gameArgs);
    }

    /**
     * 拼接 classpath
     *
     * 顺序：原版客户端 jar → 加载器库 → 原版库。
     * 合并器已经保证加载器库排在原版库之前，这里只按 libraries 目录是否存在做过滤。
     *
     * @param merged    合并结果
     * @param mcDir     .minecraft 根
     * @param clientJar 客户端 jar
     * @return classpath 字符串
     */
    private static String buildClasspath(VersionJsonMerger.Result merged,
                                         Path mcDir,
                                         Path clientJar) {
        List<String> entries = new ArrayList<>();
        entries.add(clientJar.toString());

        Path librariesDir = mcDir.resolve("libraries");
        for (Map<String, Object> library : merged.libraries) {
            if (!matchesRules(library)) {
                continue;
            }

            Map<String, Object> artifact = Json.object(
                    Json.object(library, "downloads"), "artifact");
            String path = Json.string(artifact, "path", "");
            if (path.isEmpty()) {
                path = coordinateToPath(Json.string(library, "name", ""));
            }
            if (path.isEmpty()) {
                continue;
            }

            Path jar = librariesDir.resolve(path.replace('/', File.separatorChar));
            if (Files.exists(jar)) {
                entries.add(jar.toString());
            }
        }
        return String.join(File.pathSeparator, entries);
    }

    /**
     * 把一条参数元素展开进结果列表
     *
     * @param out  结果列表
     * @param raw  字符串或带 rules 的对象
     * @param vars 占位符表
     */
    private static void appendArgument(List<String> out, Object raw, Map<String, String> vars) {
        if (raw instanceof String) {
            String value = replace((String) raw, vars);
            if (!value.isEmpty()) {
                out.add(value);
            }
            return;
        }

        Map<String, Object> element = Json.asObject(raw);
        if (element.isEmpty() || !matchesRules(element)) {
            return;
        }

        Object value = element.get("value");
        if (value instanceof String) {
            String text = replace((String) value, vars);
            if (!text.isEmpty()) {
                out.add(text);
            }
        } else if (value instanceof List) {
            for (Object item : Json.asList(value)) {
                if (!(item instanceof String)) {
                    continue;
                }
                String text = replace((String) item, vars);
                if (!text.isEmpty()) {
                    out.add(text);
                }
            }
        }
    }

    /**
     * 判断一个带 rules 的元素是否适用于当前平台
     *
     * @param element 参数元素或库对象
     * @return 适用返回 true
     */
    private static boolean matchesRules(Map<String, Object> element) {
        List<Object> rules = Json.array(element, "rules");
        if (rules.isEmpty()) {
            return true;
        }

        boolean allowed = false;
        for (Object raw : rules) {
            Map<String, Object> rule = Json.asObject(raw);
            if (rule.isEmpty()) {
                continue;
            }
            if (!matchesOs(rule) || !matchesFeatures(rule)) {
                continue;
            }

            String action = Json.string(rule, "action", "allow");
            if ("allow".equalsIgnoreCase(action)) {
                allowed = true;
            } else if ("disallow".equalsIgnoreCase(action)) {
                allowed = false;
            }
        }
        return allowed;
    }

    /**
     * 判断 os 条件是否匹配
     *
     * @param rule 规则
     * @return 匹配返回 true
     */
    private static boolean matchesOs(Map<String, Object> rule) {
        Map<String, Object> os = Json.object(rule, "os");
        if (os.isEmpty()) {
            return true;
        }

        String name = Json.string(os, "name", "");
        if (!name.isEmpty() && !name.equalsIgnoreCase(currentOsName())) {
            return false;
        }

        String arch = Json.string(os, "arch", "");
        if (!arch.isEmpty() && !arch.equalsIgnoreCase(currentArch())) {
            return false;
        }

        String version = Json.string(os, "version", "");
        if (!version.isEmpty()) {
            String osVersion = System.getProperty("os.version", "");
            try {
                if (!Pattern.compile(version).matcher(osVersion).find()) {
                    return false;
                }
            } catch (RuntimeException e) {
                // 正则写坏时按不匹配处理，宁可少一条参数
                return false;
            }
        }
        return true;
    }

    /**
     * 判断 features 条件是否匹配
     *
     * 本项目不启用演示模式与快速游玩，任何置为 true 的特性都视为不匹配。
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
     * 当前系统名，按版本 json 的写法返回
     *
     * @return windows / linux / osx
     */
    private static String currentOsName() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("win")) {
            return "windows";
        }
        if (name.contains("mac")) {
            return "osx";
        }
        return "linux";
    }

    /**
     * 当前架构，按版本 json 的写法返回
     *
     * @return x86_64 / x86 / arm64
     */
    private static String currentArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            return "x86_64";
        }
        if (arch.equals("aarch64") || arch.equals("arm64")) {
            return "arm64";
        }
        return "x86";
    }

    /**
     * 替换占位符并清理残留
     *
     * @param text 原始文本
     * @param vars 占位符表
     * @return 替换结果
     */
    private static String replace(String text, Map<String, String> vars) {
        if (text.indexOf("${") < 0) {
            return text;
        }
        String result = text;
        for (Map.Entry<String, String> entry : vars.entrySet()) {
            result = result.replace("${" + entry.getKey() + "}", entry.getValue());
        }
        return PLACEHOLDER.matcher(result).replaceAll("");
    }

    /**
     * 按 Maven 坐标推导库路径
     *
     * group:artifact:version[:classifier][@ext]
     * → group/artifact/version/artifact-version[-classifier].ext
     *
     * @param name 坐标
     * @return 相对 libraries 的路径；坐标非法返回空串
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
}