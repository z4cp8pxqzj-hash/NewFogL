package com.newfogl.loader.bootstrap;

import com.newfogl.loader.bootstrap.mapping.IntermediaryMappings;
import com.newfogl.loader.bootstrap.mapping.MojangSrgMappings;
import net.fabricmc.loader.api.MappingResolver;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * FabricMappingResolver - 把 Fabric 的 intermediary 名字翻到运行时命名空间
 *
 * 文档依据：11 号文档 3.8 节（一条运行链只允许一个命名空间）、
 *           2.6 节路线甲（兼容层提供接口翻译）
 *
 * 职责：
 *   · 实现 fabric-loader 的 MappingResolver
 *   · 类名：intermediary → 混淆 → 官方名（与预转换同一条链）
 *   · 成员名：当前命名空间原样返回，其它命名空间明确抛错
 *
 * 不负责：
 *   · 映射数据本身（由 IntermediaryMappings / MojangSrgMappings 提供）
 *
 * 说明：
 *   · 运行时类名是官方名、成员名是 SRG，当前命名空间报 "srg"
 *   · 成员名映射暂未接入，抛错比返回猜出来的名字安全
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class FabricMappingResolver implements MappingResolver {

    /** 运行时命名空间 */
    private static final String CURRENT = "srg";

    /** intermediary 表，可为空 */
    private final IntermediaryMappings intermediary;
    /** 官方 + SRG 表，可为空 */
    private final MojangSrgMappings srg;

    /** 官方名 → intermediary 名，首次反查时建立 */
    private volatile Map<String, String> reverse;

    FabricMappingResolver(IntermediaryMappings intermediary, MojangSrgMappings srg) {
        this.intermediary = intermediary;
        this.srg = srg;
    }

    @Override
    public Collection<String> getNamespaces() {
        return List.of(CURRENT, "official", "intermediary");
    }

    @Override
    public String getCurrentRuntimeNamespace() {
        return CURRENT;
    }

    @Override
    public String mapClassName(String namespace, String className) {
        if (className == null || className.isEmpty() || namespace == null
                || isOfficialLike(namespace)) {
            return className;
        }
        if (!"intermediary".equalsIgnoreCase(namespace)) {
            throw new IllegalArgumentException("不认识的命名空间: " + namespace);
        }
        if (intermediary == null) {
            throw new IllegalStateException("intermediary 映射表未载入，无法翻译类名: " + className);
        }

        String internal = className.replace('.', '/');
        String obf = intermediary.classToObf(internal);
        if (obf == null) {
            // tiny 表不收录没改名的类，这类名字两边一致
            return className;
        }
        String official = srg == null ? null : srg.officialClassOfObf(obf);
        return (official == null ? obf : official).replace('/', '.');
    }

    @Override
    public String unmapClassName(String namespace, String className) {
        if (className == null || className.isEmpty() || namespace == null
                || isOfficialLike(namespace)) {
            return className;
        }
        if (!"intermediary".equalsIgnoreCase(namespace)) {
            throw new IllegalArgumentException("不认识的命名空间: " + namespace);
        }
        String internal = className.replace('.', '/');
        String mapped = reverse().get(internal);
        // 表里没有说明这个类没改过名，两边一致
        return mapped == null ? className : mapped.replace('/', '.');
    }

    @Override
    public String mapFieldName(String namespace, String owner, String name,
                               String descriptor) {
        if (namespace == null || CURRENT.equalsIgnoreCase(namespace)) {
            return name;
        }
        throw new UnsupportedOperationException(
                "成员名映射暂不支持: " + namespace + " " + owner + "#" + name);
    }

    @Override
    public String mapMethodName(String namespace, String owner, String name,
                                String descriptor) {
        if (namespace == null || CURRENT.equalsIgnoreCase(namespace)) {
            return name;
        }
        throw new UnsupportedOperationException(
                "成员名映射暂不支持: " + namespace + " " + owner + "#" + name);
    }

    /**
     * 命名空间是否与运行时一致
     *
     * @param namespace 命名空间
     * @return 一致返回 true
     */
    private boolean isOfficialLike(String namespace) {
        String lower = namespace.toLowerCase(Locale.ROOT);
        return CURRENT.equals(lower) || "official".equals(lower) || "mojang".equals(lower);
    }

    /**
     * 建立官方名 → intermediary 名的反查表
     *
     * @return 反查表
     */
    private Map<String, String> reverse() {
        Map<String, String> cached = reverse;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (reverse != null) {
                return reverse;
            }
            Map<String, String> built = new LinkedHashMap<>();
            if (intermediary != null) {
                for (Map.Entry<String, String> entry
                        : intermediary.classEntries().entrySet()) {
                    String official = mapClassName("intermediary", entry.getKey());
                    if (official != null) {
                        built.putIfAbsent(official.replace('.', '/'), entry.getKey());
                    }
                }
            }
            reverse = built;
            return built;
        }
    }
}
