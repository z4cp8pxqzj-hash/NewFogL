package net.fabricmc.loader.api.metadata.version;

import net.fabricmc.loader.api.Version;

import java.util.Collection;
import java.util.function.Predicate;

/**
 * VersionPredicate - 版本约束
 *
 * 文档依据：03 号文档 11.2 节（FabricLoader API 兼容）
 *
 * 说明：沙盒模式不解析版本区间，只提供类型与最小判定
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface VersionPredicate extends Predicate<Version> {

    Collection<? extends PredicateTerm> getTerms();

    VersionInterval getInterval();

    /** 约束项（官方实现里有具体字段，这里只保留类型） */
    interface PredicateTerm {
    }
}
