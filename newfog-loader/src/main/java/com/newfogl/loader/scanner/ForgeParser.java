package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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

    // M02-008 修复：键字符集放宽为字母数字加连字符、点号——TOML 键
    // 允许 displayTest-Url 这类写法，\w+ 会整体漏掉该字段
    private static final Pattern STRING_KV =
            Pattern.compile("([\\w.\\-]+)\\s*=\\s*[\"']([^\"']*)[\"']");

    private static final Pattern BOOL_KV =
            Pattern.compile("([\\w.\\-]+)\\s*=\\s*(true|false)");

    // 标准 [[mods]] 块
    private static final Pattern MODS_BLOCK =
            Pattern.compile("\\[\\[mods\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    // 内联数组：mods = [ { modId = '...', ... }, ... ]
    private static final Pattern MODS_INLINE =
            Pattern.compile("mods\\s*=\\s*\\[([\\s\\S]*?)\\]", Pattern.DOTALL);

    private static final Pattern DEPS_BLOCK =
            Pattern.compile("\\[\\[dependencies\\.[^\\]]+\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    // 文件名兜底：name-version(-classifier).jar，如 kotlinforforge-4.13.0-all.jar
    // 用于清单缺失的 Forge LIBRARY 包（kotlinforforge 只有 jarjar 元数据），
    // 让依赖检查能把 kotlinforforge 依赖匹配到外层 ModDescriptor
    private static final Pattern FILE_NAME_VERSION =
            Pattern.compile("^(.+?)-(\\d[0-9A-Za-z.\\-_]*?)(?:-[A-Za-z0-9][A-Za-z0-9.\\-_]*)?\\.jar$");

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
            if (entry != null) {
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
            }

            // 清单缺失或为空时（Forge LIBRARY 包只有 MANIFEST 的 FMLModType），
            // 真正的 mod 全在 META-INF/jarjar 里，必须照样扫一遍，
            // 否则嵌套 modId 丢失，依赖检查会误报缺失
            // M01-005 修复：getter 已是不可变视图，嵌套 modId 走受控添加方法
            for (String bundled : NestedJarScanner.scan(zip)) {
                mod.addBundledModId(bundled);
            }

            // 清单缺失时外层 modId 一直是 null，依赖检查会把它的依赖
            // （如 braziliandelight → kotlinforforge）误报为缺失。
            // 用文件名兜底提取 modId/version，保证依赖图有节点可匹配
            if (mod.getModId() == null) {
                applyFileNameFallback(mod);
            }
        }

        return mod;
    }

    /**
     * 清单缺失时从文件名提取 modId / version
     *
     * 只补外层 ModDescriptor 的兜底字段，不改动任何已解析出的值。
     * 文件名解析失败时保持 null，交给后续阶段处理，不抛异常。
     *
     * @param mod 待补全的描述符
     */
    private static void applyFileNameFallback(ModDescriptor mod) {
        String name = mod.getJarFileName();
        if (name == null || name.isEmpty()) {
            return;
        }

        Matcher m = FILE_NAME_VERSION.matcher(name);
        if (!m.matches()) {
            return;
        }

        mod.setModId(m.group(1));
        if (mod.getVersion() == null) {
            mod.setVersion(m.group(2));
        }
    }

    /**
     * 解析 mods 声明
     * 支持两种格式：[[mods]] 块 和 mods = [...] 内联数组
     */
    private static void parseModsBlock(String toml, ModDescriptor mod) {
        // 1. 优先匹配 [[mods]] 块（标准格式）
        //    Forge 模组可声明多个 [[mods]] 块：主块 + 兼容别名块。
        //    主块（第一个）填外层字段，其余别名块注册为 aliasModIds，
        //    让依赖检查能识别"polymorph_plus 提供 polymorph 别名"这类场景。
        Matcher blockMatcher = MODS_BLOCK.matcher(toml);
        boolean first = true;
        while (blockMatcher.find()) {
            if (first) {
                parseKvInto(blockMatcher.group(1), mod, false);
                first = false;
            } else {
                parseKvInto(blockMatcher.group(1), mod, true);
            }
        }
        if (!first) {
            return;
        }

        // 2. 回退到内联数组格式（Modrinth 生成的 datapack 转 mod）
        Matcher inlineMatcher = MODS_INLINE.matcher(toml);
        if (inlineMatcher.find()) {
            parseKvInto(inlineMatcher.group(1), mod, false);
        }
    }

    /**
     * 从一段 TOML 文本里提取 modId / version / displayName
     *
     * @param block   TOML 片段
     * @param mod     待填充的描述符
     * @param alias   为 true 时只登记别名 modId，不覆盖主字段
     */
    private static void parseKvInto(String block, ModDescriptor mod, boolean alias) {
        Matcher kv = STRING_KV.matcher(block);
        while (kv.find()) {
            String key = kv.group(1);
            String value = kv.group(2);
            if (alias) {
                if ("modId".equals(key)) {
                    mod.addAliasModId(value);
                }
                continue;
            }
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
        // M02-008 修复：同一 modId 出现在多个 [[dependencies.xxx]] 块时
        // 不再重复登记，避免下游重复校验；硬依赖优先于软依赖
        java.util.Set<String> seenHard = new java.util.HashSet<>();
        java.util.Set<String> seenSoft = new java.util.HashSet<>();

        Matcher blockMatcher = DEPS_BLOCK.matcher(toml);
        while (blockMatcher.find()) {
            String block = blockMatcher.group(1);

            String modId = null;
            String versionRange = null;
            String side = "BOTH";
            // Forge / NeoForge 的 mandatory 默认是 true，只有显式写 false 才算软依赖
            boolean mandatory = true;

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
                    case "type":
                        // NeoForge 新写法用 type = "required" / "optional"
                        if ("optional".equalsIgnoreCase(value)) {
                            mandatory = false;
                        } else if ("required".equalsIgnoreCase(value)) {
                            mandatory = true;
                        }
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

                // M02-008 修复：依赖块缺 versionRange 时按 "*" 兜底，
                // 不再把 null 区间塞给下游版本谓词
                Dependency dep = new Dependency(modId,
                        versionRange == null ? "*" : versionRange, mandatory, side);
                if (mandatory) {
                    if (seenHard.add(modId)) {
                        mod.addHardDep(dep);
                    }
                } else {
                    if (!seenHard.contains(modId) && seenSoft.add(modId)) {
                        mod.addSoftDep(dep);
                    }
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
}