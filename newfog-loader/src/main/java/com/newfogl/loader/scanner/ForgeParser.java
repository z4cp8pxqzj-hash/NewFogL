package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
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
 *   · 解析 META-INF/mods.toml
 *   · 提取 modId、version、displayName、依赖
 *   · 封装成 ModDescriptor
 *
 * 不负责：
 *   · 判断 jar 属于 Forge 还是 NeoForge（由 LoaderDetector 负责）
 *   · 校验依赖是否存在（由 DependencyChecker 负责）
 *
 * 说明：
 *   · Forge 和 NeoForge 的 mods.toml 格式相同，本类通用
 *   · 由调用方决定把 LoaderType 设成 FORGE 还是 NEOFORGE
 *
 * 被依赖：
 *   · MetadataScanner - 扫描到 Forge/NeoForge 模组时调用
 */
public class ForgeParser {

    private static final String MODS_TOML = "META-INF/mods.toml";

    // 匹配 key="value" 或 key='value'
    private static final Pattern STRING_KV =
            Pattern.compile("(\\w+)\\s*=\\s*[\"']([^\"']*)[\"']");

    // 匹配 key=true 或 key=false
    private static final Pattern BOOL_KV =
            Pattern.compile("(\\w+)\\s*=\\s*(true|false)");

    // 匹配 [[mods]] 块
    private static final Pattern MODS_BLOCK =
            Pattern.compile("\\[\\[mods\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    // 匹配 [[dependencies.xxx]] 块
    private static final Pattern DEPS_BLOCK =
            Pattern.compile("\\[\\[dependencies\\.[^\\]]+\\]\\]([\\s\\S]*?)(?=\\[\\[|$)");

    /**
     * 解析 Forge/NeoForge 的 mods.toml
     *
     * @param jarPath    jar 文件路径
     * @param loaderType 判定结果（FORGE 或 NEOFORGE）
     * @return ModDescriptor
     * @throws IOException 读取 jar 失败
     */
    public static ModDescriptor parse(Path jarPath, LoaderTag loaderType) throws IOException {
        ModDescriptor mod = new ModDescriptor();
        mod.setJarFileName(jarPath.getFileName().toString());
        mod.setLoaderType(loaderType);

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry entry = zip.getEntry(MODS_TOML);
            if (entry == null) {
                return mod;
            }

            String toml;
            try (InputStream in = zip.getInputStream(entry)) {
                toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }

           // 提取第一个 [[mods]] 块
parseModsBlock(toml, mod);

// 如果 version 是占位符 ${...}，从 MANIFEST.MF 读真实版本
if (mod.getVersion() != null && mod.getVersion().contains("${")) {
    String manifestVersion = readManifestVersion(zip);
    if (manifestVersion != null) {
        mod.setVersion(manifestVersion);
    }
}

// 提取所有 [[dependencies.xxx]] 块
parseDependenciesBlocks(toml, mod);
        }

        return mod;
    }

    /**
     * 解析第一个 [[mods]] 块
     */
    private static void parseModsBlock(String toml, ModDescriptor mod) {
        Matcher blockMatcher = MODS_BLOCK.matcher(toml);
        if (!blockMatcher.find()) {
            return;
        }

        String block = blockMatcher.group(1);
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

    /**
     * 解析所有 [[dependencies.xxx]] 块
     */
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
                // side=SERVER 的依赖忽略（只做客户端）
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

    /**
     * 从 META-INF/MANIFEST.MF 读 Implementation-Version
     *
     * 用于处理 mods.toml 里版本号写成 ${file.jarVersion} 的情况。
     */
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