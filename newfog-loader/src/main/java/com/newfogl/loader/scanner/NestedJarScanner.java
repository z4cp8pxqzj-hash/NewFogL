package com.newfogl.loader.scanner;

import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * NestedJarScanner - 嵌套 jar 扫描器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.3、6.4 节
 *
 * 职责：
 *   · 扫描 mod jar 内部的嵌套 jar（jar-in-jar）
 *   · 读取嵌套 jar 自己的元数据，登记它提供的 modId
 *   · 供 Fabric、Forge、NeoForge 三个解析器共用
 *
 * 支持的嵌套位置：
 *   · META-INF/jars/     Fabric 的 jar-in-jar 约定
 *   · META-INF/jarjar/   Forge / NeoForge 的 jar-in-jar 约定
 *   · fabric.mod.json 的 jars 字段登记的自定义路径
 *
 * 支持的元数据：
 *   · fabric.mod.json     取 id
 *   · quilt.mod.json      取 quilt_loader.id
 *   · META-INF/mods.toml          取第一个 modId
 *   · META-INF/neoforge.mods.toml 取第一个 modId
 *
 * 不负责：
 *   · 判断外层 jar 属于哪个加载器（由 LoaderDetector 负责）
 *   · 校验嵌套 mod 的依赖（嵌套 mod 随外层一起加载，预检只登记 id）
 *
 * 被依赖：
 *   · FabricParser、ForgeParser - 解析完外层元数据后调用
 */
public final class NestedJarScanner {

    /** Fabric 的嵌套 jar 目录 */
    private static final String FABRIC_NESTED_PREFIX = "META-INF/jars/";

    /** Forge / NeoForge 的嵌套 jar 目录 */
    private static final String FORGE_NESTED_PREFIX = "META-INF/jarjar/";

    /** mods.toml 里的 modId 写法 */
    private static final Pattern TOML_MOD_ID =
            Pattern.compile("(?m)^\\s*modId\\s*=\\s*[\"']([^\"']+)[\"']");

    private NestedJarScanner() {
    }

    /**
     * 扫描外层 jar 内按约定目录存放的嵌套 jar
     *
     * @param outer 已打开的外层 jar
     * @return 嵌套 jar 提供的 modId 集合；读取失败时跳过该条目
     */
    public static Set<String> scan(ZipFile outer) {
        Set<String> modIds = new HashSet<>();

        outer.stream()
                .filter(entry -> !entry.isDirectory())
                .filter(entry -> isNestedJar(entry.getName()))
                .forEach(entry -> {
                    String modId = readNestedModId(outer, entry);
                    if (modId != null && !modId.isEmpty()) {
                        modIds.add(modId);
                    }
                });

        return modIds;
    }

    /**
     * 扫描外层 jar 里显式登记的嵌套 jar
     *
     * @param outer      已打开的外层 jar
     * @param entryNames 嵌套 jar 在 jar 内的路径
     * @return 嵌套 jar 提供的 modId 集合；路径不存在时跳过
     */
    public static Set<String> scanDeclared(ZipFile outer, List<String> entryNames) {
        Set<String> modIds = new HashSet<>();
        if (entryNames == null || entryNames.isEmpty()) {
            return modIds;
        }

        for (String name : entryNames) {
            if (name == null || name.isEmpty()) {
                continue;
            }
            ZipEntry entry = outer.getEntry(name);
            if (entry == null || entry.isDirectory()) {
                continue;
            }
            String modId = readNestedModId(outer, entry);
            if (modId != null && !modId.isEmpty()) {
                modIds.add(modId);
            }
        }

        return modIds;
    }

    /**
     * 判断条目是否是需要处理的嵌套 jar
     *
     * @param name 条目路径
     * @return 是返回 true
     */
    private static boolean isNestedJar(String name) {
        if (!name.endsWith(".jar")) {
            return false;
        }
        return name.startsWith(FABRIC_NESTED_PREFIX)
                || name.startsWith(FORGE_NESTED_PREFIX);
    }

    /**
     * 读取一个嵌套 jar 的 modId
     *
     * @param outer 外层 jar
     * @param entry 嵌套 jar 条目
     * @return modId；无法识别时返回 null
     */
    private static String readNestedModId(ZipFile outer, ZipEntry entry) {
        try (InputStream in = outer.getInputStream(entry);
             ZipInputStream zin = new ZipInputStream(in)) {
            return readFromNestedStream(zin);
        } catch (IOException e) {
            // 嵌套 jar 损坏或加密，跳过，不影响外层解析
            return null;
        }
    }

    /**
     * 从嵌套 jar 的流里找到元数据并取 modId
     *
     * @param zin 嵌套 jar 流
     * @return modId；没有可识别元数据时返回 null
     * @throws IOException 读取失败
     */
    private static String readFromNestedStream(ZipInputStream zin) throws IOException {
        String fabricJson = null;
        String quiltJson = null;
        String forgeToml = null;
        String neoForgeToml = null;

        ZipEntry inner;
        while ((inner = zin.getNextEntry()) != null) {
            String name = inner.getName();
            if (name.equals("fabric.mod.json")) {
                fabricJson = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
            } else if (name.equals("quilt.mod.json")) {
                quiltJson = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
            } else if (name.equals("META-INF/neoforge.mods.toml")) {
                neoForgeToml = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
            } else if (name.equals("META-INF/mods.toml")) {
                forgeToml = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
            }

            if (fabricJson != null || quiltJson != null || forgeToml != null || neoForgeToml != null) {
                break;
            }
        }

        if (fabricJson != null) {
            return readFabricId(fabricJson);
        }
        if (quiltJson != null) {
            return readQuiltId(quiltJson);
        }
        if (neoForgeToml != null) {
            return readTomlId(neoForgeToml);
        }
        if (forgeToml != null) {
            return readTomlId(forgeToml);
        }
        return null;
    }

    /**
     * 从 fabric.mod.json 取 id
     *
     * @param json 文本
     * @return modId；解析失败时返回 null
     */
    private static String readFabricId(String json) {
        try {
            Map<String, Object> root = Json.asObject(Json.parse(stripBom(json)));
            return Json.string(root, "id", null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 从 quilt.mod.json 取 quilt_loader.id
     *
     * @param json 文本
     * @return modId；解析失败时返回 null
     */
    private static String readQuiltId(String json) {
        try {
            Map<String, Object> root = Json.asObject(Json.parse(stripBom(json)));
            Map<String, Object> loader = Json.object(root, "quilt_loader");
            return Json.string(loader, "id", null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 从 mods.toml 取第一个 modId
     *
     * @param toml 文本
     * @return modId；没有声明时返回 null
     */
    private static String readTomlId(String toml) {
        Matcher matcher = TOML_MOD_ID.matcher(toml);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    /**
     * 去掉 UTF-8 BOM
     *
     * @param text 原始文本
     * @return 去掉 BOM 的文本
     */
    private static String stripBom(String text) {
        if (text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }
}
