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
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * GameProcessLauncher - 游戏进程拉起
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.3 节
 *
 * 职责：
 *   · 用 ProcessBuilder 拉起 Java 17 游戏进程
 *   · 从 test-mc 的 libraries 构建 classpath
 *   · 解压 natives（LWJGL 的 .dll）到临时目录
 *   · 转发游戏 stdout/stderr 到日志（Game 模块）
 *   · 等待进程退出，返回退出码
 *
 * classpath 过滤：
 *   · 只包含 1.20.1.json 里声明的 jar
 *   · 排除 PCL 装的 NeoForge/Forge 库（Java 21 编译，Java 17 加载会崩）
 *
 * 参数传递：
 *   · 写入 launch-args.txt，用 Java 9+ 的 @argfile 引用
 *   · 绕开 Windows 命令行 32767 字符上限
 *
 * 被依赖：
 *   · Main - 阶段10 拉起游戏
 */
public class GameProcessLauncher {

    private static final Pattern ASSET_INDEX_PATTERN =
            Pattern.compile("\"assetIndex\"\\s*:\\s*\\{[^}]*\"id\"\\s*:\\s*\"([^\"]+)\"");

    public static int launch(Path javaPath,
                             Path mcDir,
                             Path gameDir,
                             Path assetsDir,
                             List<String> jvmArgs,
                             String username,
                             boolean fullscreen,
                             String language,
                             NewFogLogger logger) {

        if (javaPath == null || !Files.exists(javaPath)) {
            logger.error(LogModule.Game, "Java 可执行文件不存在: " + javaPath);
            return -1;
        }
        Path clientJar = mcDir.resolve("versions/1.20.1/1.20.1.jar");
        Path versionJson = mcDir.resolve("versions/1.20.1/1.20.1.json");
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

            // ============ 2. 准备 gameDir 和 natives ============
            Files.createDirectories(gameDir);
            Path nativesDir = gameDir.resolve("natives");

            // 写入 options.txt（全屏 / 语言）
            GameOptionsInitializer.apply(gameDir, fullscreen, language, logger);

            if (isNativesExtracted(nativesDir)) {
                logger.info(LogModule.Game, "natives 已存在，跳过解压");
            } else {
                Files.createDirectories(nativesDir);
                logger.info(LogModule.Game, "解压 natives 到: " + nativesDir);
                extractNatives(librariesDir, versionJsonText, nativesDir);
            }

            // ============ 3. 过滤 classpath ============
            List<Path> libJars = findJarsDeclaredInManifest(librariesDir, versionJsonText);
            logger.info(LogModule.Game, "classpath jar 数量: " + libJars.size()
                    + "（已从 libraries 全集中过滤）");

            StringBuilder cp = new StringBuilder();
            cp.append(toSlash(clientJar));
            for (Path jar : libJars) {
                cp.append(";").append(toSlash(jar));
            }

            // ============ 4. 组装参数 ============
            String actualUsername = (username == null || username.isEmpty())
                    ? "Player" : username;
            String uuid = UUID.nameUUIDFromBytes(
                    ("OfflinePlayer:" + actualUsername).getBytes(StandardCharsets.UTF_8))
                    .toString().replace("-", "");

            List<String> argLines = new ArrayList<>();
            if (jvmArgs != null) argLines.addAll(jvmArgs);

            argLines.add("-Djava.library.path=" + toSlash(nativesDir));
            argLines.add("-cp");
            argLines.add(cp.toString());
            argLines.add("net.minecraft.client.main.Main");
            argLines.add("--username");    argLines.add(actualUsername);
            argLines.add("--version");     argLines.add("1.20.1");
            argLines.add("--gameDir");     argLines.add(toSlash(gameDir));
            argLines.add("--assetsDir");   argLines.add(toSlash(assetsDir));
            argLines.add("--assetIndex");  argLines.add(assetIndex);
            argLines.add("--uuid");        argLines.add(uuid);
            argLines.add("--accessToken"); argLines.add("0");
            argLines.add("--userType");    argLines.add("legacy");
            argLines.add("--versionType"); argLines.add("NewFogL");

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
            List<String> cmd = new ArrayList<>();
            cmd.add(javaPath.toAbsolutePath().toString());
            cmd.add("@" + argsFile.toAbsolutePath());

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(gameDir.toFile());
            pb.redirectErrorStream(true);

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
                    // 忽略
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

    private static String toSlash(Path p) {
        return p.toAbsolutePath().toString().replace('\\', '/');
    }

    private static List<Path> findJarsDeclaredInManifest(Path librariesDir,
                                                         String versionJsonText) throws IOException {
        List<Path> result = new ArrayList<>();

        try (Stream<Path> stream = Files.walk(librariesDir)) {
            List<Path> all = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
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
                                && n.contains("windows");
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