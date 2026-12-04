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
        if (tags == null || tags.isEmpty()) {
            throw new IllegalArgumentException("没有可选的加载器");
        }
        if (tags.size() == 1) {
            return new Decision(tags.get(0), "只有一套清单");
        }

        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
            if (fabricEntry != null && tags.contains(LoaderTag.FABRIC)) {
                Map<String, Object> root = Json.asObject(
                        Json.parse(read(zip, fabricEntry)));
                if (!Json.object(root, "entrypoints").isEmpty()) {
                    return new Decision(LoaderTag.FABRIC, "fabric.mod.json 声明了入口");
                }
                Map<String, Object> depends = Json.object(root, "depends");
                if (depends.containsKey("fabric-api") || depends.containsKey("fabricloader")) {
                    return new Decision(LoaderTag.FABRIC, "fabric.mod.json 依赖 Fabric API");
                }
            }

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
                // NeoForge 清单存在但没有更强的信号，优先于 Forge 兜底
                return new Decision(LoaderTag.NEOFORGE, "存在 neoforge.mods.toml");
            }
        }

        if (tags.contains(LoaderTag.FABRIC)) {
            return new Decision(LoaderTag.FABRIC, "无更强信号，落到默认宿主");
        }
        return new Decision(tags.get(0), "无更强信号，取第一个");
    }

    /**
     * 判断 toml 依赖区里是否出现指定 modId
     *
     * @param toml  toml 文本
     * @param modId 依赖 id
     * @return 出现返回 true
     */
    private static boolean containsDep(String toml, String modId) {
        return toml.contains("modId=\"" + modId + "\"")
                || toml.contains("modId = \"" + modId + "\"");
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
