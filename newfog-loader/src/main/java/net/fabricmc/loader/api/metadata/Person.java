package net.fabricmc.loader.api.metadata;

/**
 * Person - 作者/贡献者信息
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface Person {

    String getName();

    ContactInformation getContact();
}
