package com.newfogl.loader.scanner;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * UniversalRoomChooser - 通用包只选择一个房间
 *
 * 文档依据：11 号文档 3.11 节（入口按最大兼容性）、03 号文档 6.2 节
 *
 * 职责：
 *   · 一份 jar 带多套清单时，按"哪套清单最像这个包真正要用的"选一个加载器
 *   · 给出选择理由，供日志与排查
 *
 * 不负责：
 *   · 解析模组元数据（由 Parser 负责）
 *   · 部署（由 ModDeployer 负责）
 *
 * 为什么只选一个：
 *   同一个 jar 进多个房间会各定义一份类、各跑一份静态状态，还会争用
 *   config / resourcepacks / 按键 / 命令等全局资源。宁可选错一个房间，
 *   也好过三份同时跑出难以定位的问题。
 *
 * 判定顺序：
 *   1. Fabric 清单里有非空 entrypoints → FABRIC（最明确的入口声明）
 *   2. Fabric 清单依赖 fabric-api / fabricloader → FABRIC
 *   3. mods.toml / neoforge.mods.toml 依赖 forge / neoforge → 对应加载器
 *   4. 都没有 → FABRIC（当前默认宿主路径）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class UniversalRoomChooser {

    /** 选择结果 */
    public static final class Decision {

        /** 选中的加载器 */
        public final LoaderTag loader;
        /** 选择理由 */
        public final String reason;

        Decision(LoaderTag loader, String reason) {
            this.loader = loader;
            this.reason = reason;
        }
    }

    private UniversalRoomChooser() {
    }

    /**
     * 从多个已声明的加载器里选一个
     *
     * @param jar  jar 文件
     * @param tags 该 jar 声明的全部加载器
     * @return 选择结果
     * @throws IOException 读取 jar 失败
     */
    public static Decision choose(Path jar, List<LoaderTag> tags) throws IOException {
        return choose(jar, tags, null);
    }

    /**
     * 从多个已声明的加载器里选一个，并参考整个模组包的加载器倾向
     *
     * @param jar        jar 文件
     * @param tags       该 jar 声明的全部加载器
     * @param preferred  模组包的主要加载器，可为空
     * @return 选择结果
     * @throws IOException 读取 jar 失败
     */
    public static Decision choose(Path jar, List<LoaderTag> tags,
                                  LoaderTag preferred) throws IOException {
        if (tags == null || tags.isEmpty()) {
            throw new IllegalArgumentException("没有可选的加载器");
        }
        if (tags.size() == 1) {
            return new Decision(tags.get(0), "只有一套清单");
        }

        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
            Map<String, Object> fabricRoot = null;
            if (fabricEntry != null) {
                try {
                    fabricRoot = Json.asObject(Json.parse(read(zip, fabricEntry)));
                } catch (RuntimeException e) {
                    // 坏清单不能反过来把整包判给 Fabric，落到后面的 Forge 判定
                    fabricRoot = null;
                }
            }

            // 0. 文件名标注：-forge / -neoforge / -fabric 是最直接的构建目标
            String fileName = jar.getFileName().toString()
                    .toLowerCase(java.util.Locale.ROOT);
            if (fileName.contains("neoforge") && tags.contains(LoaderTag.NEOFORGE)) {
                return new Decision(LoaderTag.NEOFORGE, "文件名标注 NeoForge");
            }
            if (fileName.contains("forge") && !fileName.contains("fabric")
                    && tags.contains(LoaderTag.FORGE)) {
                return new Decision(LoaderTag.FORGE, "文件名标注 Forge");
            }
            if (fileName.contains("fabric") && !fileName.contains("forge")
                    && tags.contains(LoaderTag.FABRIC)) {
                return new Decision(LoaderTag.FABRIC, "文件名标注 Fabric");
            }

            // 1. 整个模组包以某一家为主时，双清单包跟着主加载器走。
            //    Forge / NeoForge 包里的通用 jar 不应该被塞进 Fabric 房间
            //    M02-006 口径：两个倾向分支刻意不对称，依据 03 号文档 6.2 节
            //    "包倾向"条目。跟 Fabric 必须本 jar 拿得出真实入口，否则进了
            //    Fabric 房间没人补它的依赖；跟 Forge / NeoForge 只要求本 jar
            //    自己也带该家清单（tags.contains），代价是"Forge 包里带可用
            //    Fabric 入口的通用 jar"留在 Forge 房间，属文档已声明的取舍
            if (preferred == LoaderTag.FABRIC
                    && fabricRoot != null
                    && hasUsableFabricEntrypoint(zip, fabricRoot)) {
                return new Decision(LoaderTag.FABRIC, "模组包以 Fabric 为主");
            }
            if ((preferred == LoaderTag.FORGE || preferred == LoaderTag.NEOFORGE)
                    && tags.contains(preferred)) {
                return new Decision(preferred, "模组包以 " + preferred + " 为主");
            }

            // 2. Fabric 入口类必须真实存在于 jar 内：
            //    有些 Forge 包也塞了一份 fabric.mod.json，入口类却不在包里，
            //    按"有清单就算 Fabric"会把这些包错误地送进 Fabric 房间
            if (fabricRoot != null && tags.contains(LoaderTag.FABRIC)
                    && hasUsableFabricEntrypoint(zip, fabricRoot)) {
                return new Decision(LoaderTag.FABRIC, "Fabric 入口类在 jar 内");
            }

            // 2. Forge / NeoForge 的依赖声明
            ZipEntry forgeEntry = zip.getEntry("META-INF/mods.toml");
            if (forgeEntry != null) {
                String toml = read(zip, forgeEntry);
                if (containsDep(toml, "neoforge") && tags.contains(LoaderTag.NEOFORGE)) {
                    return new Decision(LoaderTag.NEOFORGE, "mods.toml 依赖 neoforge");
                }
                if (containsDep(toml, "forge") && tags.contains(LoaderTag.FORGE)) {
                    return new Decision(LoaderTag.FORGE, "mods.toml 依赖 forge");
                }
            }

            ZipEntry neoEntry = zip.getEntry("META-INF/neoforge.mods.toml");
            if (neoEntry != null && tags.contains(LoaderTag.NEOFORGE)) {
                return new Decision(LoaderTag.NEOFORGE, "存在 neoforge.mods.toml");
            }

            // 3. 双重清单但 Fabric 入口不可用时，优先 Forge 原生房间
            if (fabricRoot != null && tags.contains(LoaderTag.FORGE)) {
                return new Decision(LoaderTag.FORGE, "Fabric 入口不可用，落到 Forge");
            }
        }

        if (tags.contains(LoaderTag.FABRIC)) {
            return new Decision(LoaderTag.FABRIC, "无更强信号，落到默认宿主");
        }
        return new Decision(tags.get(0), "无更强信号，取第一个");
    }

    /**
     * 判断 fabric.mod.json 声明的入口类是否真的在 jar 里
     *
     * @param zip  jar
     * @param root fabric.mod.json 根对象
     * @return 至少一个入口类存在返回 true
     */
    private static boolean hasUsableFabricEntrypoint(ZipFile zip, Map<String, Object> root) {
        Map<String, Object> entrypoints = Json.object(root, "entrypoints");
        boolean found = false;
        // M02-016 修复：补齐 Fabric 官方入口组——仅声明 server 入口的
        // Fabric 包不再被误判"入口不可用"而落进 Forge 房间
        for (String group : new String[]{"main", "client", "preLaunch", "server"}) {
            for (Object item : Json.array(entrypoints, group)) {
                String className = null;
                if (item instanceof String) {
                    className = (String) item;
                } else {
                    Map<String, Object> node = Json.asObject(item);
                    className = Json.string(node, "value", "");
                }
                if (className == null || className.isEmpty()) {
                    continue;
                }
                int methodSep = className.indexOf("::");
                if (methodSep > 0) {
                    className = className.substring(0, methodSep);
                }
                String path = className.replace('.', '/') + ".class";
                // 声明了入口却缺类，说明这套 Fabric 清单不是这个包的构建目标
                if (zip.getEntry(path) == null) {
                    return false;
                }
                found = true;
            }
        }
        return found;
    }

    /**
     * 判断 toml 依赖区里是否出现指定 modId
     *
     * @param toml  toml 文本
     * @param modId 依赖 id
     * @return 出现返回 true
     */
    private static boolean containsDep(String toml, String modId) {
        // M02-007 修复：压缩空白并兼容单/双引号两种 TOML 写法，
        // modId='forge' / modId =  "forge" 不再漏判
        String flat = toml.replaceAll("\\s+", "");
        return flat.contains("modId=\"" + modId + "\"")
                || flat.contains("modId='" + modId + "'");
    }

    /**
     * 读 zip 条目为 UTF-8 文本
     *
     * @param zip   已打开的 jar
     * @param entry 条目
     * @return 文本
     * @throws IOException 读取失败
     */
    private static String read(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
