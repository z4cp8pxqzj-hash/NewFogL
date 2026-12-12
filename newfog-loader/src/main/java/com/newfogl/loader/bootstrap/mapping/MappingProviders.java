package com.newfogl.loader.bootstrap.mapping;

/**
 * MappingProviders - 按游戏版本选择映射提供者
 *
 * 文档依据：11 号文档 3.8 节（命名空间统一：1.20.1 SRG，升级只改配置不改流程）
 *
 * 职责：
 *   · 把"版本 → 映射提供者"的选择收在一处，流程代码只拿接口
 *   · 未实现的版本明确报错，避免静默用错命名空间
 *
 * 不负责：
 *   · 映射数据装载（由具体提供者负责）
 *   · 运行期命名空间的使用（由调用方按 provider.runtimeNamespace() 决定）
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class MappingProviders {

    private MappingProviders() {
    }

    /**
     * 按游戏版本选提供者
     *
     * @param gameVersion 游戏版本，可为空（按 1.20.x 处理）
     * @return 映射提供者
     * @throws IllegalStateException 该版本尚未实现
     */
    public static IMappingProvider forGame(String gameVersion) {
        if (gameVersion == null || gameVersion.isEmpty()
                || gameVersion.startsWith("1.20")) {
            return new SrgMappingProvider();
        }
        throw new IllegalStateException("游戏版本 " + gameVersion
                + " 的映射提供者尚未实现（当前支持 1.20.x / SRG）");
    }

    /**
     * 按运行期命名空间选提供者
     *
     * @param runtimeNamespace 命名空间，可为空
     * @return 映射提供者
     * @throws IllegalStateException 该命名空间尚未实现
     */
    public static IMappingProvider forRuntimeNamespace(String runtimeNamespace) {
        if (runtimeNamespace == null || runtimeNamespace.isEmpty()
                || "srg".equalsIgnoreCase(runtimeNamespace)) {
            return new SrgMappingProvider();
        }
        throw new IllegalStateException("运行期命名空间 " + runtimeNamespace
                + " 的映射提供者尚未实现（当前支持 SRG）");
    }
}
