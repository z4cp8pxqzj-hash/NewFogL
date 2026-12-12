package net.fabricmc.loader.api;

import java.util.Collection;

/**
 * MappingResolver - 名字空间映射查询
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）、11 号文档 3.8 节
 *           （一条运行链只允许一个命名空间）
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.MappingResolver 同名同签名
 *   · 把模组命名空间（intermediary）的名字翻到运行时命名空间
 *
 * 不负责：
 *   · 映射数据本身（由 IntermediaryMappings / MojangSrgMappings 提供）
 *
 * 说明：
 *   · 运行时类名是官方名、成员名是 SRG，当前命名空间因此报 "srg"
 *   · 成员名映射暂不支持，调用会明确抛错，不返回猜出来的名字
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface MappingResolver {

    /**
     * 可用命名空间
     *
     * @return 命名空间集合
     */
    Collection<String> getNamespaces();

    /**
     * 运行时命名空间
     *
     * @return 当前运行时的命名空间名
     */
    String getCurrentRuntimeNamespace();

    /**
     * 类名映射到运行时命名空间
     *
     * @param namespace 源命名空间
     * @param className 类名（点分）
     * @return 运行时命名空间下的类名
     */
    String mapClassName(String namespace, String className);

    /**
     * 类名映射回指定命名空间
     *
     * @param namespace 目标命名空间
     * @param className 运行时类名（点分）
     * @return 目标命名空间下的类名
     */
    String unmapClassName(String namespace, String className);

    /**
     * 字段名映射到运行时命名空间
     *
     * @param namespace   源命名空间
     * @param owner       所属类（点分）
     * @param name        字段名
     * @param descriptor  描述符
     * @return 运行时命名空间下的字段名
     */
    String mapFieldName(String namespace, String owner, String name, String descriptor);

    /**
     * 方法名映射到运行时命名空间
     *
     * @param namespace   源命名空间
     * @param owner       所属类（点分）
     * @param name        方法名
     * @param descriptor  描述符
     * @return 运行时命名空间下的方法名
     */
    String mapMethodName(String namespace, String owner, String name, String descriptor);
}
