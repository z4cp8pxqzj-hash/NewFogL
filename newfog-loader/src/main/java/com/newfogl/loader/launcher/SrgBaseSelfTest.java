package com.newfogl.loader.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * SrgBaseSelfTest - SRG 基座定位逻辑的离线自检
 *
 * 文档依据：11 号文档 3.5 节（可选预转换）、3.8 节（命名空间统一）
 *
 * 职责：
 *   · 校验基座发现：预转换产物 + extra jar 都能定位到
 *   · 校验类路径顺序：srg jar 在前、extra jar 在后，且都不等于原版 client jar
 *   · 校验房间目录选择：开关关闭走部署区，开关打开且产物存在走产物目录
 *
 * 不负责：
 *   · 生成预转换产物（由 PreTransformStage / AccessTransformer 负责）
 *   · 真正启动游戏
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.launcher.SrgBaseSelfTest \
 *        &lt;cacheDir&gt; &lt;libraries 目录&gt; &lt;原版 client jar&gt;
 *
 * 说明：
 *   · cacheDir 下需已有 transformed\base\client-srg-at.jar
 *   · 房间目录选择用临时目录自造样例，不依赖真实实例
 *   · 退出码 0 表示全部通过
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class SrgBaseSelfTest {

    private static int passed;
    private static int failed;

    private SrgBaseSelfTest() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.out.println("用法: SrgBaseSelfTest <cacheDir> <libraries 目录> <原版 client jar>");
            System.exit(1);
        }

        Path cacheDir = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path vanillaClientJar = Path.of(args[2]);

        SrgBase.Base base = SrgBase.find(cacheDir, librariesDir);
        check("基座可定位", base != null);
        if (base == null) {
            finish();
            return;
        }

        check("srg jar 存在: " + base.srgJar.getFileName(),
                Files.isRegularFile(base.srgJar));
        check("extra jar 存在: " + base.extraJar.getFileName(),
                Files.isRegularFile(base.extraJar));

        List<Path> parentJars = base.parentJars();
        List<Path> cpJars = base.classpathJars();
        check("共享父只拿 srg jar（" + parentJars.size() + " 个）",
                parentJars.size() == 1 && parentJars.get(0).equals(base.srgJar));
        check("类路径只拿 extra jar（" + cpJars.size() + " 个）",
                cpJars.size() == 1 && cpJars.get(0).equals(base.extraJar));
        check("srg jar 不在系统类路径上（原版类归共享父）",
                !cpJars.contains(base.srgJar));

        boolean containsVanilla = false;
        java.util.List<Path> all = new java.util.ArrayList<>();
        all.addAll(parentJars);
        all.addAll(cpJars);
        for (Path jar : all) {
            if (Files.exists(vanillaClientJar)
                    && Files.isSameFile(jar, vanillaClientJar)) {
                containsVanilla = true;
            }
        }
        check("基座不含原版 client jar（" + vanillaClientJar.getFileName() + "）",
                !containsVanilla);

        checkRoomDir();

        finish();
    }

    /**
     * 校验房间目录选择的两条分支
     *
     * @throws IOException 临时目录创建失败
     */
    private static void checkRoomDir() throws IOException {
        Path temp = Files.createTempDirectory("nf-srgbase-");
        Path cacheDir = temp.resolve("cache");
        Path deployed = temp.resolve("deployed");

        Path deployedFabric = deployed.resolve("fabric");
        Path transformedFabric = cacheDir.resolve("transformed").resolve("fabric");
        Files.createDirectories(deployedFabric);
        Files.createDirectories(transformedFabric);
        Files.createFile(deployedFabric.resolve("a.jar"));
        Files.createFile(transformedFabric.resolve("b.jar"));

        System.clearProperty(SrgBase.ENABLED_PROPERTY);
        check("开关关闭时走部署区",
                SrgBase.roomDir(cacheDir, deployed, "fabric").equals(deployedFabric));

        System.setProperty(SrgBase.ENABLED_PROPERTY, "true");
        check("开关打开且产物存在时走产物目录",
                SrgBase.roomDir(cacheDir, deployed, "fabric").equals(transformedFabric));

        Path emptyTransformed = cacheDir.resolve("transformed").resolve("forge");
        Files.createDirectories(emptyTransformed);
        check("产物目录为空时退回部署区",
                SrgBase.roomDir(cacheDir, deployed, "forge")
                        .equals(deployed.resolve("forge")));

        System.clearProperty(SrgBase.ENABLED_PROPERTY);
    }

    /**
     * 输出结论并退出
     */
    private static void finish() {
        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }
}
