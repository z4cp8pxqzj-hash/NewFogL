package com.newfogl.loader.launcher;

import com.newfogl.loader.installer.InstallResult;
import com.newfogl.loader.installer.InstallerCatalog;
import com.newfogl.loader.installer.LoaderKind;
import com.newfogl.loader.installer.SilentLoaderInstaller;
import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.util.Json;
import com.newfogl.loader.version.RuntimeCatalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * InstallStage - 三大加载器安装阶段
 *
 * 文档依据：03 号文档第十一部分（安装器）、11 号文档 3.1 节（共享层与环境层）
 *
 * 职责：
 *   · 共存模式下实例不声明加载器，这里把三家一起准备：forge、neoforge、fabric
 *   · 只为"房间里有模组"的那一家跑官方安装器，没模组的房间不白装一遍
 *   · 收集每家安装产物声明的 libraries，作为该房间的私有类路径交给游戏进程
 *   · 一家失败不影响其它家，全部失败才让管线以退出码 8 中止（降级路径）
 *
 * 不负责：
 *   · 安装产物合并细节（由 SilentLoaderInstaller 负责）
 *   · 房间的类加载器（由游戏进程内的 GameBootstrap 负责）
 *   · 启动命令构建（由 LaunchStage 负责）
 *
 * 依赖：
 *   · SilentLoaderInstaller - 临时目录静默安装与合并
 *   · InstallerCatalog      - 安装器版本、文件名、SHA-1 与目录约定
 *
 * 被依赖：
 *   · LoaderPipeline - 部署之后、拉起游戏之前调用
 *   · LaunchStage    - 读取 rooms 里的库路径，写进沙盒计划
 *
 * 目录约定：
 *   · 安装器   {mcDir}\NewFogL\installers\<文件名>（由启动器从 exe 释放）
 *   · 安装产物 {mcDir}\NewFogL\loaders\<加载器>\1.20.1\<版本目录>
 *   · 安装标记 {mcDir}\NewFogL\installers\<加载器>-<版本>.done
 *   · 安装用 Java 优先 {mcDir}\runtime\jre-21\bin\java.exe
 */
public final class InstallStage {

    /** 安装器目录名 */
    private static final String INSTALLER_DIR = "installers";

    private InstallStage() {
    }

    /**
     * 一家加载器的安装结果
     */
    public static final class Installed {
        /** 加载器类型 */
        public final LoaderKind kind;
        /** 版本目录名 */
        public final String versionId;
        /** 版本 json 路径 */
        public final Path versionJson;
        /** 该房间的私有类路径（安装产物的 libraries） */
        public final List<Path> libraries;

        private Installed(LoaderKind kind, String versionId, Path versionJson,
                          List<Path> libraries) {
            this.kind = kind;
            this.versionId = versionId;
            this.versionJson = versionJson;
            this.libraries = List.copyOf(libraries);
        }
    }

    /**
     * 安装阶段的整体结果
     */
    public static final class Result {
        /** 安装成功的加载器 → 结果 */
        public final Map<LoaderKind, Installed> rooms;
        /** 安装失败的加载器 → 原因 */
        public final Map<LoaderKind, String> failures;

        private Result(Map<LoaderKind, Installed> rooms,
                       Map<LoaderKind, String> failures) {
            this.rooms = new LinkedHashMap<>(rooms);
            this.failures = new LinkedHashMap<>(failures);
        }

        /**
         * 是否至少装好了一家
         *
         * @return 有房间可用时返回 true
         */
        public boolean hasAny() {
            return !rooms.isEmpty();
        }

        /**
         * 是否有降级（部分房间装不上）
         *
         * @return 存在失败时返回 true
         */
        public boolean isDegraded() {
            return !failures.isEmpty();
        }

        /**
         * 一句话摘要，用于 [STATE] INSTALL_DONE
         *
         * @return 形如 forge=1.20.1-forge-47.4.28; fabric=fabric-loader-0.20.1-1.20.1
         */
        public String summary() {
            if (rooms.isEmpty()) {
                return "SKIP";
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<LoaderKind, Installed> entry : rooms.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(entry.getKey().getKey()).append('=').append(entry.getValue().versionId);
            }
            if (!failures.isEmpty()) {
                sb.append("; 失败: ");
                sb.append(failures.keySet().stream()
                        .map(LoaderKind::getKey)
                        .collect(Collectors.joining(",")));
            }
            return sb.toString();
        }
    }

    /** 安装失败 */
    public static final class InstallException extends Exception {
        public InstallException(String message) {
            super(message);
        }
    }

