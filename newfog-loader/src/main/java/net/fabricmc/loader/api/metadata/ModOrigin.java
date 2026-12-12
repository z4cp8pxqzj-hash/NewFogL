package net.fabricmc.loader.api.metadata;

import java.nio.file.Path;
import java.util.List;

/**
 * ModOrigin - 模组来源信息
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.metadata.ModOrigin 同名同签名
 *   · 说明模组来自磁盘路径还是别的模组内嵌
 *
 * 不负责：
 *   · 扫描与定位（由 ModDiscovery / 部署阶段负责）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModOrigin {

    /** 来源种类 */
    enum Kind {
        /** 来自独立路径 */
        PATH,
        /** 来自另一个模组的内嵌 jar */
        NESTED,
        /** 未知 */
        UNKNOWN
    }

    /**
     * 来源种类
     *
     * @return 种类
     */
    Kind getKind();

    /**
     * 来源路径
     *
     * @return 路径列表
     */
    List<Path> getPaths();

    /**
     * 内嵌来源的父模组 id
     *
     * @return 父模组 id；非内嵌返回 null
     */
    String getParentModId();

    /**
     * 内嵌来源在父模组里的位置
     *
     * @return 位置；非内嵌返回 null
     */
    String getParentSubLocation();
}
