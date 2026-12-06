package com.newfogl.loader.scanner;

import com.newfogl.loader.model.LoaderTag;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * LoaderDetector - 加载器归属判定器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.2 节
 *
 * 职责：
 *   · 判断一个 jar 属于 FORGE / NEOFORGE / FABRIC 中的哪一个
 *   · 无法判定时返回 UNKNOWN
 *
 * 不负责：
 *   · 打开 jar 文件（方法内部自己打开）
 *   · 解析元数据内容（由 Parser 负责）
 *   · 处理判定失败的业务逻辑（由 PreFlightChecker 负责）
 *
 * 判定优先级：
 *   1. 存在 META-INF/neoforge.mods.toml → NEOFORGE
 *   2. 存在 fabric.mod.json → FABRIC
 *   3. 存在 META-INF/mods.toml → 二次判定：
 *      · 内容含 "neoforge" → NEOFORGE
 *      · 否则 → FORGE
 *   4. 无任何元数据 → UNKNOWN
 *
 * 被依赖：
 *   · MetadataScanner - 扫描每个 jar 时调用 detect()
 */
public class LoaderDetector {

    private static final String NEOFORGE_MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final String FABRIC_MOD_JSON = "fabric.mod.json";
    private static final String FORGE_MODS_TOML = "META-INF/mods.toml";

    /**
     * 判定 jar 的加载器归属
     *
     * @param jarPath jar 文件路径
     * @return 对应的 LoaderTag，无法判定返回 UNKNOWN
     * @throws IOException 读取 jar 时发生 IO 错误
     */
    public static LoaderTag detect(Path jarPath) throws IOException {
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {

            // 1. NeoForge 专属文件
            if (zip.getEntry(NEOFORGE_MODS_TOML) != null) {
                return LoaderTag.NEOFORGE;
            }

            // 2. Fabric 元数据
            if (zip.getEntry(FABRIC_MOD_JSON) != null) {
                return LoaderTag.FABRIC;
            }

            // 3. Forge/NeoForge 的 mods.toml，需要二次判定
            ZipEntry modsToml = zip.getEntry(FORGE_MODS_TOML);
            if (modsToml != null) {
                String content = readEntry(zip, modsToml);
                if (content.contains("neoforge")) {
                    return LoaderTag.NEOFORGE;
                }
                return LoaderTag.FORGE;
            }

            // 4. 无任何已知元数据
            return LoaderTag.UNKNOWN;
        }
    }

    /**
     * 判定 jar 声明的全部加载器
     *
     * 文档依据：03 号文档 6.2 节、11 号文档 3.11 节（入口按最大兼容性）
     *
     * 有些模组把多套清单打进同一个 jar（通用包）。这里把所有声明都返回，
     * 由 UniversalRoomChooser 结合单个 jar 的证据和整个包的加载器倾向选一个房间，
     * 避免同一份模组在多个房间重复加载。
     *
     * @param jarPath jar 文件路径
     * @return 去重后的加载器列表；没有任何清单时为空
     * @throws IOException 读取 jar 失败
     */
    public static List<LoaderTag> detectAll(Path jarPath) throws IOException {
        Set<LoaderTag> tags = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            if (zip.getEntry(NEOFORGE_MODS_TOML) != null) {
                tags.add(LoaderTag.NEOFORGE);
            }
            if (zip.getEntry(FABRIC_MOD_JSON) != null) {
                tags.add(LoaderTag.FABRIC);
            }
            ZipEntry modsToml = zip.getEntry(FORGE_MODS_TOML);
            if (modsToml != null) {
                String content = readEntry(zip, modsToml);
                // 去空白后再看依赖里到底声明了哪一家；
                // 不能直接 contains("forge")，因为 "neoforge" 也含这个词
                String flat = content.replaceAll("\\s+", "");
                boolean declaresForge = flat.contains("modId=\"forge\"");
                boolean declaresNeo = flat.contains("modId=\"neoforge\"");
                if (declaresForge) {
                    tags.add(LoaderTag.FORGE);
                }
                if (declaresNeo) {
                    tags.add(LoaderTag.NEOFORGE);
                }
                if (!declaresForge && !declaresNeo) {
                    tags.add(flat.contains("neoforge")
                            ? LoaderTag.NEOFORGE : LoaderTag.FORGE);
                }
            }
        }
        return new ArrayList<>(tags);
    }

    /**
     * 读取 ZipEntry 的全部内容为字符串（UTF-8）
     */
    private static String readEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}