    /**
     * 执行安装阶段
     *
     * @param context 加载器上下文
     * @return 安装结果
     * @throws InstallException 有房间需要加载器但一家都没装上
     */
    public static Result install(LoaderContext context) throws InstallException {
        Path mcDir = context.paths.mcDir;
        Path installerDir = mcDir.resolve("NewFogL").resolve(INSTALLER_DIR);
        Path installJava = resolveInstallJava(context, mcDir);

        // 版本清单只读一次：三家加载器的版本都从这里取，避免逐房间重复解析
        final RuntimeCatalog runtime = RuntimeCatalog.load(mcDir);
        context.logger.info(LogModule.Launcher, "安装器版本清单: " + runtime.summary());

        Map<LoaderKind, Installed> rooms = new LinkedHashMap<>();
        Map<LoaderKind, String> failures = new LinkedHashMap<>();

        SilentLoaderInstaller installer = null;
        int needed = 0;

        for (LoaderKind kind : LoaderKind.values()) {
            Path roomDir = context.paths.deployedModsDir.resolve(kind.getKey());
            int modCount = countJars(roomDir);

            // 没有模组的房间不需要加载器：只装用得上的，省一次几分钟的安装
            if (modCount == 0) {
                context.logger.info(LogModule.Launcher,
                        kind.getLabel() + " 房间没有模组，跳过安装");
                continue;
            }
            needed++;

            InstallerCatalog.Spec spec = InstallerCatalog.spec(kind, runtime);
            if (spec == null) {
                failures.put(kind, "没有内置安装器清单");
                continue;
            }

            // 这里不预先检查 Java 是否存在：已经装好的加载器靠 .done 标记复用，
            // 不需要 JDK。真要跑安装器时由 SilentLoaderInstaller 报错

            if (installer == null) {
                installer = new SilentLoaderInstaller(context.logger);
            }

            context.logger.info(LogModule.Launcher,
                    kind.getLabel() + " 房间有 " + modCount + " 个模组，开始准备 "
                            + spec.loaderVersion);

            InstallResult result = installer.install(spec, installJava, mcDir, installerDir);
            if (!result.success) {
                failures.put(kind, result.message);
                context.logger.error(LogModule.Launcher,
                        kind.getLabel() + " 安装失败，该房间降级为空: " + result.message);
                continue;
            }

            try {
                validateProduct(kind, result);
            } catch (InstallException e) {
                failures.put(kind, e.getMessage());
                context.logger.error(LogModule.Launcher,
                        kind.getLabel() + " 安装产物不可用，该房间降级为空: " + e.getMessage());
                continue;
            }

            List<Path> libraries = collectLibraries(
                    result, spec, context.paths.librariesDir, context);
            rooms.put(kind, new Installed(kind, result.versionId, result.versionJson, libraries));

            context.logger.info(LogModule.Launcher,
                    kind.getLabel() + " 安装阶段完成: " + result.versionId
                            + "，房间类路径 " + libraries.size() + " 个 jar");
        }

        // 有房间等着加载器却一家都没装上：继续拉起只会得到一堆缺类的模组失败，
        // 直接按退出码 8 中止，让启动器把原因摆到界面上
        if (needed > 0 && rooms.isEmpty()) {
            throw new InstallException("三家加载器安装全部失败: " + describeFailures(failures));
        }

        if (!failures.isEmpty()) {
            context.logger.warn(LogModule.Launcher,
                    "部分房间降级为空: " + describeFailures(failures));
        }

        return new Result(rooms, failures);
    }

