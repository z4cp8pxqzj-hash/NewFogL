package com.newfogl.loader.launcher;

import com.newfogl.loader.version.LoaderVersion;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * VersionJsonWriter - 生成主流启动器可识别的版本 json
 *
 * 文档依据：02 号接口文档 2.1 / 2.2 节（启动器调用加载器）、
 *           11 号文档 3.11 节（入口按最大兼容性）
 *
 * 职责：
 *   · 在 {mcDir}\versions\{实例}\{实例}.json 写一个 inheritsFrom 原版版本的条目
 *   · 把加载器 jar 复制到 libraries 的 maven 布局位置，供启动器拼 classpath
 *   · mainClass 指向 ExternalLauncher，game 参数只带 --newfog-instance
 *
 * 不负责：
 *   · 拉起游戏（由 ExternalLauncher → LoaderPipeline 负责）
 *   · 修改原版版本 json、下载资源或安装加载器
 *
 * 用法：
 *   java -cp newfog-loader.jar com.newfogl.loader.launcher.VersionJsonWriter
 *        --mc-dir "D:\MC" --instance "NewFog-1.20.1"
 *        [--base-version 1.20.1] [--loader-jar <path>] [--loader-version 1.0.0]
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class VersionJsonWriter {

    /** 默认继承的原版版本 */
    private static final String DEFAULT_BASE_VERSION = "1.20.1";

    /** 加载器版本，用于 maven 目录名与 libraries 名称 */
    private static final String DEFAULT_LOADER_VERSION = LoaderVersion.VERSION;

    /** libraries 下的 maven 分组目录 */
    private static final String LIBRARY_GROUP = "com/newfogl/newfog-loader";

    /** 版本 json 的入口类 */
    private static final String ENTRY_CLASS = ExternalLauncher.class.getName();

    private VersionJsonWriter() {
    }

    /**
     * 命令行入口
     *
     * @param args 参数
     */
    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("[ERROR] [Launcher] " + e.getMessage());
            System.exit(6);
        } catch (IOException e) {
            System.err.println("[ERROR] [Launcher] 写版本 json 失败: " + e.getMessage());
            System.exit(5);
        }
    }

    /**
     * 生成版本 json 并复制加载器 jar
     *
     * @param args 参数
     * @throws IOException 读写失败
     */
    static void run(String[] args) throws IOException {
        String mcDir = null;
        String instance = null;
        String baseVersion = DEFAULT_BASE_VERSION;
        String loaderVersion = DEFAULT_LOADER_VERSION;
        String loaderJar = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--mc-dir":
                    mcDir = valueOf(args, i++, "--mc-dir");
                    break;
                case "--instance":
                    instance = valueOf(args, i++, "--instance");
                    break;
                case "--base-version":
                    baseVersion = valueOf(args, i++, "--base-version");
                    break;
                case "--loader-version":
                    loaderVersion = valueOf(args, i++, "--loader-version");
                    break;
                case "--loader-jar":
                    loaderJar = valueOf(args, i++, "--loader-jar");
                    break;
                default:
                    throw new IllegalArgumentException("无法识别的参数: " + args[i]);
            }
        }
        if (mcDir == null || mcDir.isEmpty()) {
            throw new IllegalArgumentException("缺少必填参数: --mc-dir");
        }
        if (instance == null || instance.isEmpty()) {
            throw new IllegalArgumentException("缺少必填参数: --instance");
        }

        Path root = Path.of(mcDir).toAbsolutePath().normalize();
        Path source = loaderJar == null || loaderJar.isEmpty()
                ? locateSelfJar() : Path.of(loaderJar).toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new IOException("加载器 jar 不存在: " + source);
        }

        Path library = root.resolve("libraries").resolve(LIBRARY_GROUP)
                .resolve(loaderVersion).resolve("newfog-loader-" + loaderVersion + ".jar");
        Files.createDirectories(library.getParent());
        // M04-005：加载器库 jar 落地改临时复制 + 原子替换，避免半截 jar
        Path libraryTmp = library.resolveSibling(library.getFileName().toString()
                + ".newfogl-tmp-" + Long.toHexString(System.nanoTime()));
        Files.copy(source, libraryTmp);
        try {
            Files.move(libraryTmp, library, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
            Files.move(libraryTmp, library, StandardCopyOption.REPLACE_EXISTING);
        }

        String sha1 = sha1(library);
        long size = Files.size(library);
        String json = buildJson(instance, baseVersion, loaderVersion, sha1, size);

        Path versionDir = root.resolve("versions").resolve(instance);
        Files.createDirectories(versionDir);
        Path target = versionDir.resolve(instance + ".json");
        // M04-005：版本 json 是外部启动器识别入口，截断即识别失败，原子写
        com.newfogl.loader.util.AtomicFiles.writeString(target, json,
                StandardCharsets.UTF_8);

        System.out.println("[信息] 版本 json: " + target);
        System.out.println("[信息] 加载器 jar: " + library + "（sha1 " + sha1 + "）");
        System.out.println("[信息] 在启动器里选择版本 " + instance + " 即可");
    }

    /**
     * 生成版本 json 文本
     *
     * @param instance      实例名，同时作为版本 id
     * @param baseVersion   继承的原版版本
     * @param loaderVersion 加载器版本
     * @param sha1          加载器 jar 的 SHA-1
     * @param size          加载器 jar 大小
     * @return json 文本
     */
    static String buildJson(String instance, String baseVersion, String loaderVersion,
                            String sha1, long size) {
        String libraryPath = LIBRARY_GROUP + "/" + loaderVersion
                + "/newfog-loader-" + loaderVersion + ".jar";
        return "{\n"
                + "  \"id\": \"" + escape(instance) + "\",\n"
                + "  \"inheritsFrom\": \"" + escape(baseVersion) + "\",\n"
                + "  \"type\": \"release\",\n"
                + "  \"mainClass\": \"" + ENTRY_CLASS + "\",\n"
                + "  \"arguments\": {\n"
                + "    \"game\": [\"--newfog-instance\", \"" + escape(instance) + "\"],\n"
                + "    \"jvm\": []\n"
                + "  },\n"
                + "  \"libraries\": [\n"
                + "    {\n"
                + "      \"name\": \"com.newfogl:newfog-loader:" + escape(loaderVersion) + "\",\n"
                + "      \"downloads\": {\n"
                + "        \"artifact\": {\n"
                + "          \"path\": \"" + libraryPath + "\",\n"
                + "          \"sha1\": \"" + escape(sha1) + "\",\n"
                + "          \"size\": " + size + "\n"
                + "        }\n"
                + "      }\n"
                + "    }\n"
                + "  ]\n"
                + "}\n";
    }

    /**
     * 定位当前加载器 jar
     *
     * @return jar 路径
     * @throws IOException 当前不是以 jar 形式运行
     */
    private static Path locateSelfJar() throws IOException {
        try {
            Path self = Path.of(VersionJsonWriter.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(self)) {
                return self;
            }
        } catch (URISyntaxException | RuntimeException e) {
            throw new IOException("无法定位加载器 jar，请用 --loader-jar 指定", e);
        }
        throw new IOException("当前不是以 jar 形式运行，请用 --loader-jar 指定加载器 jar");
    }

    /**
     * 计算文件 SHA-1
     *
     * @param file 文件
     * @return 十六进制小写摘要
     * @throws IOException 读取失败
     */
    private static String sha1(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("JVM 不支持 SHA-1", e);
        }
    }

    /**
     * 取参数值
     *
     * @param args  参数数组
     * @param index 当前下标
     * @param name  参数名
     * @return 参数值
     */
    private static String valueOf(String[] args, int index, String name) {
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException("参数缺少取值: " + name);
        }
        return args[index + 1];
    }

    /**
     * JSON 字符串转义
     *
     * @param text 原文
     * @return 转义后的文本
     */
    private static String escape(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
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
        return sb.toString();
    }
}
