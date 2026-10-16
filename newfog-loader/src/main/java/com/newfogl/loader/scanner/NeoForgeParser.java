package com.newfogl.loader.scanner;

import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Path;

/**
 * NeoForgeParser - NeoForge 模组元数据解析器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.4 节
 *
 * 职责：
 *   · 解析 NeoForge 的 mods.toml / neoforge.mods.toml
 *   · 委托给 ForgeParser，因为两者格式相同
 *
 * 说明：
 *   · NeoForge 的元数据格式与 Forge 完全一致
 *   · 差别只在 loaderType 参数
 *   · 单独保留这个类，是为了将来 NeoForge 格式变化时有地方改
 *
 * 被依赖：
 *   · MetadataScanner - 扫描到 NeoForge 模组时调用
 */
public class NeoForgeParser {

    /**
     * 解析 NeoForge 模组的元数据
     *
     * @param jarPath jar 文件路径
     * @return ModDescriptor，loaderType = NEOFORGE
     * @throws IOException 读取 jar 失败
     */
    public static ModDescriptor parse(Path jarPath) throws IOException {
        return ForgeParser.parse(jarPath, LoaderTag.NEOFORGE);
    }
}