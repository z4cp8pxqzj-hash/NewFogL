package com.newfogl.loader.bootstrap.mapping;

/**
 * NameMapper - 名字空间翻译接口
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）
 *
 * 职责：
 *   · 把模组编译时使用的名字翻成当前游戏运行时的名字
 *   · 只关心"翻不翻得动"，不关心名字从哪张表来
 *
 * 不负责：
 *   · 读取映射文件（由 IntermediaryMappings / MojangSrgMappings 负责）
 *   · 改写字节码（由 NewFogClassRemapper 负责）
 *
 * 被依赖：
 *   · NewFogClassRemapper - 逐条目调用
 *   · 各家映射表 - 各自实现一套
 *
 * 三套名字空间：
 *   · Fabric 模组：intermediary（net/minecraft/class_1297、method_1234）
 *   · Forge / NeoForge 模组：Mojang 官方类名 + SRG 成员名（m_12345_）
 *   · 运行时：混淆名（bfj、a、b…）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface NameMapper {

    /**
     * 翻译类名
     *
     * @param internalName 内部名，形如 net/minecraft/class_1297
     * @return 翻译后的内部名；没有对应映射时返回 null
     */
    String mapClass(String internalName);

    /**
     * 翻译字段名
     *
     * @param ownerInternal 所属类（源名字空间）的内部名
     * @param name          字段名（源名字空间）
     * @param desc          描述符（源名字空间）
     * @return 翻译后的字段名；没有对应映射时返回 null
     */
    String mapField(String ownerInternal, String name, String desc);

    /**
     * 翻译方法名
     *
     * @param ownerInternal 所属类（源名字空间）的内部名
     * @param name          方法名（源名字空间）
     * @param desc          描述符（源名字空间）
     * @return 翻译后的方法名；没有对应映射时返回 null
     */
    String mapMethod(String ownerInternal, String name, String desc);
}
