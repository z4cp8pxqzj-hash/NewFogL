package com.newfogl.loader.bootstrap.mapping;

import java.io.IOException;
import java.nio.file.Path;

/**
 * SrgMappingProvider - 1.20.x 的 SRG 映射提供者
 *
 * 文档依据：11 号文档 3.8 节（1.20.1 运行期命名是 SRG）
 *
 * 职责：
 *   · 用 intermediary jar + Forge 安装产物里的官方映射与 tsrg 组出转换链
 *   · 对外只暴露 IMappingProvider 契约
 *
 * 不负责：
 *   · 映射数据本身的解析（由 IntermediaryMappings / MojangSrgMappings 负责）
 *   · 1.21+ 的 Mojmap 命名（后续由另一个提供者实现）
 *
 * @author NewFogL
 * @since 1.0.3
 */
public final class SrgMappingProvider implements IMappingProvider {

    @Override
    public String id() {
        return "srg";
    }

    @Override
    public String runtimeNamespace() {
        return "srg";
    }

    @Override
    public boolean isAvailable(Path librariesDir) {
        return MojangSrgMappings.isAvailable(librariesDir);
    }

    @Override
    public LoadedMappings load(Path librariesDir, Path intermediaryJar) throws IOException {
        IntermediaryMappings intermediary = IntermediaryMappings.load(intermediaryJar);
        MojangSrgMappings srg = MojangSrgMappings.load(librariesDir);
        return new LoadedMappings(intermediary, srg,
                IntermediaryToOfficialMappings.of(intermediary, srg));
    }
}
