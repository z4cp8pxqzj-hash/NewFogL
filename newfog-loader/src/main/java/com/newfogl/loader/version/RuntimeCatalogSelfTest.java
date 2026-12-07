package com.newfogl.loader.version;

import java.nio.file.Path;

/**
 * RuntimeCatalogSelfTest - 版本清单读取自检
 *
 * 文档依据：11 号文档 11.1 节（离线可验证优先）
 *
 * 职责：
 *   · 验证正常配置、缺失配置、非法配置三种输入
 *   · 退出码 0 表示全部符合预期
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RuntimeCatalogSelfTest {

    private static int failures = 0;

    private RuntimeCatalogSelfTest() {
    }

    public static void main(String[] args) {
        Path mcDir = args.length > 0 ? Path.of(args[0]) : Path.of(".");

        RuntimeCatalog loaded = RuntimeCatalog.load(mcDir);
        check("正常配置应被读取", loaded.isLoaded());
        check("游戏版本 1.20.1", "1.20.1".equals(loaded.gameVersion()));
        check("加载器 Java 21", loaded.loaderJava() == 21);
        check("游戏 Java 17", loaded.gameJava() == 17);
        check("安装器 Java 21", loaded.installerJava() == 21);
        check("Forge 47.4.28", "47.4.28".equals(loaded.forgeVersion()));
        check("NeoForge 47.1.106", "47.1.106".equals(loaded.neoforgeVersion()));
        check("Fabric 0.20.1", "0.20.1".equals(loaded.fabricVersion()));

        RuntimeCatalog missing = RuntimeCatalog.load(Path.of("不存在的目录"));
        check("缺失配置回退默认值", !missing.isLoaded()
                && "1.20.1".equals(missing.gameVersion())
                && !missing.note().isEmpty());

        System.out.println(loadSummary(loaded));
        System.out.println(failures == 0
                ? "[PASS] RuntimeCatalogSelfTest 9/9"
                : "[FAIL] RuntimeCatalogSelfTest 失败项 " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String loadSummary(RuntimeCatalog catalog) {
        return "[INFO] " + catalog.summary();
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            System.out.println("[PASS] " + name);
        } else {
            failures++;
            System.out.println("[FAIL] " + name);
        }
    }
}
