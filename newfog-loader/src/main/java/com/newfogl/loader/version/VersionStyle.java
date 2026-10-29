package com.newfogl.loader.version;

/**
 * VersionStyle - 版本比较语义
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 区分 Fabric 与 Forge / NeoForge 对减号的不同解释
 *   · 由 ModVersion、VersionPredicate 按加载器选择
 *
 * 说明：
 *   · Fabric 把第一个减号之后当作预发布段
 *     1.20.1-2.6.22 < 1.20.1
 *   · Forge / NeoForge 按 Maven 语义把减号当分隔符
 *     1.20.1-47.2.0 > 1.20.1
 *   · 两种语义必须分开，否则修好 Fabric 会弄坏 Forge
 *
 * 被依赖：
 *   · ModVersion - 版本解析
 *   · VersionPredicate - 区间判定
 *   · DependencyChecker - 按声明依赖的模组加载器选择语义
 */
public enum VersionStyle {

    /** Fabric Loader：减号后是预发布段 */
    FABRIC,

    /** Forge / NeoForge：Maven 风格，减号是分隔符 */
    MAVEN
}
