package com.newfogl.loader.installer;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SilentLoaderInstaller - 三大加载器静默安装
 *
 * 文档依据：03 号文档第十一部分（安装器）、12.3 节（启动路径接管）
 *
 * 职责：
 *   · 在临时目录里静默执行官方安装器
 *   · 校验临时目录里确实生成了版本 json
 *   · 把版本目录搬进 NewFogL/loaders（不写进 versions），库按缺失补全
 *   · 成功后删除临时目录，失败时保留以便排查
 *
 * 不负责：
 *   · 下载与释放安装器（由启动器按 InstallerCatalog 准备）
 *   · 版本 json 合并与启动命令构建（由 VersionJsonMerger / LaunchCommandBuilder 负责）
 *
 * 依赖：
 *   · InstallerCatalog - 安装器版本、文件名、SHA-1
 *   · InstallResult    - 统一结果
 *   · NewFogLogger     - 日志
 *
 * 被依赖：
 *   · InstallStage - 加载器管线的安装阶段
 */
public final class SilentLoaderInstaller {

    /** 安装器最长执行时间：15 分钟 */
    private static final long TIMEOUT_MINUTES = 15;

    private final NewFogLogger logger;

    /**
     * @param logger 日志实例
     */
    public SilentLoaderInstaller(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 静默安装指定加载器
     *
     * @param spec         安装器描述，不能为 null
     * @param javaPath     执行安装器的 Java 21，不能为 null
     * @param mcDir        .minecraft 根目录
     * @param installerDir 安装器所在目录
     * @return 安装结果
     */
    public InstallResult install(InstallerCatalog.Spec spec,
                                 Path javaPath,
                                 Path mcDir,
                                 Path installerDir) {
        if (spec == null) {
            return InstallResult.failed("安装器清单为空");
        }

        Path marker = mcDir.resolve("NewFogL")
                .resolve("installers")
                .resolve(spec.kind.getKey() + "-" + spec.loaderVersion + ".done");

        // 安装产物放在启动器自己的目录里，不混进 versions。
        // 放 versions 时，目录名带着游戏版本号，很容易被当成实验版本删掉，
        // 删掉后整条启动链就断了
        Path store = loaderStore(mcDir, spec);

        Path installed = readInstalledJson(marker, store);
        if (installed != null) {
            logger.info(LogModule.Launcher,
                    spec.kind.getLabel() + " 已安装，复用: " + installed.getParent().getFileName());
            return InstallResult.ok(installed.getParent().getFileName().toString(),
                    installed, "已安装，跳过");
        }

        // 只有真要跑安装器时才需要 Java：已经装好的情况上面直接复用，
        // 不该因为找不到 JDK 就把一个装好的加载器判成失败
        if (javaPath == null || !Files.isRegularFile(javaPath)) {
            return InstallResult.failed("未找到可用于运行安装器的 Java 21");
        }

        Path tempDir = mcDir.resolve("NewFogL")
                .resolve("temp")
                .resolve("installer")
                .resolve(spec.kind.getKey() + "-" + spec.loaderVersion
                        + "-" + System.currentTimeMillis());

        String source;
        try {
            Files.createDirectories(tempDir);

            source = "installer";
            String error = runInstaller(spec, javaPath, installerDir, mcDir, tempDir);
            if (error != null) {
                logger.error(LogModule.Launcher, error);
                return InstallResult.failed(error + "\n临时目录保留: " + tempDir);
            }

            Path tempJson = findVersionJson(tempDir, spec);
            if (tempJson == null) {
                String message = spec.kind.getLabel()
                        + " 安装产物里没有找到版本 json\n临时目录保留: " + tempDir;
                logger.error(LogModule.Launcher, message);
                return InstallResult.failed(message);
            }

            String versionId = tempJson.getParent().getFileName().toString();

            mergeVersion(tempJson.getParent(), store);
            int copiedLibraries = mergeLibraries(tempDir, mcDir);

            Path mergedJson = store.resolve(versionId).resolve(versionId + ".json");
            if (!Files.exists(mergedJson)) {
                String message = "合并后仍未找到版本 json: " + mergedJson
                        + "\n临时目录保留: " + tempDir;
                logger.error(LogModule.Launcher, message);
                return InstallResult.failed(message);
            }

            writeMarker(marker, versionId, source);
            deleteTree(tempDir);

            String detail = "安装完成，libraries 新增 " + copiedLibraries + " 个文件";
            logger.info(LogModule.Launcher,
                    spec.kind.getLabel() + " " + detail + "，版本目录: " + versionId);
            return InstallResult.ok(versionId, mergedJson, detail);

        } catch (IOException e) {
            String message = spec.kind.getLabel() + " 静默安装失败: " + e.getMessage()
                    + "\n临时目录保留: " + tempDir;
            logger.error(LogModule.Launcher, message);
            return InstallResult.failed(message);
        }
    }

    // ------------------------------------------------------------------
    // 安装器执行
    // ------------------------------------------------------------------

    /**
     * 把启动器传入的代理转成安装器 JVM 参数
     *
     * 说明：
     *   · 优先用 newfogl.systemProxy（启动器从 Windows 注册表读到的 host:port）
     *   · 没有时退回当前 JVM 的 http.proxyHost / http.proxyPort
     *   · 显式关闭 useSystemProxies，避免把 HTTP 代理误当 SOCKS
     *
     * @param command 安装器命令
     */
    private void appendProxyArgs(List<String> command) {
        String host;
        String port;

        final String proxy = System.getProperty("newfogl.systemProxy", "").trim();
        if (!proxy.isEmpty()) {
            int colon = proxy.lastIndexOf(':');
            if (colon <= 0 || colon + 1 >= proxy.length()) {
                return;
            }
            host = proxy.substring(0, colon);
            port = proxy.substring(colon + 1);
        } else {
            host = System.getProperty("http.proxyHost", "").trim();
            port = System.getProperty("http.proxyPort", "").trim();
            if (host.isEmpty() || port.isEmpty()) {
                return;
            }
        }

        command.add("-Dhttp.proxyHost=" + host);
        command.add("-Dhttp.proxyPort=" + port);
        command.add("-Dhttps.proxyHost=" + host);
        command.add("-Dhttps.proxyPort=" + port);
        command.add("-Djava.net.useSystemProxies=false");
        command.add("-Dhttp.nonProxyHosts=localhost|127.*|::1");
    }

    /**
     * 在临时目录里执行官方安装器
     *
     * @param spec         安装器描述
     * @param javaPath     执行安装器的 Java
     * @param installerDir 安装器目录
     * @param mcDir        真实 .minecraft 根，仅用于复制原版骨架
     * @param tempDir      临时目标目录
     * @return 失败原因；成功返回 null
     */
    private String runInstaller(InstallerCatalog.Spec spec,
                                Path javaPath,
                                Path installerDir,
                                Path mcDir,
                                Path tempDir) {
        if (javaPath == null || !Files.exists(javaPath)) {
            return "执行安装器的 Java 不存在: " + javaPath;
        }

        Path installer = installerDir.resolve(spec.fileName);
        if (!Files.exists(installer)) {
            return "找不到 " + spec.kind.getLabel() + " 安装器: " + installer
                    + "\n请把安装器放到该目录：\n" + spec.url;
        }

        // 非默认版本无法预知 SHA-1，清单会留空；空值表示跳过校验
        if (!spec.sha1.isEmpty()) {
            String sha1 = sha1(installer);
            if (!spec.sha1.equalsIgnoreCase(sha1)) {
                return "安装器校验失败: " + installer
                        + "\n期望 SHA-1: " + spec.sha1
                        + "\n实际 SHA-1: " + (sha1.isEmpty() ? "读取失败" : sha1);
            }
        }

        try {
            if (!prepareVanillaSkeleton(tempDir, mcDir, spec.mcVersion)) {
                return "找不到原版 " + spec.mcVersion + " 版本文件，无法执行安装器";
            }
        } catch (IOException e) {
            return "准备安装器前置文件失败: " + e.getMessage();
        }

        List<String> command = new ArrayList<>();
        command.add(javaPath.toString());
        // 安装器都是 Java 程序。中文 Windows 上 Java 的 stdout 默认按 GBK 编码，
        // 而 Fabric 安装器自己按 UTF-8 输出，混着解码必然有一边乱码。
        // 这里统一把安装器子进程的 stdout/stderr 锁到 UTF-8，读取端也只按 UTF-8 解
        command.add("-Dstdout.encoding=UTF-8");
        command.add("-Dstderr.encoding=UTF-8");
        command.add("-Dfile.encoding=UTF-8");
        // 安装器自己也要走代理：否则下载库或映射表时会直连超时
        appendProxyArgs(command);
        command.add("-jar");
        command.add(installer.toString());

        if (spec.kind == LoaderKind.FABRIC) {
            command.add("client");
            command.add("-dir");
            command.add(tempDir.toString());
            command.add("-mcversion");
            command.add(spec.mcVersion);
            command.add("-loader");
            command.add(spec.loaderVersion);
            command.add("-noprofile");
        } else {
            command.add("--installClient");
            command.add(tempDir.toString());
        }

        // NeoForge 的专用库放在 maven.neoforged.net，这个域名在部分网络下不可达，
        // 安装器会在下载阶段直接失败。先把库按镜像下到临时目录，
        // 安装器检测到文件已存在且校验通过就不再下载
        if (spec.kind == LoaderKind.NEOFORGE) {
            prefetchLibraries(installer, tempDir, mcDir);
        }

        logger.info(LogModule.Launcher,
                "执行 " + spec.kind.getLabel() + " 安装器，目标临时目录: " + tempDir);

        RunOutcome outcome = runOnce(command, tempDir);
        if (outcome.error != null) {
            return outcome.error;
        }
        if (outcome.exitCode == 0) {
            return null;
        }

        // Fabric 安装器在 Windows 上会把信任库强制换成 Windows-ROOT。
        // 个别磁盘或受限环境下加载该系统证书库会报 error 5，SSL 初始化失败，
        // 元数据拉不到就直接退出。同一份 Java 换到系统盘目录下却正常，
        // 所以这里把 Java 复制到本地目录再试一次，而不是让用户手动换 JDK
        if (isTrustStoreFailure(outcome.tail)) {
            Path localJava = copyJavaToLocal(javaPath);
            if (localJava != null) {
                List<String> retry = new ArrayList<>(command);
                retry.set(0, localJava.toString());
                logger.warn(LogModule.Launcher,
                        "安装器访问系统证书库失败，改用本地 Java 副本重试: " + localJava);

                RunOutcome second = runOnce(retry, tempDir);
                if (second.error != null) {
                    return second.error;
                }
                if (second.exitCode == 0) {
                    return null;
                }
                return failureMessage(spec, second.exitCode, second.tail);
            }
        }

        return failureMessage(spec, outcome.exitCode, outcome.tail);
    }

    /**
     * 单次执行安装器
     *
     * @param command 完整命令行
     * @param workDir 工作目录（临时安装目录）
     * @return 退出码与输出尾巴；执行层面失败时 error 非空
     */
    private RunOutcome runOnce(List<String> command, Path workDir) {
        // 安装器子进程已被 -Dstdout.encoding=UTF-8 锁到 UTF-8，读取端也只按 UTF-8 解。
        // 解码器默认是替换模式，遇到非 UTF-8 字节会变成问号，不会抛异常中断安装
        Charset outputCharset = StandardCharsets.UTF_8;

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workDir.toFile());
        builder.redirectErrorStream(true);

        StringBuilder tail = new StringBuilder();
        try {
            Process process = builder.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), outputCharset))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    logger.info(LogModule.Launcher, "[Installer] " + line);
                    tail.append(line).append('\n');
                    if (tail.length() > 4000) {
                        tail.delete(0, tail.length() - 4000);
                    }
                }
            }

            if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                return RunOutcome.error("安装器超时（" + TIMEOUT_MINUTES + " 分钟）");
            }
            return RunOutcome.of(process.exitValue(), tail.toString());

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RunOutcome.error("安装器被中断");
        } catch (IOException e) {
            return RunOutcome.error("安装器执行失败: " + e.getMessage());
        }
    }

    /**
     * 把安装器的失败翻译成给人看的原因
     *
     * @param spec     安装器描述
     * @param exitCode 退出码
     * @param tail     输出尾巴
     * @return 失败原因
     */
    private String failureMessage(InstallerCatalog.Spec spec, int exitCode, String tail) {
        if (tail.contains("java/awt") || tail.contains("java.desktop")) {
            return spec.kind.getLabel()
                    + " 安装器需要完整 JDK（含 java.desktop），当前是精简运行环境";
        }
        return spec.kind.getLabel() + " 安装器退出码异常: " + exitCode;
    }

    /**
     * 判断失败是否属于“访问系统证书库”这一类
     *
     * @param tail 输出尾巴
     * @return 命中返回 true
     */
    private boolean isTrustStoreFailure(String tail) {
        if (tail == null || tail.isEmpty()) {
            return false;
        }
        return tail.contains("problem accessing trust store")
                || tail.contains("NoSuchAlgorithmException")
                || tail.contains("Windows-ROOT");
    }

    /**
     * 把当前 Java 复制到本地应用数据目录，返回可执行文件路径
     *
     * 说明：
     *   · 目标目录已经存在时直接复用，不会每次安装都复制
     *   · 复制失败返回 null，调用方按原失败处理
     *
     * @param javaPath 原 java.exe
     * @return 副本的 java.exe；失败返回 null
     */
    private Path copyJavaToLocal(Path javaPath) {
        try {
            Path home = javaPath.toAbsolutePath().getParent();
            if (home == null || home.getParent() == null) {
                return null;
            }
            home = home.getParent();   // .../bin/java.exe → Java 根目录

            String base = System.getenv("LOCALAPPDATA");
            if (base == null || base.isEmpty()) {
                base = System.getProperty("java.io.tmpdir", ".");
            }

            Path dest = Path.of(base).resolve("NewFogL")
                    .resolve("runtime").resolve("jre-installer");
            Path destJava = dest.resolve("bin").resolve("java.exe");
            if (Files.isRegularFile(destJava)) {
                return destJava;
            }

            logger.info(LogModule.Launcher, "正在把 Java 复制到本地目录: " + dest);
            List<Path> paths;
            try (Stream<Path> stream = Files.walk(home)) {
                paths = stream.collect(Collectors.toList());
            }
            for (Path src : paths) {
                Path target = dest.resolve(home.relativize(src).toString());
                if (Files.isDirectory(src)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            return Files.isRegularFile(destJava) ? destJava : null;
        } catch (Exception e) {
            logger.warn(LogModule.Launcher, "复制 Java 失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 一次安装器执行的结果
     */
    private static final class RunOutcome {
        final int exitCode;
        final String tail;
        final String error;

        private RunOutcome(int exitCode, String tail, String error) {
            this.exitCode = exitCode;
            this.tail = tail;
            this.error = error;
        }

        static RunOutcome of(int exitCode, String tail) {
            return new RunOutcome(exitCode, tail, null);
        }

        static RunOutcome error(String message) {
            return new RunOutcome(-1, "", message);
        }
    }

    /**
     * 预下载安装器声明的库
     *
     * NeoForge 1.20.1 的专用库放在 maven.neoforged.net，该域名在部分网络下不可达，
     * 安装器会在下载阶段直接失败。这里先按镜像地址把库放进临时目录，
     * 安装器检测到文件已存在且校验通过时会跳过下载。
     *
     * 不负责：
     *   · 校验 SHA-1（安装器自己会做）
     *   · 覆盖已存在的库
     *
     * @param installer 安装器 jar
     * @param tempDir   安装器目标目录；它只认这里的 libraries
     * @param mcDir     .minecraft 根目录；库里已有的文件从这里复用
     */
    private void prefetchLibraries(Path installer, Path tempDir, Path mcDir) {
        // 安装器按 --installClient 的目标目录检查库，所以必须下到临时目录；
        // 真实 libraries 里已有的文件直接复制过来，避免重复下载
        Path targetRoot = tempDir.resolve("libraries");
        Path cachedRoot = mcDir.resolve("libraries");
        int downloaded = 0;
        int skipped = 0;
        int mirrored = 0;

        try (ZipFile zip = new ZipFile(installer.toFile())) {
            // version.json 是最终版本清单，install_profile.json 是安装期处理器清单，
            // 两者都可能有需要下载的库，只读一份会漏掉 asm / trove 之类的依赖
            for (String name : new String[]{"version.json", "install_profile.json"}) {
                Map<String, Object> root = readJsonEntry(zip, name);
                if (root == null) continue;

                for (Object item : Json.array(root, "libraries")) {
                    Map<String, Object> library = Json.asObject(item);
                    if (library == null) continue;

                    Map<String, Object> downloads = Json.object(library, "downloads");
                    if (downloads == null) continue;

                    Map<String, Object> artifact = Json.object(downloads, "artifact");
                    if (artifact == null) continue;

                    String relative = Json.string(artifact, "path", "");
                    String url = Json.string(artifact, "url", "");
                    if (relative.isEmpty() || url.isEmpty()) continue;

                    Path target = targetRoot.resolve(relative);
                    Path cached = cachedRoot.resolve(relative);
                    try {
                        if (Files.exists(target) && Files.size(target) > 0) {
                            skipped++;
                            continue;
                        }
                        Files.createDirectories(target.getParent());
                        if (Files.exists(cached) && Files.size(cached) > 0) {
                            Files.copy(cached, target, StandardCopyOption.REPLACE_EXISTING);
                            skipped++;
                            continue;
                        }
                        String finalUrl = mirrorUrl(url);
                        if (!finalUrl.equals(url)) {
                            mirrored++;
                        }
                        if (downloadTo(finalUrl, target)) {
                            downloaded++;
                        }
                    } catch (IOException e) {
                        logger.warn(LogModule.Launcher,
                                "预下载失败: " + relative + "，" + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            logger.warn(LogModule.Launcher,
                    "读取安装器清单失败，跳过库预下载: " + e.getMessage());
        }

        if (downloaded > 0 || skipped > 0) {
            // BMCLAPI 协议规定：使用它的程序必须在下载界面或其他可视部分标明来源
            logger.info(LogModule.Launcher,
                    "库预下载完成：新增 " + downloaded + " 个（其中 " + mirrored
                            + " 个经 BMCLAPI 镜像，来源 bmclapi2.bangbang93.com），复用 "
                            + skipped + " 个");
        }
    }

    /**
     * 读取安装器 jar 内的 JSON 条目
     *
     * @param zip  已打开的安装器 jar
     * @param name 条目名
     * @return 解析后的对象；条目不存在或解析失败返回 null
     */
    private Map<String, Object> readJsonEntry(ZipFile zip, String name) {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return Json.asObject(Json.parse(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            logger.warn(LogModule.Launcher,
                    "解析安装器条目失败: " + name + "，" + e.getMessage());
            return null;
        }
    }

    /**
     * 把官方仓库地址换成镜像地址
     *
     * 只替换 maven.neoforged.net；其它仓库当前网络可达，保持原样。
     *
     * 来源说明：
     *   · 镜像为 BMCLAPI，由 bangbang93 维护，对外公开供启动器调用
     *   · 协议规定使用方必须在下载界面或其他可视部分标明来源，
     *     所以预下载结束时会写一条带来源的日志
     *
     * @param url 官方地址
     * @return 实际使用的地址
     */
    private String mirrorUrl(String url) {
        String marker = "maven.neoforged.net/releases/";
        int index = url.indexOf(marker);
        if (index < 0) {
            return url;
        }
        return "https://bmclapi2.bangbang93.com/maven/"
                + url.substring(index + marker.length());
    }

    /**
     * 下载单个文件
     *
     * @param url    下载地址
     * @param target 目标文件
     * @return 成功返回 true
     */
    private boolean downloadTo(String url, Path target) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(90000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "NewFogL");

            int code = connection.getResponseCode();
            if (code != 200) {
                logger.warn(LogModule.Launcher,
                        "预下载返回 HTTP " + code + ": " + url);
                return false;
            }

            try (InputStream in = connection.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return Files.size(target) > 0;
        } catch (IOException e) {
            logger.warn(LogModule.Launcher,
                    "预下载失败: " + url + "，" + e.getMessage());
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * 给安装器准备最小可用环境
     *
     * Forge 安装器要读 launcher_profiles.json，Fabric 安装器要读原版 version json，
     * 两者缺一个就会直接退出，所以临时目录里必须先摆好这两样。
     *
     * @param tempDir    临时目录
     * @param mcDir      真实 .minecraft 根
     * @param mcVersion  目标原版版本号
     * @return 原版文件齐备返回 true
     * @throws IOException 复制失败
     */
    private boolean prepareVanillaSkeleton(Path tempDir, Path mcDir,
                                           String mcVersion) throws IOException {
        Path sourceDir = findVanillaDir(mcDir, mcVersion);
        if (sourceDir == null) {
            return false;
        }
        Path sourceJson = sourceDir.resolve(mcVersion + ".json");

        Path targetDir = tempDir.resolve("versions").resolve(mcVersion);
        Files.createDirectories(targetDir);
        Files.copy(sourceJson, targetDir.resolve(mcVersion + ".json"),
                StandardCopyOption.REPLACE_EXISTING);

        Path sourceJar = sourceDir.resolve(mcVersion + ".jar");
        if (Files.exists(sourceJar)) {
            Files.copy(sourceJar, targetDir.resolve(mcVersion + ".jar"),
                    StandardCopyOption.REPLACE_EXISTING);
        }

        Path profiles = tempDir.resolve("launcher_profiles.json");
        Files.writeString(profiles,
                "{\"profiles\":{},\"settings\":{},\"version\":3}",
                StandardCharsets.UTF_8);
        return true;
    }

    /**
     * 找一份可用的原版版本目录
     *
     * 标准布局是 versions/<版本号>，但导入的实例会把原版文件放在自己的版本目录里，
     * 例如 versions/实例名/<版本号>.json。这里按运行时实际存在的文件判断，
     * 不写死目录名，避免导入的实例一律装不上。
     *
     * 优先级：
     *   1. versions/<版本号>/<版本号>.json
     *   2. versions 下任意含 <版本号>.json 的子目录
     *
     * @param mcDir     真实 .minecraft 根
     * @param mcVersion 目标原版版本号
     * @return 原版版本目录；找不到返回 null
     * @throws IOException 列目录失败
     */
    private Path findVanillaDir(Path mcDir, String mcVersion) throws IOException {
        Path standard = mcDir.resolve("versions").resolve(mcVersion);
        if (Files.exists(standard.resolve(mcVersion + ".json"))) {
            return standard;
        }

        Path versionsDir = mcDir.resolve("versions");
        if (!Files.isDirectory(versionsDir)) {
            return null;
        }

        try (Stream<Path> stream = Files.list(versionsDir)) {
            List<Path> dirs = stream.filter(Files::isDirectory).collect(Collectors.toList());
            for (Path dir : dirs) {
                String name = dir.getFileName().toString();
                // 跳过合并过程中的临时目录
                if (name.contains(".tmp-")) {
                    continue;
                }
                if (Files.exists(dir.resolve(mcVersion + ".json"))) {
                    return dir;
                }
            }
        }
        return null;
    }

    /**
     * 加载器安装产物的存放目录
     *
     * 位置：NewFogL/loaders/加载器/游戏版本
     * 放在这里而不是 versions，是为了让 versions 目录只保留真正的游戏版本，
     * 避免安装产物被误认为可以删除的实验版本。
     *
     * @param mcDir 真实 .minecraft 根
     * @param spec  安装器描述
     * @return 存放根目录
     */
    private Path loaderStore(Path mcDir, InstallerCatalog.Spec spec) {
        return mcDir.resolve("NewFogL")
                .resolve("loaders")
                .resolve(spec.kind.getKey())
                .resolve(spec.mcVersion);
    }

    // ------------------------------------------------------------------
    // 合并到真实目录
    // ------------------------------------------------------------------

    /**
     * 把临时版本目录整体搬到存放根目录
     *
     * 先复制到同级 .tmp 目录；已有旧版本目录时先改名让位（.old），
     * 新目录就位成功后再清理让位副本，就位失败把旧目录滚回来——
     * 旧实现"先删旧目录再改名"存在删除与改名之间的非原子窗口
     * （M01-003 修复，docs/12 B3）。
     *
     * @param sourceVersionDir 临时目录里的版本目录
     * @param storeRoot        安装产物存放根目录
     * @throws IOException 复制或改名失败
     */
    private void mergeVersion(Path sourceVersionDir, Path storeRoot) throws IOException {
        String versionId = sourceVersionDir.getFileName().toString();
        Files.createDirectories(storeRoot);

        Path target = storeRoot.resolve(versionId);
        Path staging = storeRoot.resolve(versionId + ".tmp-" + System.nanoTime());

        copyTree(sourceVersionDir, staging);
        Path retired = null;
        if (Files.exists(target)) {
            // 让位而非删除：新目录就位前旧版本目录始终完整存在
            retired = storeRoot.resolve(versionId + ".old-" + System.nanoTime());
            Files.move(target, retired);
        }
        try {
            Files.move(staging, target);
        } catch (IOException moveFailed) {
            // 就位失败：回滚让位副本，避免存放根内该版本彻底缺失
            if (retired != null) {
                try {
                    Files.move(retired, target);
                } catch (IOException rollbackFailed) {
                    throw new IOException("版本目录回滚失败: " + retired
                            + "（原错误: " + moveFailed.getMessage() + "）", rollbackFailed);
                }
            }
            throw moveFailed;
        }
        if (retired != null) {
            deleteTree(retired);
        }
    }

    /**
     * 把临时 libraries 补进真实 libraries
     *
     * 只补缺失或大小不同的文件，已有且大小一致的直接跳过。
     * 安装产物里的库有上万个文件，全量复制太慢，这一步能省掉绝大部分。
     *
     * @param tempDir 临时目录
     * @param mcDir   真实 .minecraft 根
     * @return 实际复制的文件数
     * @throws IOException 复制失败
     */
    private int mergeLibraries(Path tempDir, Path mcDir) throws IOException {
        Path source = tempDir.resolve("libraries");
        if (!Files.isDirectory(source)) {
            return 0;
        }

        Path targetRoot = mcDir.resolve("libraries");
        int copied = 0;

        List<Path> files;
        try (Stream<Path> stream = Files.walk(source)) {
            files = stream.filter(Files::isRegularFile).collect(Collectors.toList());
        }

        for (Path file : files) {
            Path target = targetRoot.resolve(source.relativize(file).toString());
            if (Files.exists(target) && Files.size(target) == Files.size(file)) {
                continue;
            }
            Files.createDirectories(target.getParent());
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            copied++;
        }
        return copied;
    }

    // ------------------------------------------------------------------
    // 文件与目录工具
    // ------------------------------------------------------------------

    /**
     * 在临时目录里找安装器生成的版本 json
     *
     * @param tempDir 临时目录
     * @param spec    安装器描述
     * @return 版本 json；找不到返回 null
     * @throws IOException 列目录失败
     */
    private Path findVersionJson(Path tempDir, InstallerCatalog.Spec spec) throws IOException {
        Path versionsDir = tempDir.resolve("versions");

        Path hint = versionsDir.resolve(spec.versionIdHint)
                .resolve(spec.versionIdHint + ".json");
        if (Files.exists(hint)) {
            return hint;
        }
        if (!Files.isDirectory(versionsDir)) {
            return null;
        }

        Path best = null;
        long bestTime = -1;
        try (Stream<Path> stream = Files.list(versionsDir)) {
            for (Path dir : stream.filter(Files::isDirectory).collect(Collectors.toList())) {
                String name = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!name.contains(spec.versionToken.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                Path json = dir.resolve(dir.getFileName().toString() + ".json");
                if (!Files.exists(json)) {
                    continue;
                }
                long modified = Files.getLastModifiedTime(json).toMillis();
                if (modified > bestTime) {
                    bestTime = modified;
                    best = json;
                }
            }
        }
        return best;
    }

    /**
     * 读取安装标记里记录的版本 json
     *
     * @param marker    标记文件
     * @param storeRoot 安装产物存放根目录
     * @return 版本 json；标记缺失或指向的文件不存在时返回 null
     */
    private Path readInstalledJson(Path marker, Path storeRoot) {
        if (!Files.exists(marker)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(marker, StandardCharsets.UTF_8)) {
                if (!line.startsWith("version=")) {
                    continue;
                }
                String versionId = line.substring("version=".length()).trim();
                if (versionId.isEmpty()) {
                    continue;
                }
                Path json = storeRoot.resolve(versionId).resolve(versionId + ".json");
                if (Files.exists(json)) {
                    return json;
                }
            }
        } catch (IOException e) {
            logger.warn(LogModule.Launcher, "读取安装标记失败: " + e.getMessage());
        }
        return null;
    }

    /**
     * 写安装标记
     *
     * @param marker    标记文件
     * @param versionId 版本目录名
     * @param source    安装来源
     * @throws IOException 写入失败
     */
    private void writeMarker(Path marker, String versionId, String source) throws IOException {
        Files.createDirectories(marker.getParent());
        Files.writeString(marker,
                "version=" + versionId + System.lineSeparator()
                        + "source=" + source + System.lineSeparator()
                        + "installedAt=" + LocalDateTime.now() + System.lineSeparator(),
                StandardCharsets.UTF_8);
    }

    /**
     * 递归复制目录
     *
     * @param source 源目录
     * @param target 目标目录
     * @throws IOException 复制失败
     */
    private void copyTree(Path source, Path target) throws IOException {
        List<Path> paths;
        try (Stream<Path> stream = Files.walk(source)) {
            paths = stream.collect(Collectors.toList());
        }
        for (Path path : paths) {
            Path dest = target.resolve(source.relativize(path).toString());
            if (Files.isDirectory(path)) {
                Files.createDirectories(dest);
            } else {
                Files.createDirectories(dest.getParent());
                Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * 递归删除目录
     *
     * @param root 目录
     * @throws IOException 删除失败
     */
    private void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        List<Path> paths;
        try (Stream<Path> stream = Files.walk(root)) {
            paths = stream.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        }
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }

    /**
     * 计算文件 SHA-1
     *
     * @param file 文件
     * @return 小写十六进制；读取失败返回空串
     */
    private String sha1(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (var in = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest()) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}