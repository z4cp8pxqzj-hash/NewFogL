package net.fabricmc.api;

/**
 * EnvType - 运行环境类型
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.api.EnvType 同名同常量
 *   · 供 FabricLoader.getEnvironmentType 返回
 *
 * @author NewFogL
 * @since 1.0.0
 */
public enum EnvType {

    /** 客户端 */
    CLIENT,

    /** 专用服务端 */
    SERVER
}
