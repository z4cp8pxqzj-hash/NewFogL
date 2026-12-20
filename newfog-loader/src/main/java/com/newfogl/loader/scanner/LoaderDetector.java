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

    /** Forge / NeoForge 的 jar-in-jar 元数据 */
    private static final String FORGE_JARJAR_METADATA = "META-INF/jarjar/metadata.json";
    /** FML 清单：LIBRARY 类型的 jar 没有 mods.toml，但仍是 Forge 生态 */
    private static final String MANIFEST = "META-INF/MANIFEST.MF";

    /**
     * 判定 jar 的唯一加载器归属
     *
     * 说明：
     *   · 统一走 detectAll 的证据链，不再单独看一段字符串，
     *     避免同一份 jar 在两个入口得到不同结论
     *   · NeoForge 优先：带 neoforge.mods.toml 或声明 neoforge 的 jar
     *     绝不能被降级成 Forge
     *
     * @param jarPath jar 文件路径
     * @return 对应的 LoaderTag，无法判定返回 UNKNOWN
     * @throws IOException 读取 jar 时发生 IO 错误
     */
    public static LoaderTag detect(Path jarPath) throws IOException {
        List<LoaderTag> tags = detectAll(jarPath);
        if (tags.isEmpty()) return LoaderTag.UNKNOWN;
        if (tags.contains(LoaderTag.NEOFORGE)) return LoaderTag.NEOFORGE;
        if (tags.contains(LoaderTag.FABRIC)) return LoaderTag.FABRIC;
        return LoaderTag.FORGE;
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
                // M02-002 修复：TOML 允许双引号与单引号两种字符串写法，
                // 只认双引号会漏判 modId='forge' / modId='neoforge'
                boolean declaresForge = tomlAssigns(flat, "modId", "forge");
                boolean declaresNeo = tomlAssigns(flat, "modId", "neoforge");
                if (declaresForge) {
                    tags.add(LoaderTag.FORGE);
                }
                if (declaresNeo) {
                    tags.add(LoaderTag.NEOFORGE);
                }
                if (!declaresForge && !declaresNeo) {
                    // M02-002 修复：兜底不再用整段 contains("neoforge")——
                    // 描述 / 作者 / 注释里出现英文单词 neoForge 也会误判
                    // 进错房间；只认依赖块名形式的 NeoForge 信号
                    boolean neoBlock = flat.contains("[[dependencies.neoforge]]")
                            || flat.contains("dependencies.neoforge");
                    tags.add(neoBlock ? LoaderTag.NEOFORGE : LoaderTag.FORGE);
                }
            }

            // Forge LIBRARY 包（如 KotlinForForge 的 all 包）没有 mods.toml，
            // 真正的 mod 在 META-INF/jarjar 里；必须识别成对应加载器，
            // 后续才能扫描嵌套 modId，避免依赖检查误报缺失。
            // 只在完全没有其它证据时才回退，绝不覆盖已判定的 Forge/NeoForge/Fabric
            if (tags.isEmpty()) {
                LoaderTag lib = detectLibraryFamily(zip);
                if (lib != null) {
                    tags.add(lib);
                }
            }
        }
        return new ArrayList<>(tags);
    }

    /**
     * 判定 library 包属于 Forge 还是 NeoForge
     *
     * 说明：
     *   · FMLModType: LIBRARY 只证明"是 Forge 生态的库"，不区分 Forge / NeoForge，
     *     因此不能盲目打 FORGE，否则纯 NeoForge 库包会进错房间
     *   · 先看 jarjar/metadata.json（NeoForge 也带），再看 MANIFEST 里有无
     *     neoforge 线索来分族；分不出来时按 Forge 处理（绝大多数库包是 Forge）
     *
     * @param zip 已打开的 jar
     * @return 对应的加载器；不是 library 包返回 null
     * @throws IOException 读取清单失败
     */
    private static LoaderTag detectLibraryFamily(ZipFile zip) throws IOException {
        ZipEntry manifest = zip.getEntry(MANIFEST);
        boolean jarjar = zip.getEntry(FORGE_JARJAR_METADATA) != null;
        if (manifest == null && !jarjar) {
            return null;
        }

        // 有 MANIFEST 就读它，看有没有 NeoForge 线索
        if (manifest != null) {
            String text = readEntry(zip, manifest)
                    .replace(" ", "")
                    .toLowerCase(java.util.Locale.ROOT);
            boolean isLibrary = text.contains("fmlmodtype:library")
                    || text.contains("fmlmodtype:gamelibrary");
            if (!isLibrary) {
                return null;
            }
            // MANIFEST 明确点名 neoforge → NeoForge，否则按 Forge
            return text.contains("neoforge") ? LoaderTag.NEOFORGE : LoaderTag.FORGE;
        }

        // 没有 MANIFEST 但有 jarjar 元数据（M02-003 修复：不再一律归 Forge——
        // 纯 NeoForge 库包会进错房间）。读 metadata.json 找 NeoForge 族线索，
        // 坐标组 / 嵌套清单里含 neoforge 即归 NEOFORGE，与 MANIFEST 分支
        // 同款口径；确实分不出来才按 Forge 兜底并留痕
        if (jarjar) {
            ZipEntry meta = zip.getEntry(FORGE_JARJAR_METADATA);
            if (meta != null) {
                String text = readEntry(zip, meta)
                        .replace(" ", "")
                        .toLowerCase(java.util.Locale.ROOT);
                if (text.contains("neoforge")) {
                    return LoaderTag.NEOFORGE;
                }
            }
            System.err.println("[LoaderDetector] jarjar 库包无法分族，按 Forge 兜底: "
                    + zip.getName());
            return LoaderTag.FORGE;
        }
        return null;
    }

    /**
     * TOML 字符串赋值的引号兼容匹配（M02-002）
     *
     * flat 已去空白；TOML 允许 key="value" 与 key='value' 两种引号写法
     */
    private static boolean tomlAssigns(String flat, String key, String value) {
        return flat.contains(key + "=\"" + value + "\"")
                || flat.contains(key + "='" + value + "'");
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