package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * GameProcessLauncher - 游戏进程拉起
 *
 * 文档依据：03 号文档 12.3 节、02 号接口文档 2.2 节
 *
 * 职责：
 *   · 用 ProcessBuilder 拉起游戏进程
 *   · classpath = 原版 jar + libraries + 加载器自身，模组由引导类装载
 *   · 主类使用 GameBootstrap，先建立模组沙盒再进入原版主类
 *   · 解压 natives、转发输出、等待退出
 *
 * 不负责：
 *   · 模组扫描与部署（由前置阶段负责）
 *   · 模组类加载细节（由 bootstrap\GameBootstrap 负责）
 *
 * 安全约束：
 *   · 游戏参数做白名单过滤，禁止覆盖用户名、UUID、令牌、目录等关键参数
 *   · 参数数量与长度设上限
 */
public class GameProcessLauncher {

    private static final Pattern ASSET_INDEX_PATTERN =
            Pattern.compile("\"assetIndex\"\\s*:\\s*\\{[^}]*\"id\"\\s*:\\s*\"([^\"]+)\"");

    /** 不允许由外部游戏参数覆盖的关键参数 */
    private static final Set<String> RESERVED_GAME_ARGS = Set.of(
            "--username", "--version", "--gameDir", "--assetsDir",
            "--assetIndex", "--uuid", "--accessToken", "--userType", "--versionType");

    private static final int MAX_EXTRA_ARGS = 256;
    private static final int MAX_ARG_LENGTH = 4096;

    private static final String BOOTSTRAP_CLASS = "com.newfogl.loader.bootstrap.GameBootstrap";
    private static final String MODS_ARG = "--newfogl-mods=";

