package com.newfogl.loader.launcher;

import com.newfogl.loader.util.Json;
import com.newfogl.loader.version.LoaderVersion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * ExternalLauncherSelfTest - 外部启动器接口的离线自检
 *
 * 文档依据：02 号接口文档 2.1 / 2.2 节（启动器调用加载器）
 *
 * 职责：
 *   · 验证标准 Minecraft 参数能换算成 NewFog 内部参数
 *   · 验证版本 json 的入口类、继承版本、参数与 libraries 布局
 *   · 在临时目录里真写一次 json 与加载器 jar 副本
 *
 * 不负责：
 *   · 真正拉起游戏（需要完整实例与 Java 17）
 *   · 启动器界面的兼容性（由具体启动器验证）
 *
 * 依赖：
 *   · ExternalLauncher / VersionJsonWriter - 被测对象
 *   · Json - 读回生成的文件
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.launcher.ExternalLauncherSelfTest
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ExternalLauncherSelfTest {

    private static int passed;
    private static int failed;

    private ExternalLauncherSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("newfog-ext-");
        try {
            checkConvert(temp);
            checkVersionJson(temp);
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 校验标准参数换算
     *
     * @param temp 临时目录
     * @throws Exception 路径解析失败
     */
    private static void checkConvert(Path temp) throws Exception {
        Path game = temp.resolve("versions").resolve("Demo").toAbsolutePath();
        Path mc = temp.toAbsolutePath();

        String[] converted = ExternalLauncher.convert(new String[]{
                "--version", "1.20.1",
                "--gameDir", game.toString(),
                "--username", "Steve",
                "--uuid", "0123456789abcdef",
                "--accessToken", "0",
                "--userType", "legacy",
                "--width", "1280",
                "--height", "720"
        });
        LaunchArguments parsed = LaunchArguments.parse(converted);

        check("纯数字版本不当作实例名，取 gameDir 目录名", "Demo".equals(parsed.instance));
        check("mods 指向 gameDir\\mods", parsed.modsDir.equals(game.resolve("mods")));
        check("缓存指向 .minecraft\\NewFogL\\cache\\实例",
                parsed.cacheDir.equals(mc.resolve("NewFogL").resolve("cache").resolve("Demo")));
        check("实例目录就是 gameDir", parsed.versionsDir.equals(game));
        check("mcDir 从 versions\\实例 上推两级", parsed.mcDirOverride != null
                && parsed.mcDirOverride.equals(mc));
        check("用户名与 UUID 被提取", "Steve".equals(parsed.playerName)
                && "0123456789abcdef".equals(parsed.playerUuid));
        check("窗口参数保留，令牌类参数不透传给游戏",
                parsed.gameArgs.contains("--width") && parsed.gameArgs.contains("1280")
                        && parsed.gameArgs.contains("--height")
                        && !parsed.gameArgs.contains("--accessToken")
                        && !parsed.gameArgs.contains("--userType"));
        check("离线占位令牌按 legacy 会话处理",
                "0".equals(parsed.accessToken) && "legacy".equals(parsed.userType));
        check("未指定游戏 Java 时沿用当前 JVM", !parsed.gameJava.isEmpty()
                && parsed.gameJava.contains("java"));

        // 正版令牌必须进入加载器，否则游戏按离线身份启动、皮肤不显示
        LaunchArguments online = LaunchArguments.parse(ExternalLauncher.convert(new String[]{
                "--version", "1.20.1",
                "--gameDir", game.toString(),
                "--username", "Alex",
                "--uuid", "fedcba9876543210",
                "--accessToken", "real-token",
                "--userType", "msa"
        }));
        check("正版令牌与 msa 类型被加载器接收",
                "real-token".equals(online.accessToken)
                        && "msa".equals(online.userType));
        check("正版令牌不出现在游戏参数里",
                !online.gameArgs.contains("--accessToken")
                        && !online.gameArgs.contains("real-token"));

        LaunchArguments explicit = LaunchArguments.parse(ExternalLauncher.convert(new String[]{
                "--newfog-instance", "Custom",
                "--version", "1.20.1",
                "--gameDir", game.toString()
        }));
        check("--newfog-instance 优先于 gameDir 名称", "Custom".equals(explicit.instance));

        LaunchArguments named = LaunchArguments.parse(ExternalLauncher.convert(new String[]{
                "--version", "NewFog-1.20.1",
                "--gameDir", game.toString()
        }));
        check("非纯数字 --version 作为实例名", "NewFog-1.20.1".equals(named.instance));
    }

    /**
     * 校验版本 json 与文件落盘
     *
     * @param temp 临时目录
     * @throws IOException 写入失败
     */
    private static void checkVersionJson(Path temp) throws IOException {
        String json = VersionJsonWriter.buildJson(
                "Demo", "1.20.1", LoaderVersion.VERSION, "abc123", 42);
        Map<String, Object> root = Json.asObject(Json.parse(json));
        check("mainClass 指向 ExternalLauncher",
                ExternalLauncher.class.getName().equals(Json.string(root, "mainClass", "")));
        check("inheritsFrom 保留原版版本",
                "1.20.1".equals(Json.string(root, "inheritsFrom", "")));
        check("game 参数带 --newfog-instance",
                json.contains("\"--newfog-instance\", \"Demo\""));

        Path mcDir = temp.resolve("mc");
        Path loaderJar = temp.resolve("fake-loader.jar");
        Files.createDirectories(mcDir);
        Files.write(loaderJar, "fake".getBytes(StandardCharsets.UTF_8));

        VersionJsonWriter.run(new String[]{
                "--mc-dir", mcDir.toString(),
                "--instance", "Demo",
                "--loader-jar", loaderJar.toString()
        });

        Path versionJson = mcDir.resolve("versions").resolve("Demo").resolve("Demo.json");
        Path library = mcDir.resolve("libraries").resolve("com/newfogl/newfog-loader")
                .resolve(LoaderVersion.VERSION)
                .resolve("newfog-loader-" + LoaderVersion.VERSION + ".jar");
        check("版本 json 已写出", Files.isRegularFile(versionJson));
        check("加载器 jar 已复制到 libraries 布局", Files.isRegularFile(library));

        if (Files.isRegularFile(versionJson)) {
            Map<String, Object> written = Json.parseObject(versionJson);
            List<Object> libraries = Json.array(written, "libraries");
            Map<String, Object> first = libraries.isEmpty()
                    ? Map.of() : Json.asObject(libraries.get(0));
            Map<String, Object> downloads = Json.object(first, "downloads");
            Map<String, Object> artifact = Json.object(downloads, "artifact");
            check("libraries 指向 maven 布局",
                    ("com/newfogl/newfog-loader/" + LoaderVersion.VERSION
                            + "/newfog-loader-" + LoaderVersion.VERSION + ".jar")
                            .equals(Json.string(artifact, "path", "")));
        }
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不影响结论
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }
}
