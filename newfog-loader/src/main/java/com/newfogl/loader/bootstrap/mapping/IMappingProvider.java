package com.newfogl.loader.bootstrap.mapping;

import java.io.IOException;
import java.nio.file.Path;

/**
 * IMappingProvider - 映射提供者接口
 *
 * 文档依据：11 号文档 3.8 节（命名空间统一）、2.6 节（共享层基线随版本切换）
 *
 * 职责：
 *   · 描述"某个游戏版本用哪套映射、运行期命名空间是什么"
 *   · 按版本装载映射链，供预转换、审批与运行期查询使用
 *
 * 不负责：
 *   · 字节码改写（由 NewFogClassRemapper / 官方变换件负责）
 *   · 决定什么时候转换（由 PreTransformStage / GameBootstrap 负责）
 *
 * 说明：
 *   · 预转换与引导层只依赖本接口，不出现具体映射表类型
 *   · 1.20.x 由 SrgMappingProvider 实现；1.21+ 的 Mojmap 提供者后续补，
 *     未实现的版本会明确报错，不会静默用错命名空间
 *
 * @author NewFogL
 * @since 1.0.3
 */
public interface IMappingProvider {

    /**
     * 提供者标识
     *
     * @return 形如 srg / mojmap
     */
    String id();

    /**
     * 运行期命名空间
     *
     * @return 形如 srg / named
     */
    String runtimeNamespace();

    /**
     * 当前环境是否有这套映射
     *
     * @param librariesDir libraries 目录
     * @return 可用返回 true
     */
    boolean isAvailable(Path librariesDir);

    /**
     * 装载映射链
     *
     * @param librariesDir    libraries 目录
     * @param intermediaryJar intermediary jar；Mojmap 提供者可以不用
     * @return 装载结果
     * @throws IOException 数据缺失或格式不对
     */
    LoadedMappings load(Path librariesDir, Path intermediaryJar) throws IOException;

    /**
     * 一套已装载的映射
     */
    final class LoadedMappings {

        /** intermediary 对照表 */
        public final IntermediaryMappings intermediary;
        /** 官方名 + SRG 对照表 */
        public final MojangSrgMappings srg;
        /** 转换链 */
        public final IntermediaryToOfficialMappings chain;

        public LoadedMappings(IntermediaryMappings intermediary, MojangSrgMappings srg,
                              IntermediaryToOfficialMappings chain) {
            this.intermediary = intermediary;
            this.srg = srg;
            this.chain = chain;
        }

        /**
         * 单行摘要
         *
         * @return 形如 类 7413 / 字段 32923 / 方法 35743
         */
        public String summary() {
            if (intermediary == null) {
                return "未装载";
            }
            return "类 " + intermediary.classCount() + " / 字段 "
                    + intermediary.fieldCount() + " / 方法 " + intermediary.methodCount();
        }
    }
}