    /**
     * 拉起游戏并等待退出
     *
     * @param javaPath            游戏 Java
     * @param mcDir               .minecraft 根
     * @param gameDir             游戏工作目录
     * @param assetsDir           assets 目录
     * @param gameVersion         游戏版本
     * @param jvmArgs             JVM 参数
     * @param username            玩家名
     * @param userUuid            玩家 UUID，空则按离线规则推导
     * @param extraGameArgs       外部游戏参数
     * @param disableMultiplayer  是否标记关闭多人游戏
     * @param fullscreen          是否全屏
     * @param language            语言，null 表示不修改
     * @param deployedModsDir     部署区目录，由引导类装载
     * @param logger              日志器
     * @return 游戏退出码；启动失败返回 -1
     */
    public static int launch(Path javaPath,
                             Path mcDir,
                             Path gameDir,
                             Path assetsDir,
                             String gameVersion,
                             List<String> jvmArgs,
                             String username,
                             String userUuid,
                             List<String> extraGameArgs,
                             boolean disableMultiplayer,
                             boolean fullscreen,
                             String language,
                             Path deployedModsDir,
                             NewFogLogger logger) {

        if (javaPath == null || !Files.exists(javaPath)) {
            logger.error(LogModule.Game, "Java 可执行文件不存在: " + javaPath);
            return -1;
        }

        // 实例目录优先：启动器把 1.20.1.jar / 1.20.1.json 放在 versions\{实例名}\ 下
        Path clientJar = gameDir.resolve(gameVersion + ".jar");
        Path versionJson = gameDir.resolve(gameVersion + ".json");

        // 兼容标准 .minecraft 布局：versions\<版本号>\<版本号>.jar
        if (!Files.exists(clientJar) || !Files.exists(versionJson)) {
            Path legacyDir = mcDir.resolve("versions/" + gameVersion);
            Path legacyJar = legacyDir.resolve(gameVersion + ".jar");
            Path legacyJson = legacyDir.resolve(gameVersion + ".json");
            if (Files.exists(legacyJar) && Files.exists(legacyJson)) {
                clientJar = legacyJar;
                versionJson = legacyJson;
            }
        }

        Path librariesDir = mcDir.resolve("libraries");

        if (!Files.exists(clientJar) || !Files.exists(versionJson)) {
            logger.error(LogModule.Game, "MC 核心缺失: " + clientJar);
            return -1;
        }
        if (!Files.exists(librariesDir)) {
            logger.error(LogModule.Game, "libraries 目录缺失: " + librariesDir);
            return -1;
        }

        try {
            // ============ 1. 读取版本清单 ============
            String versionJsonText = Files.readString(versionJson, StandardCharsets.UTF_8);
            String assetIndex = readAssetIndex(versionJsonText);
            logger.info(LogModule.Game, "assetIndex: " + assetIndex);

            // ============ 2. 准备 gameDir 与 natives ============
            Files.createDirectories(gameDir);
            Path nativesDir = gameDir.resolve("natives");

            GameOptionsInitializer.apply(gameDir, fullscreen, language, logger);

            if (isNativesExtracted(nativesDir)) {
                logger.info(LogModule.Game, "natives 已存在，跳过解压");
            } else {
                Files.createDirectories(nativesDir);
                logger.info(LogModule.Game, "解压 natives 到: " + nativesDir);
                extractNatives(librariesDir, versionJsonText, nativesDir);
            }

            // ============ 3. 构建 classpath：原版 + libraries + 加载器自身 ============
            List<Path> libJars = findJarsDeclaredInManifest(librariesDir, versionJsonText);
            logger.info(LogModule.Game, "classpath jar 数量: " + libJars.size()
                    + "（已从 libraries 全集中过滤）");

            StringBuilder cp = new StringBuilder();
            cp.append(toSlash(clientJar));
            for (Path jar : libJars) {
                cp.append(";").append(toSlash(jar));
            }

            String loaderClasspath = System.getProperty("java.class.path", "");
            if (loaderClasspath.isEmpty()) {
                logger.warn(LogModule.Game, "加载器自身 classpath 为空，沙盒引导可能不可用");
            } else {
                cp.append(";").append(loaderClasspath.replace('\\', '/'));
            }

            // ============ 4. 组装参数 ============
            String actualUsername = (username == null || username.isEmpty())
                    ? "Player" : username;

            String uuid = (userUuid == null || userUuid.isEmpty())
                    ? UUID.nameUUIDFromBytes(("OfflinePlayer:" + actualUsername)
                        .getBytes(StandardCharsets.UTF_8)).toString().replace("-", "")
                    : userUuid.replace("-", "");

            List<String> argLines = new ArrayList<>();
            if (jvmArgs != null) argLines.addAll(jvmArgs);
            if (disableMultiplayer) {
                argLines.add("-Dnewfogl.disableMultiplayer=true");
                logger.warn(LogModule.Game,
                        "已设置 -Dnewfogl.disableMultiplayer=true，游戏侧拦截待接入");
            }

            argLines.add("-Djava.library.path=" + toSlash(nativesDir));
            argLines.add("-cp");
            argLines.add(cp.toString());
            argLines.add(BOOTSTRAP_CLASS);

            // 引导类先识别这个参数，再把它剔除，其余原样交给游戏
            argLines.add(MODS_ARG + (deployedModsDir == null ? "" : toSlash(deployedModsDir)));

            argLines.add("--username");    argLines.add(actualUsername);
            argLines.add("--version");     argLines.add(gameVersion);
            argLines.add("--gameDir");     argLines.add(toSlash(gameDir));
            argLines.add("--assetsDir");   argLines.add(toSlash(assetsDir));
            argLines.add("--assetIndex");  argLines.add(assetIndex);
            argLines.add("--uuid");        argLines.add(uuid);
            argLines.add("--accessToken"); argLines.add("0");
            argLines.add("--userType");    argLines.add("legacy");
            argLines.add("--versionType"); argLines.add("NewFogL");

            int appended = appendExtraGameArgs(argLines, extraGameArgs, logger);
            logger.info(LogModule.Game, "外部游戏参数已附加: " + appended + " 个");

            Path argsFile = gameDir.resolve("launch-args.txt");
            StringBuilder af = new StringBuilder();
            for (String line : argLines) {
                af.append('"')
                  .append(line.replace("\\", "/").replace("\"", "\\\""))
                  .append('"')
                  .append('\n');
            }
            Files.writeString(argsFile, af.toString(), StandardCharsets.UTF_8);
            logger.info(LogModule.Game, "参数文件: " + argsFile.getFileName()
                    + " (" + argLines.size() + " 行)");

            // ============ 5. 启动进程 ============
            // 注意：不能使用 @参数文件。Java 17 读取 @file 时按系统编码（中文 Windows 为 GBK），
            // 而本文件按 UTF-8 写入，路径中的中文会变成乱码，导致找不到 GameBootstrap。
            // 直接传参数列表由 ProcessBuilder 负责宽字符转换，最稳妥。
            List<String> cmd = new ArrayList<>();
            cmd.add(javaPath.toAbsolutePath().toString());
            cmd.addAll(argLines);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(gameDir.toFile());
            pb.redirectErrorStream(true);

            logger.info(LogModule.Game,
                    "主类: " + BOOTSTRAP_CLASS + "，部署区: " + deployedModsDir);

            Process process = pb.start();
            logger.info(LogModule.Game, "游戏进程已启动, PID=" + process.pid());

            // ============ 6. 转发输出 ============
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        logger.info(LogModule.Game, line);
                    }
                } catch (IOException e) {
                    // 进程退出时流会断开，属于正常情况
                }
            });
            reader.setDaemon(true);
            reader.start();

            // ============ 7. 等待结束 ============
            int exitCode = process.waitFor();
            reader.join(2000);

            logger.info(LogModule.Game, "游戏进程退出, 退出码=" + exitCode);
            return exitCode;

        } catch (IOException e) {
            logger.error(LogModule.Game, "拉起游戏失败: " + e.getMessage());
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.error(LogModule.Game, "等待游戏进程被中断");
            return -1;
        }
    }

    /**
     * 追加外部游戏参数
     *
     * 安全约束：
     *   · 跳过会覆盖身份与目录的关键参数
     *   · 单个参数过长或总数过多时停止追加并记日志
     */
    private static int appendExtraGameArgs(List<String> argLines,
                                           List<String> extraArgs,
                                           NewFogLogger logger) {
        if (extraArgs == null || extraArgs.isEmpty()) {
            return 0;
        }

        int appended = 0;
        for (String arg : extraArgs) {
            if (arg == null || arg.isEmpty()) continue;

            if (appended >= MAX_EXTRA_ARGS) {
                logger.warn(LogModule.Game, "外部游戏参数过多，已截断");
                break;
            }
            if (arg.length() > MAX_ARG_LENGTH) {
                logger.warn(LogModule.Game, "外部游戏参数过长，已跳过");
                continue;
            }

            String key = arg;
            int eq = key.indexOf('=');
            if (eq > 0) key = key.substring(0, eq);

            if (RESERVED_GAME_ARGS.contains(key)) {
                logger.warn(LogModule.Game, "拒绝覆盖关键游戏参数: " + arg);
                continue;
            }

            argLines.add(arg);
            ++appended;
        }
        return appended;
    }

    private static String toSlash(Path p) {
        return p.toAbsolutePath().toString().replace('\\', '/');
    }

    /**
     * 判断是否为不适用于当前平台的 natives jar
     *
     * @param fileName jar 文件名
     * @return arm64 / x86 的 Windows natives 返回 true
     *
     * 说明：
     *   · 本项目只发布 64 位版本；这些 jar 里含有同名 DLL，
     *     一起解压会互相覆盖，导致游戏加载到错误架构的原生库
     */
    private static boolean isWrongArchNative(String fileName) {
        String n = fileName.toLowerCase();
        return n.contains("natives-windows-arm64") || n.contains("natives-windows-x86");
    }

    private static List<Path> findJarsDeclaredInManifest(Path librariesDir,
                                                         String versionJsonText) throws IOException {
        List<Path> result = new ArrayList<>();

        try (Stream<Path> stream = Files.walk(librariesDir)) {
            List<Path> all = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .filter(p -> !isWrongArchNative(p.getFileName().toString()))
                    .collect(Collectors.toList());

            for (Path jar : all) {
                String rel = librariesDir.relativize(jar).toString().replace('\\', '/');
                if (versionJsonText.contains("\"" + rel + "\"")) {
                    result.add(jar);
                }
            }
        }
        return result;
    }

    private static boolean isNativesExtracted(Path nativesDir) {
        if (!Files.exists(nativesDir)) return false;
        try (Stream<Path> stream = Files.list(nativesDir)) {
            return stream.anyMatch(p ->
                    p.getFileName().toString().toLowerCase().endsWith(".dll"));
        } catch (IOException e) {
            return false;
        }
    }

    private static void extractNatives(Path librariesDir,
                                       String versionJsonText,
                                       Path nativesDir) throws IOException {
        List<Path> nativeJars = new ArrayList<>();

        try (Stream<Path> stream = Files.walk(librariesDir)) {
            List<Path> all = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".jar")
                                && n.contains("natives")
                                && n.contains("windows")
                                && !isWrongArchNative(n);
                    })
                    .collect(Collectors.toList());

            for (Path jar : all) {
                String rel = librariesDir.relativize(jar).toString().replace('\\', '/');
                if (versionJsonText.contains("\"" + rel + "\"")) {
                    nativeJars.add(jar);
                }
            }
        }

        for (Path jar : nativeJars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                zip.stream()
                        .filter(e -> !e.isDirectory())
                        .filter(e -> e.getName().toLowerCase().endsWith(".dll"))
                        .forEach(entry -> {
                            try (InputStream in = zip.getInputStream(entry)) {
                                String simpleName = Path.of(entry.getName())
                                        .getFileName().toString();
                                Path target = nativesDir.resolve(simpleName);
                                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                            } catch (IOException e) {
                                // 单个 dll 失败，跳过
                            }
                        });
            }
        }
    }

    private static String readAssetIndex(String versionJsonText) {
        Matcher m = ASSET_INDEX_PATTERN.matcher(versionJsonText);
        if (m.find()) {
            return m.group(1);
        }
        return "5";
    }
}
