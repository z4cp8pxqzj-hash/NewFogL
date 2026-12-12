package com.newfogl.loader.version;

/**
 * VersionRuleSelfTest - 版本规则自检
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.4 节
 *
 * 职责：
 *   · 用固定样例检查 ModVersion 与 VersionPredicate 的行为
 *   · 覆盖这次实际踩到的坑：带减号的版本、通配、Maven 区间、预发布
 *
 * 不负责：
 *   · 启动游戏
 *   · 读取真实模组
 *
 * 用法：
 *   java -cp newfog-loader.jar com.newfogl.loader.version.VersionRuleSelfTest
 *
 * 说明：
 *   · 项目没有单元测试框架，这里用最小 main 做回归，避免每次靠启动游戏验证
 *   · 退出码 0 表示全部通过，1 表示有失败项
 */
public final class VersionRuleSelfTest {

    private static int passed;
    private static int failed;

    private VersionRuleSelfTest() {
    }

    public static void main(String[] args) {
        // 这次的实际报错：本地 2.6.22 被判成低于 2.4.32
        check("1.20.1-2.6.22", ">=1.20.1-2.4.32", true);
        check("1.20.1-2.4.31", ">=1.20.1-2.4.32", false);
        check("1.19.2", ">=1.20.1", false);

        // 构建元数据必须忽略
        check("0.92.12+1.20.1", ">=0.92.0", true);
        check("0.5.13+mc1.20.1", "0.5.x", true);
        check("0.6.0", "0.5.x", false);

        // Maven 区间
        check("1.20.1", "[1.20.1,1.21)", true);
        check("1.21", "[1.20.1,1.21)", false);
        check("1.0.0", "[1.0.0]", true);
        check("1.0.1", "[1.0.0]", false);
        check("2.0.0", "[1.0, 2.0)", false);

        // 波浪号与插入号
        check("1.2.9", "~1.2", true);
        check("1.3.0", "~1.2", false);
        check("1.9.0", "^1.2.3", true);
        check("2.0.0", "^1.2.3", false);
        check("0.2.9", "^0.2.3", true);
        check("0.3.0", "^0.2.3", false);

        // 空格并列、双竖线任一
        check("1.2.3", ">=1.0 <2.0", true);
        check("2.1.0", ">=1.0 <2.0", false);
        check("1.20.1", ">= 1.20.1", true);
        check("2.5.0", ">=3.0 || >=1.0", true);
        check("2.5.0", ">=3.0 || >=3.5", false);

        // 通配任意
        check("1.0.0", "*", true);

        // Maven 区间通配边界：* 表示任意版本，视作无边
        // 回归：pineapple_delight 依赖 farmersdelight [*,)，本地 1.20.1-1.3.4 曾误判缺失
        checkMaven("1.20.1-1.3.4", "[*,)", true);
        checkMaven("0.0.1", "[*,)", true);
        checkMaven("1.20.1-1.3.4", "[*,*)", true);
        checkMaven("1.20.1-1.3.4", "[1.20.1,*)", true);
        checkMaven("1.20.1-1.3.4", "(,1.20.1-1.3.4]", true);

        // 预发布低于同基线正式版
        check("1.0.0-beta", ">=1.0.0", false);
        check("1.0.0-beta", "<1.0.0", true);

        // Forge / NeoForge 语义：减号是分隔符，不能按 Fabric 预发布处理
        checkMaven("1.20.1-47.2.0", "[1.20.1,1.21)", true);
        checkMaven("1.20.1-47.2.0", ">=1.20.1", true);
        checkMaven("1.20.1-47.2.0", "<1.20.1", false);
        checkMaven("1.0.0-beta", "<1.0.0", true);
        checkMaven("1.0.0-beta", ">=1.0.0", false);
        checkMaven("1.0.0-alpha", "<1.0.0-beta", true);
        checkMaven("1.0.0-1", ">1.0.0", true);
        checkMaven("47.2.0", "[47,48)", true);

        // Forge / NeoForge 语义：versionRange 裸版本是"最低版本要求"（[x,)），非精确相等
        // 回归：enhancedvisuals 依赖 creativecore 2.11.5，本地 2.12.42 曾误判缺失
        checkMaven("2.12.42", "2.11.5", true);
        checkMaven("2.11.5", "2.11.5", true);
        checkMaven("2.11.4", "2.11.5", false);
        checkMaven("1.20.1-2.6.22", "1.20.1-2.4.32", true);

        // FABRIC 语义：裸版本精确匹配，缺段按 0 补齐（1.20 == 1.20.0）
        check("1.20.0", "1.20", true);
        check("1.20.1", "1.20", false);
        check("1.2.4", "1.2.3", false);
        check("4.7.2", ">=4.4.9", true);
        check("4.8.3", ">=4.4.9", true);

        System.out.println();
        System.out.println("共 " + (passed + failed) + " 项，通过 " + passed
                + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /**
     * 校验一项
     *
     * @param version  本地版本
     * @param range    区间
     * @param expected 期望结果
     */
    private static void check(String version, String range, boolean expected) {
        boolean actual = VersionPredicate.matches(version, range);
        if (actual == expected) {
            passed++;
            System.out.println("[PASS] " + version + "  " + range);
        } else {
            failed++;
            System.out.println("[FAIL] " + version + "  " + range
                    + "  期望 " + expected + "，实际 " + actual);
        }
    }

    /**
     * 按 Forge / NeoForge 语义校验一项
     *
     * @param version  本地版本
     * @param range    区间
     * @param expected 期望结果
     */
    private static void checkMaven(String version, String range, boolean expected) {
        boolean actual = VersionPredicate.matches(version, range, VersionStyle.MAVEN);
        if (actual == expected) {
            passed++;
            System.out.println("[PASS] " + version + "  " + range + "  (Maven)");
        } else {
            failed++;
            System.out.println("[FAIL] " + version + "  " + range + "  (Maven)"
                    + "  期望 " + expected + "，实际 " + actual);
        }
    }
}
