package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * ForgeParser - Forge / NeoForge 模组元数据解析器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.4 节
 *
 * 职责：
 *   · 解析 META-INF/neoforge.mods.toml（优先）或 META-INF/mods.toml
 *   · 提取 modId、version、displayName、依赖
 *   · 提取 jar-in-jar 里打包的嵌套 mod（bundledModIds）
 *   · 封装成 ModDescriptor
 *
 * 支持的 mods 格式：
 *   · [[mods]] 块（标准 Forge 模板）
 *   · mods = [ {...} ] 内联数组（Modrinth 生成的 datapack 转 mod）
 *
 * 不负责：
 *   · 判断 jar 属于 Forge 还是 NeoForge（由 LoaderDetector 负责）
 *   · 校验依赖是否存在（由 DependencyChecker 负责）
 */
public class ForgeParser {

    private static final String MODS_TOML = "META-INF/mods.toml";
    private static final String NEOFORGE_MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final String JARJAR_PREFIX = "META-INF/jarjar/";

    private static final Pattern STRING_KV =
            Pattern.compile("(\\w+)\\s*=\\s*[\"']([^\"']*)[\"']");

    private static final Pattern BOOL_KV =
            Pattern.compile("(\\w+)\\s*=\\s*(true|false)");

    // 标准 [[mods]] 块
    private static final Pattern MODS_BLOCK =
            Pattern.compile("\\[\\[mods\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    // 内联数组：mods = [ { modId = '...', ... }, ... ]
    private static final Pattern MODS_INLINE =
            Pattern.compile("mods\\s*=\\s*\\[([\\s\\S]*?)\\]", Pattern.DOTALL);

    private static final Pattern DEPS_BLOCK =
            Pattern.compile("\\[\\[dependencies\\.[^\\]]+\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    public static ModDescriptor parse(Path jarPath, LoaderTag loaderType) throws IOException {
        ModDescriptor mod = new ModDescriptor();
        mod.setJarFileName(jarPath.getFileName().toString());
        mod.setLoaderType(loaderType);

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            // 优先 neoforge.mods.toml，找不到再回退 mods.toml
            ZipEntry entry = zip.getEntry(NEOFORGE_MODS_TOML);
            if (entry == null) {
                entry = zip.getEntry(MODS_TOML);
            }
            if (entry == null) {
                return mod;
            }

            String toml;
            try (InputStream in = zip.getInputStream(entry)) {
                toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }

            parseModsBlock(toml, mod);

            if (mod.getVersion() != null && mod.getVersion().contains("${")) {
                String manifestVersion = readManifestVersion(zip);
                if (manifestVersion != null) {
                    mod.setVersion(manifestVersion);
                }
            }

            parseDependenciesBlocks(toml, mod);

            Set<String> bundled = readBundledModIds(zip);
            mod.getBundledModIds().addAll(bundled);
        }

        return mod;
    }

    /**
     * 解析 mods 声明
     * 支持两种格式：[[mods]] 块 和 mods = [...] 内联数组
     */
    private static void parseModsBlock(String toml, ModDescriptor mod) {
        // 1. 优先匹配 [[mods]] 块（标准格式）
        Matcher blockMatcher = MODS_BLOCK.matcher(toml);
        if (blockMatcher.find()) {
            parseKvInto(blockMatcher.group(1), mod);
            return;
        }

        // 2. 回退到内联数组格式（Modrinth 生成的 datapack 转 mod）
        Matcher inlineMatcher = MODS_INLINE.matcher(toml);
        if (inlineMatcher.find()) {
            parseKvInto(inlineMatcher.group(1), mod);
        }
    }

    /**
     * 从一段 TOML 文本里提取 modId / version / displayName
     */
    private static void parseKvInto(String block, ModDescriptor mod) {
        Matcher kv = STRING_KV.matcher(block);
        while (kv.find()) {
            String key = kv.group(1);
            String value = kv.group(2);
            switch (key) {
                case "modId":
                    mod.setModId(value);
                    break;
                case "version":
                    mod.setVersion(value);
                    break;
                case "displayName":
                    mod.setDisplayName(value);
                    break;
                default:
                    break;
            }
        }
    }

    private static void parseDependenciesBlocks(String toml, ModDescriptor mod) {
        Matcher blockMatcher = DEPS_BLOCK.matcher(toml);
        while (blockMatcher.find()) {
            String block = blockMatcher.group(1);

            String modId = null;
            String versionRange = null;
            String side = "BOTH";
            boolean mandatory = false;

            Matcher stringKv = STRING_KV.matcher(block);
            while (stringKv.find()) {
                String key = stringKv.group(1);
                String value = stringKv.group(2);
                switch (key) {
                    case "modId":
                        modId = value;
                        break;
                    case "versionRange":
                        versionRange = value;
                        break;
                    case "side":
                        side = value;
                        break;
                    default:
                        break;
                }
            }

            Matcher boolKv = BOOL_KV.matcher(block);
            while (boolKv.find()) {
                String key = boolKv.group(1);
                String value = boolKv.group(2);
                if ("mandatory".equals(key)) {
                    mandatory = "true".equals(value);
                }
            }

            if (modId != null) {
                if ("SERVER".equals(side)) {
                    continue;
                }

                Dependency dep = new Dependency(modId, versionRange, mandatory, side);
                if (mandatory) {
                    mod.getHardDeps().add(dep);
                } else {
                    mod.getSoftDeps().add(dep);
                }
            }
        }
    }

    private static String readManifestVersion(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return null;
        }

        try (InputStream in = zip.getInputStream(entry)) {
            String manifest = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : manifest.split("\r?\n")) {
                if (line.startsWith("Implementation-Version:")) {
                    return line.substring("Implementation-Version:".length()).trim();
                }
            }
        }
        return null;
    }

    /**
     * 读取 META-INF/jarjar/ 下所有嵌套 jar 的 modId
     */
    private static Set<String> readBundledModIds(ZipFile zip) {
        Set<String> modIds = new HashSet<>();

        zip.stream()
                .filter(e -> !e.isDirectory())
                .filter(e -> e.getName().startsWith(JARJAR_PREFIX))
                .filter(e -> e.getName().endsWith(".jar"))
                .forEach(entry -> {
                    try (InputStream in = zip.getInputStream(entry);
                         ZipInputStream zin = new ZipInputStream(in)) {
                        ZipEntry inner;
                        while ((inner = zin.getNextEntry()) != null) {
                            String name = inner.getName();
                            if (name.equals("META-INF/mods.toml")
                                    || name.equals("META-INF/neoforge.mods.toml")) {
                                String content = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
                                Matcher m = Pattern.compile(
                                        "modId\\s*=\\s*[\"']([^\"']+)[\"']").matcher(content);
                                if (m.find()) {
                                    modIds.add(m.group(1));
                                }
                                break;
                            } else if (name.equals("fabric.mod.json")) {
                                String content = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
                                Matcher m = Pattern.compile(
                                        "\"id\"\\s*:\\s*\"([^\"]+)\"").matcher(content);
                                if (m.find()) {
                                    modIds.add(m.group(1));
                                }
                                break;
                            }
                        }
                    } catch (IOException e) {
                        // 嵌套 jar 读取失败，跳过
                    }
                });

        return modIds;
    }
}