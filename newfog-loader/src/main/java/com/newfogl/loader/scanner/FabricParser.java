package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * FabricParser - Fabric 模组元数据解析器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.3 节
 *
 * 职责：
 *   · 用完整 JSON 解析器读取 fabric.mod.json
 *   · 提取 modId、version、displayName、依赖、冲突
 *   · 依赖值支持字符串、字符串数组、{id, version} 数组三种写法
 *   · 登记 META-INF/jars/ 下嵌套 jar 提供的 modId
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

    private static final String FABRIC_MOD_JSON = "fabric.mod.json";

    private static final String SIDE_BOTH = "BOTH";

    private static final String ANY_VERSION = "*";

    public static ModDescriptor parse(Path jarPath) throws IOException {
        ModDescriptor mod = new ModDescriptor();
        mod.setJarFileName(jarPath.getFileName().toString());
        mod.setLoaderType(LoaderTag.FABRIC);

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry entry = zip.getEntry(FABRIC_MOD_JSON);
            if (entry == null) {
                // M02-009 修复：探测期见过 fabric.mod.json、正式解析时条目
                // 缺失（竞态 / 改名 / 截断），按 L2 抛出让扫描阶段计数跳过，
                // 不再产出 modId=null 的空描述符混进扫描结果
                throw new IOException("fabric.mod.json 条目缺失: "
                        + jarPath.getFileName());
            }

            String json;
            try (InputStream in = zip.getInputStream(entry)) {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }

            Map<String, Object> root;
            try {
                root = Json.asObject(Json.parse(stripBom(json)));
            } catch (RuntimeException e) {
                throw new IOException("fabric.mod.json 解析失败: "
                        + jarPath.getFileName() + "，" + e.getMessage(), e);
            }

            mod.setModId(Json.string(root, "id", null));
            mod.setVersion(Json.string(root, "version", null));
            mod.setDisplayName(Json.string(root, "name", null));

            // M01-005 修复：描述符集合 getter 已改为不可变视图，
            // 解析结果先收集到局部列表，再整批写回描述符
            List<Dependency> hardDeps = new ArrayList<>();
            List<Dependency> softDeps = new ArrayList<>();
            List<String> conflicts = new ArrayList<>();
            readDependencySection(root, "depends", hardDeps, true);
            readDependencySection(root, "recommends", softDeps, false);
            // M02-017 口径：suggests 区段有意省略不读，依据 03 号文档 6.3 节
            // 的说明——suggests 只是软建议、不参与启动期判定，读进 softDeps
            // 会把"作者提到但未安装的可选项"报成软依赖缺失噪音
            readConflictSection(root, "breaks", conflicts);
            readConflictSection(root, "conflicts", conflicts);
            mod.setHardDeps(hardDeps);
            mod.setSoftDeps(softDeps);
            mod.setConflicts(conflicts);

            Set<String> bundled = new HashSet<>(NestedJarScanner.scan(zip));
            Set<String> declared = NestedJarScanner.scanDeclared(zip, readDeclaredJars(root));
            bundled.addAll(declared);
            mod.setBundledModIds(bundled);
        }

        return mod;
    }

    /**
     * 读取一个依赖区段
     *
     * @param root      顶层对象
     * @param section   区段名，如 depends / recommends
     * @param target    目标列表
     * @param mandatory 是否硬依赖
     *
     * 支持的写法：
     *   · {"sodium": ">=0.5.0"}                 单条版本区间
     *   · {"minecraft": ["1.20.1"]}             数组表示任一满足
     *   · [{"id": "sodium", "version": ">=0.5"}] 对象数组
     *   · ["sodium"]                             字符串数组，等价于任意版本
     */
    private static void readDependencySection(Map<String, Object> root,
                                              String section,
                                              List<Dependency> target,
                                              boolean mandatory) {
        Object value = root.get(section);
        if (value == null) {
            return;
        }

        if (value instanceof Map) {
            for (Map.Entry<String, Object> entry : Json.asObject(value).entrySet()) {
                String modId = entry.getKey();
                if (modId == null || modId.isEmpty()) {
                    continue;
                }
                target.add(new Dependency(modId, joinPredicates(entry.getValue()),
                        mandatory, SIDE_BOTH));
            }
            return;
        }

        if (value instanceof List) {
            for (Object item : Json.asList(value)) {
                Dependency dependency = readDependencyEntry(item, mandatory);
                if (dependency != null) {
                    target.add(dependency);
                }
            }
        }
    }

    /**
     * 读取数组形式的一条依赖
     *
     * @param item      数组元素
     * @param mandatory 是否硬依赖
     * @return 依赖对象；无法识别时返回 null
     */
    private static Dependency readDependencyEntry(Object item, boolean mandatory) {
        if (item instanceof String) {
            String modId = ((String) item).trim();
            if (modId.isEmpty()) {
                return null;
            }
            return new Dependency(modId, ANY_VERSION, mandatory, SIDE_BOTH);
        }

        if (item instanceof Map) {
            Map<String, Object> object = Json.asObject(item);
            String modId = Json.string(object, "id", null);
            if (modId == null || modId.isEmpty()) {
                return null;
            }
            String range = Json.string(object, "version", ANY_VERSION);
            return new Dependency(modId, normalizeRange(range), mandatory, SIDE_BOTH);
        }

        return null;
    }

    /**
     * 读取冲突区段，只登记 modId
     *
     * @param root    顶层对象
     * @param section 区段名，如 breaks / conflicts
     * @param target  冲突 modId 列表
     */
    private static void readConflictSection(Map<String, Object> root,
                                            String section,
                                            List<String> target) {
        Object value = root.get(section);
        if (value == null) {
            return;
        }

        if (value instanceof Map) {
            for (String modId : Json.asObject(value).keySet()) {
                if (modId != null && !modId.isEmpty() && !target.contains(modId)) {
                    target.add(modId);
                }
            }
            return;
        }

        if (value instanceof List) {
            for (Object item : Json.asList(value)) {
                if (item instanceof String) {
                    String modId = ((String) item).trim();
                    if (!modId.isEmpty() && !target.contains(modId)) {
                        target.add(modId);
                    }
                } else if (item instanceof Map) {
                    String modId = Json.string(Json.asObject(item), "id", null);
                    if (modId != null && !modId.isEmpty() && !target.contains(modId)) {
                        target.add(modId);
                    }
                }
            }
        }
    }

    /**
     * 读取 jars 字段登记的嵌套 jar 路径
     *
     * @param root 顶层对象
     * @return 嵌套 jar 在 jar 内的路径列表
     *
     * 支持的写法：
     *   · [{"file": "META-INF/jars/foo.jar"}, ...]
     *   · {"file": "META-INF/jars/foo.jar"}
     */
    private static List<String> readDeclaredJars(Map<String, Object> root) {
        List<String> paths = new ArrayList<>();
        Object value = root.get("jars");
        if (value == null) {
            return paths;
        }

        if (value instanceof Map) {
            addJarPath(paths, Json.asObject(value));
            return paths;
        }

        if (value instanceof List) {
            for (Object item : Json.asList(value)) {
                if (item instanceof String) {
                    String path = ((String) item).trim();
                    if (!path.isEmpty()) {
                        paths.add(path);
                    }
                } else if (item instanceof Map) {
                    addJarPath(paths, Json.asObject(item));
                }
            }
        }
        return paths;
    }

    /**
     * 从 jars 的一项里取 file 字段
     *
     * @param paths  路径列表
     * @param object jars 数组的一项
     */
    private static void addJarPath(List<String> paths, Map<String, Object> object) {
        String file = Json.string(object, "file", null);
        if (file != null && !file.trim().isEmpty()) {
            paths.add(file.trim());
        }
    }

    /**
     * 把依赖值拼成单条区间表达式
     *
     * @param value 字符串或字符串数组
     * @return 区间表达式；数组按“任一满足”用双竖线连接
     */
    private static String joinPredicates(Object value) {
        if (value instanceof String) {
            return normalizeRange((String) value);
        }

        if (value instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object item : Json.asList(value)) {
                if (!(item instanceof String)) {
                    continue;
                }
                String text = ((String) item).trim();
                if (text.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" || ");
                }
                sb.append(text);
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }

        return ANY_VERSION;
    }

    /**
     * 规范区间文本
     *
     * @param range 原始区间
     * @return 空值按任意版本处理
     */
    private static String normalizeRange(String range) {
        if (range == null || range.trim().isEmpty()) {
            return ANY_VERSION;
        }
        return range.trim();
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
