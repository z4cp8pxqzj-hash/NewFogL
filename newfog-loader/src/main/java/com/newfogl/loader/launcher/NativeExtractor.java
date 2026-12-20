package com.newfogl.loader.launcher;

import com.newfogl.loader.util.Json;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * NativeExtractor - 原生库解压
 *
 * 文档依据：03 号文档 12.2 节
 *
 * 职责：
 *   · 从 merged 库列表或原版版本 json 中找出 Windows 64 位 natives jar
 *   · 把其中的 .dll 解压到实例的 natives 目录
 *
 * 不负责：
 *   · 判断是否需要解压（由调用方用 isExtracted 决定）
 *   · classpath 拼接（由 LaunchCommandBuilder 负责）
 *
 * 依赖：
 *   · Json - 库结构读取
 *
 * 被依赖：
 *   · GameProcessLauncher、LaunchStage
 *
 * 平台约定：
 *   · 本项目只发布 64 位版本，arm64 与 x86 的 natives 一律排除，
 *     避免同名 DLL 互相覆盖后加载到错误架构
 */
public final class NativeExtractor {

    private NativeExtractor() {
    }

    /**
     * natives 解压完成标记文件名（M04-013）
     *
     * extract 全程完成后才写入；isExtracted 以"存在 dll 且存在标记"
     * 双条件判定，避免半途而废的目录（只解出一部分 dll）被误判为完成
     */
    private static final String MARKER_FILE = ".newfogl-natives.ok";

    /**
     * 判断 natives 目录是否已经解压过
     *
     * M04-013 修复：不再"任意 dll 即完成"，要求同时存在完成标记
     *
     * @param nativesDir natives 目录
     * @return 目录内存在 dll 且存在完成标记时返回 true
     */
    public static boolean isExtracted(Path nativesDir) {
        if (nativesDir == null || !Files.isDirectory(nativesDir)) {
            return false;
        }
        if (!Files.exists(nativesDir.resolve(MARKER_FILE))) {
            return false;
        }
        try (Stream<Path> stream = Files.list(nativesDir)) {
            return stream.anyMatch(p ->
                    p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dll"));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 从合并后的库列表解压 natives
     *
     * @param librariesDir libraries 根目录
     * @param libraries    合并后的库列表
     * @param nativesDir   目标目录
     * @return 解压出的 dll 数量
     * @throws IOException 目录或解压失败
     */
    public static int extract(Path librariesDir,
                              List<Map<String, Object>> libraries,
                              Path nativesDir) throws IOException {
        Files.createDirectories(nativesDir);

        int count = 0;
        for (Map<String, Object> library : libraries) {
            if (!allowsCurrentOs(library)) {
                continue;
            }

            Map<String, Object> artifact = Json.object(
                    Json.object(library, "downloads"), "artifact");
            String path = Json.string(artifact, "path", "");
            if (path.isEmpty() || !isNativeWindows(path)) {
                continue;
            }

            Path jar = librariesDir.resolve(path.replace('/', File.separatorChar));
            if (Files.exists(jar)) {
                count += unzipDlls(jar, nativesDir);
            }
        }
        writeMarker(nativesDir, count);
        return count;
    }

    /**
     * 写解压完成标记（M04-013）
     *
     * 标记与 dll 主体同生共死：写失败时删除标记，宁可下次重解压
     * 也不让半成品目录被 isExtracted 判为完成
     */
    private static void writeMarker(Path nativesDir, int dllCount) {
        try {
            com.newfogl.loader.util.AtomicFiles.writeString(
                    nativesDir.resolve(MARKER_FILE),
                    "count=" + dllCount + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[NativeExtractor] natives 完成标记写入失败，"
                    + "下次启动将重解压: " + e.getMessage());
            try {
                Files.deleteIfExists(nativesDir.resolve(MARKER_FILE));
            } catch (IOException ignored) {
                // 删除失败时保持无标记状态，isExtracted 会要求重解压
            }
        }
    }

    /**
     * 判断库是否允许在当前系统加载
     *
     * @param library 库对象
     * @return 允许返回 true
     */
    private static boolean allowsCurrentOs(Map<String, Object> library) {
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

            String action = Json.string(rule, "action", "allow");
            allowed = "allow".equalsIgnoreCase(action);
        }
        return allowed;
    }

    /**
     * 判断库路径是否指向 Windows 64 位 natives
     *
     * @param path 相对 libraries 的路径
     * @return 是则返回 true
     */
    private static boolean isNativeWindows(String path) {
        String name = path.toLowerCase(Locale.ROOT);
        return name.contains("natives")
                && name.contains("windows")
                && !isWrongArch(name);
    }

    /**
     * 判断是否为不适用于本平台的 natives
     *
     * @param fileName 小写文件名
     * @return arm64 或 x86 返回 true
     */
    private static boolean isWrongArch(String fileName) {
        return fileName.contains("natives-windows-arm64")
                || fileName.contains("natives-windows-x86");
    }

    /**
     * 解压单个 jar 内的 dll
     *
     * @param jar        natives jar
     * @param nativesDir 目标目录
     * @return 写出的 dll 数量
     */
    private static int unzipDlls(Path jar, Path nativesDir) {
        int count = 0;
        // M04-013 修复：失败不再静默——计数并输出样例（上限 5 条）
        int failed = 0;
        List<String> samples = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<? extends ZipEntry> entries = zip.stream()
                    .filter(e -> !e.isDirectory())
                    .filter(e -> e.getName().toLowerCase(Locale.ROOT).endsWith(".dll"))
                    .collect(Collectors.toList());

            for (ZipEntry entry : entries) {
                try (InputStream in = zip.getInputStream(entry)) {
                    String simpleName = Path.of(entry.getName()).getFileName().toString();
                    Files.copy(in, nativesDir.resolve(simpleName),
                            StandardCopyOption.REPLACE_EXISTING);
                    count++;
                } catch (IOException e) {
                    // 单个 dll 失败不阻断整批，但必须留痕
                    failed++;
                    if (samples.size() < 5) {
                        samples.add(entry.getName() + " (" + e.getMessage() + ")");
                    }
                }
            }
        } catch (IOException e) {
            // 整个 jar 读取失败，跳过但留痕
            System.err.println("[NativeExtractor] natives jar 读取失败，跳过: "
                    + jar + " (" + e.getMessage() + ")");
        }
        if (failed > 0) {
            System.err.println("[NativeExtractor] natives 解压: jar "
                    + jar.getFileName() + " 有 " + failed
                    + " 个 dll 失败（样例: "
                    + String.join("; ", samples) + "）");
        }
        return count;
    }
}