    /**
     * 拼失败摘要
     *
     * @param failures 失败表
     * @return 一行可读文本
     */
    private static String describeFailures(Map<LoaderKind, String> failures) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<LoaderKind, String> entry : failures.entrySet()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            String message = entry.getValue() == null ? "未知原因" : entry.getValue();
            int lineBreak = message.indexOf('\n');
            if (lineBreak > 0) {
                message = message.substring(0, lineBreak);
            }
            sb.append(entry.getKey().getLabel()).append(": ").append(message);
        }
        return sb.toString();
    }

    /**
     * 统计目录里的模组 jar
     *
     * @param dir 房间目录
     * @return jar 数量；目录不存在返回 0
     */
    private static int countJars(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return (int) stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .count();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * 收集一家加载器安装产物声明的 libraries
     *
     * 说明：
     *   · 只收真实存在的 jar，缺库不在这里报错，等房间加载时自然暴露
     *   · 跳过 natives 包：它们要解压成 dll，不能直接进类路径
     *   · 安装产物的版本 json 通常带 inheritsFrom，声明的只有加载器自己的库，
     *     原版库留在系统类路径，正好符合"共享父放原版、房间放加载器"的划分
     *
     * @param result       安装结果
     * @param librariesDir .minecraft\libraries
     * @param context      加载器上下文（日志）
     * @return jar 路径列表，按版本 json 顺序去重
     */
    private static List<Path> collectLibraries(InstallResult result,
                                               InstallerCatalog.Spec spec,
                                               Path librariesDir,
                                               LoaderContext context) {
        LinkedHashSet<Path> jars = new LinkedHashSet<>();

        if (result.versionJson != null && Files.isRegularFile(result.versionJson)) {
            try {
                Map<String, Object> root = Json.parseObject(result.versionJson);
                for (Object item : Json.array(root, "libraries")) {
                    Map<String, Object> library = Json.asObject(item);
                    if (library == null || library.isEmpty()) {
                        continue;
                    }

                    String relative = Json.string(
                            Json.object(library, "downloads"), "path", "");
                    if (relative.isEmpty()) {
                        relative = mavenPath(Json.string(library, "name", ""));
                    }
                    if (relative.isEmpty() || !relative.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                        continue;
                    }
                    if (relative.toLowerCase(Locale.ROOT).contains("natives-")) {
                        continue;
                    }

                    // M04-019 修复：先解析为绝对规范路径，再校验不越出
                    // libraries 根——版本 json 里的相对路径含 .. 时按脏数据
                    // 跳过并 WARN，防止房间类路径带出库目录之外
                    Path jar = librariesDir.resolve(relative.replace('/', '\\'))
                            .toAbsolutePath().normalize();
                    Path libRoot = librariesDir.toAbsolutePath().normalize();
                    if (!jar.startsWith(libRoot)) {
                        context.logger.warn(LogModule.Launcher,
                                "库路径越出 libraries 根，跳过: " + relative);
                        continue;
                    }
                    if (Files.isRegularFile(jar)) {
                        jars.add(jar);
                    }
                }
            } catch (IOException | RuntimeException e) {
                context.logger.warn(LogModule.Launcher,
                        "读取安装产物的 libraries 失败，房间类路径可能不全: " + e.getMessage());
            }
        }

        // 安装产物目录里自带的 jar（Forge 的 universal 等）也要进房间
        Path versionDir = result.versionJson == null ? null : result.versionJson.getParent();
        if (versionDir != null && Files.isDirectory(versionDir)) {
            try (Stream<Path> stream = Files.list(versionDir)) {
                List<Path> own = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString()
                                .toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .sorted()
                        .collect(Collectors.toList());
                for (Path jar : own) {
                    jars.add(jar.toAbsolutePath().normalize());
                }
            } catch (IOException e) {
                context.logger.warn(LogModule.Launcher,
                        "读取安装产物目录失败: " + e.getMessage());
            }
        }

        // Forge / NeoForge 的版本 json 不把 universal、语言提供器列进 libraries，
        // 但直接加载 @Mod 类必须能看到 net.minecraftforge.fml.*，这里补上；
        // 只取运行时 jar，避免把打过补丁的 client jar 叠到共享 SRG 基座上
        addLoaderRuntimeJars(spec, librariesDir, jars, context);

        return new ArrayList<>(jars);
    }

    /**
     * 补加载器自身的运行时 jar
     *
     * 说明：
     *   · universal 提供 net.minecraftforge.common.*
     *   · fmlcore 提供 net.minecraftforge.fml.ModLoadingContext
     *   · javafmllanguage 提供 FMLJavaModLoadingContext
     *   · lowcodelanguage / mclanguage 是语言提供器
     *
     * @param spec         安装器描述
     * @param librariesDir .minecraft\libraries
     * @param jars         输出集合
     * @param context      日志上下文
     */
    private static void addLoaderRuntimeJars(InstallerCatalog.Spec spec,
                                             Path librariesDir,
                                             LinkedHashSet<Path> jars,
                                             LoaderContext context) {
        if (spec == null || librariesDir == null) {
            return;
        }

        final String artifact = spec.mcVersion + "-" + spec.loaderVersion;
        final List<Path> dirs = new ArrayList<>();

        if (spec.kind == LoaderKind.FORGE) {
            String[] groups = {"forge", "fmlcore", "javafmllanguage",
                    "lowcodelanguage", "mclanguage"};
            for (String group : groups) {
                dirs.add(librariesDir.resolve(
                        ("net/minecraftforge/" + group + "/" + artifact)
                                .replace('/', '\\')));
            }
        } else if (spec.kind == LoaderKind.NEOFORGE) {
            // NeoForge 1.20.1 的目录布局与 Forge 接近，版本号段作为锚点递归找
            for (String root : new String[]{"net/neoforged", "net/minecraftforge"}) {
                Path rootDir = librariesDir.resolve(root.replace('/', '\\'));
                if (!Files.isDirectory(rootDir)) {
                    continue;
                }
                try (Stream<Path> stream = Files.walk(rootDir, 4)) {
                    stream.filter(Files::isDirectory)
                            .filter(p -> artifact.equals(
                                    p.getFileName() == null
                                            ? "" : p.getFileName().toString()))
                            .forEach(dirs::add);
                } catch (IOException e) {
                    context.logger.warn(LogModule.Launcher,
                            "扫描 NeoForge 运行时 jar 失败: " + e.getMessage());
                }
            }
        } else {
            return;
        }

        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(dir)) {
                List<Path> own = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> {
                            String name = p.getFileName().toString()
                                    .toLowerCase(Locale.ROOT);
                            if (!name.endsWith(".jar") || name.contains("-client")) {
                                return false;
                            }
                            return name.contains("universal")
                                    || name.startsWith("fmlcore-")
                                    || name.startsWith("javafmllanguage-")
                                    || name.startsWith("lowcodelanguage-")
                                    || name.startsWith("mclanguage-");
                        })
                        .sorted()
                        .collect(Collectors.toList());
                for (Path jar : own) {
                    jars.add(jar.toAbsolutePath().normalize());
                }
            } catch (IOException e) {
                context.logger.warn(LogModule.Launcher,
                        "读取加载器运行时 jar 失败: " + e.getMessage());
            }
        }
    }

    /**
     * 由 Maven 坐标推出仓库内相对路径
     *
     * 形如 net.minecraftforge:forge:1.20.1-47.4.28 → net/minecraftforge/forge/
     * 1.20.1-47.4.28/forge-1.20.1-47.4.28.jar；带 classifier 时拼在版本号后面
     *
     * @param coordinate Maven 坐标
     * @return 相对路径；坐标不合法时返回空串
     */
    private static String mavenPath(String coordinate) {
        if (coordinate == null || coordinate.isEmpty()) {
            return "";
        }
        String[] parts = coordinate.split(":");
        if (parts.length < 3) {
            return "";
        }

        String group = parts[0].replace('.', '/');
        String artifact = parts[1];
        String version = parts[2];
        String classifier = parts.length > 3 ? "-" + parts[3] : "";
        String extension = parts.length > 4 && !parts[4].isEmpty() ? parts[4] : "jar";

        return group + "/" + artifact + "/" + version + "/"
                + artifact + "-" + version + classifier + "." + extension;
    }

    /**
     * 选择执行安装器的 Java
     *
     * 安装器需要完整 JDK（含 java.desktop），所以优先用内置 jre-21；
     * 没有时依次退回启动器传入的 --game-java、路径规则里的 jre-17。
     *
     * @param context 加载器上下文
     * @param mcDir   .minecraft 根
     * @return Java 可执行文件路径；都找不到时返回 jre-21 的预期路径
     */
    private static Path resolveInstallJava(LoaderContext context, Path mcDir) {
        Path jre21 = mcDir.resolve("runtime")
                .resolve("jre-21")
                .resolve("bin")
                .resolve("java.exe");
        if (Files.exists(jre21)) {
            return jre21;
        }

        String gameJava = context.arguments.gameJava;
        if (gameJava != null && !gameJava.isEmpty() && Files.exists(Path.of(gameJava))) {
            return Path.of(gameJava);
        }

        if (Files.exists(context.paths.javaPath)) {
            return context.paths.javaPath;
        }
        // M04-018 修复：三级回退全部落空才到这，返回的 jre-21 路径已知
        // 不存在——必须告警，否则后续安装器 CreateProcess 报错看不出根因
        context.logger.warn(LogModule.Launcher,
                "安装用 Java 全部缺失（jre-21: " + jre21
                        + "，--game-java 无效，路径规则 " + context.paths.javaPath
                        + " 也不存在），安装器将无法启动，"
                        + "如需安装请先放置运行时");
        return jre21;
    }

    /**
     * 校验安装产物是否可用
     *
     * 安装器退出码为 0 不代表产物完整，这里再确认三件事：
     * 版本 json 存在、能解析、mainClass 与 libraries 都不为空。
     *
     * @param kind   加载器类型
     * @param result 安装结果
     * @throws InstallException 产物不可用
     */
    private static void validateProduct(LoaderKind kind, InstallResult result) throws InstallException {
        Path json = result.versionJson;
        if (json == null || !Files.exists(json)) {
            throw new InstallException(kind.getLabel() + " 安装产物缺少版本 json: " + json);
        }

        Map<String, Object> root;
        try {
            root = Json.parseObject(json);
        } catch (IOException | RuntimeException e) {
            throw new InstallException(kind.getLabel() + " 版本 json 解析失败: " + e.getMessage());
        }

        String mainClass = Json.string(root, "mainClass", "");
        if (mainClass.isEmpty()) {
            throw new InstallException(kind.getLabel()
                    + " 版本 json 缺少 mainClass: " + json);
        }

        int libraries = Json.array(root, "libraries").size();
        if (libraries == 0) {
            throw new InstallException(kind.getLabel()
                    + " 版本 json 没有任何 libraries: " + json);
        }
    }
}
