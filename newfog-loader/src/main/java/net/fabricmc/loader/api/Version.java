package net.fabricmc.loader.api;

/**
 * Version - 版本号接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.Version 保持同名
 *   · 只暴露模组最常用的 getFriendlyString
 *
 * 不负责：
 *   · 版本区间比较与语义化解析（沙盒模式不做依赖版本校验）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface Version {

    /**
     * 可读的版本字符串
     *
     * @return 例如 "1.2.3"
     */
    String getFriendlyString();
}
