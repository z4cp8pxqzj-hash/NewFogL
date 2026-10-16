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
 * FabricParser - Fabric 模组元数据解析器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.3 节
 *
 * 职责：
 *   · 解析 fabric.mod.json
 *   · 提取 modId、version、displayName、依赖、冲突
 *   · 封装成 ModDescriptor
 *
 * 不负责：
 *   · 判断 jar 是否属于 Fabric（由 LoaderDetector 负责）
 *   · 校验依赖是否存在（由 DependencyChecker 负责）
 *
 * 被依赖：
 *   · MetadataScanner - 扫描到 Fabric 模组时调用
 */
public class FabricParser {

    private static final Pattern STRING_FIELD =
            Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");

    public static ModDescriptor parse(Path jarPath) throws IOException {
        ModDescriptor mod = new ModDescriptor();
        mod.setJarFileName(jarPath.getFileName().toString());
        mod.setLoaderType(LoaderTag.FABRIC);

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry entry = zip.getEntry("fabric.mod.json");
            if (entry == null) {
                return mod;
            }

            String json;
            try (InputStream in = zip.getInputStream(entry)) {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }

            mod.setModId(extractTopField(json, "id"));
            mod.setVersion(extractTopField(json, "version"));
            mod.setDisplayName(extractTopField(json, "name"));

            extractDependencies(json, "depends", mod.getHardDeps(), true);
            extractDependencies(json, "recommends", mod.getSoftDeps(), false);
        }

        return mod;
    }

    private static String extractTopField(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"");
        Matcher m = p.matcher(json);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    private static void extractDependencies(String json, String section,
                                            List<Dependency> target, boolean mandatory) {
        Pattern sectionPattern = Pattern.compile(
                "\"" + Pattern.quote(section) + "\"\\s*:\\s*\\{([^}]*)\\}");
        Matcher sm = sectionPattern.matcher(json);
        if (!sm.find()) {
            return;
        }

        String body = sm.group(1);
        Matcher km = STRING_FIELD.matcher(body);
        while (km.find()) {
            String modId = km.group(1);
            String versionRange = km.group(2);
            target.add(new Dependency(modId, versionRange, mandatory, "BOTH"));
        }
    }
}