package net.fabricmc.loader.api.metadata;

import net.fabricmc.loader.api.Version;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * ModMetadata - 模组元数据接口
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.metadata.ModMetadata 同名同签名
 *   · 已知字段由实现类给出；未知字段明确返回空值而不是猜
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface ModMetadata {

    /**
     * 模组 id
     *
     * @return 例如 "sodium"
     */
    String getId();

    /**
     * 模组版本
     *
     * @return 版本对象
     */
    Version getVersion();

    /**
     * 显示名
     *
     * @return 例如 "Sodium"
     */
    String getName();

    /**
     * 描述
     *
     * @return 描述文本，可能为空串
     */
    String getDescription();

    /**
     * 元数据类型
     *
     * @return 固定 fabric
     */
    default String getType() {
        return "fabric";
    }

    /**
     * 提供能力
     *
     * @return 空集合
     */
    default Collection<String> getProvides() {
        return List.of();
    }

    /**
     * 适用环境
     *
     * @return 通用
     */
    default ModEnvironment getEnvironment() {
        return ModEnvironment.UNIVERSAL;
    }

    /**
     * 依赖声明
     *
     * @return 空集合
     */
    default Collection<ModDependency> getDependencies() {
        return List.of();
    }

    /**
     * 强依赖
     *
     * @return 空集合
     */
    default Collection<ModDependency> getDepends() {
        return filterDependencies(ModDependency.Kind.DEPENDS);
    }

    /**
     * 建议安装
     *
     * @return 空集合
     */
    default Collection<ModDependency> getRecommends() {
        return filterDependencies(ModDependency.Kind.RECOMMENDS);
    }

    /**
     * 可选安装
     *
     * @return 空集合
     */
    default Collection<ModDependency> getSuggests() {
        return filterDependencies(ModDependency.Kind.SUGGESTS);
    }

    /**
     * 冲突
     *
     * @return 空集合
     */
    default Collection<ModDependency> getConflicts() {
        return filterDependencies(ModDependency.Kind.CONFLICTS);
    }

    /**
     * 破坏
     *
     * @return 空集合
     */
    default Collection<ModDependency> getBreaks() {
        return filterDependencies(ModDependency.Kind.BREAKS);
    }

    /**
     * 作者
     *
     * @return 空集合
     */
    default Collection<Person> getAuthors() {
        return List.of();
    }

    /**
     * 贡献者
     *
     * @return 空集合
     */
    default Collection<Person> getContributors() {
        return List.of();
    }

    /**
     * 联系方式
     *
     * @return 空联系信息
     */
    default ContactInformation getContact() {
        return ContactInformation.EMPTY;
    }

    /**
     * 许可证
     *
     * @return 空集合
     */
    default Collection<String> getLicense() {
        return List.of();
    }

    /**
     * 图标路径
     *
     * @param size 期望尺寸
     * @return 空
     */
    default Optional<String> getIconPath(int size) {
        return Optional.empty();
    }

    /**
     * 是否声明了某个自定义字段
     *
     * @param key 字段名
     * @return 没有返回 false
     */
    default boolean containsCustomValue(String key) {
        return false;
    }

    /**
     * 取自定义字段
     *
     * 沙盒模式不解析自定义字段，返回值明确为空。
     *
     * @param key 字段名
     * @return null
     */
    default CustomValue getCustomValue(String key) {
        return null;
    }

    /**
     * 全部自定义字段
     *
     * @return 空表
     */
    default Map<String, CustomValue> getCustomValues() {
        return Map.of();
    }

    /**
     * 是否声明了某个自定义元素
     *
     * @param key 元素名
     * @return 没有返回 false
     */
    default boolean containsCustomElement(String key) {
        return false;
    }

    /**
     * 按种类过滤依赖
     *
     * @param kind 种类
     * @return 过滤结果
     */
    private Collection<ModDependency> filterDependencies(ModDependency.Kind kind) {
        java.util.List<ModDependency> result = new java.util.ArrayList<>();
        for (ModDependency dependency : getDependencies()) {
            if (dependency.getKind() == kind) {
                result.add(dependency);
            }
        }
        return result;
    }
}
