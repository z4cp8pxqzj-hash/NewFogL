package com.newfogl.loader.sandbox;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * SharedParentSelfTest - 共享父定义原版类的离线自检
 *
 * 文档依据：11 号文档 2.2 节（原版类只有一份）、2.4 节（转换权集中）
 *
 * 职责：
 *   · 用真实 srg jar 建一个共享父，验证它自己定义原版类
 *   · 验证原版类的 classLoader 就是共享父，而不是系统类加载器
 *   · 验证 JDK 类仍交给父加载器，共享父不越权
 *
 * 不负责：
 *   · 启动游戏
 *   · 环境加载器的隔离行为（由实机启动验证）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.sandbox.SharedParentSelfTest &lt;srg jar&gt;
 *
 * 说明：
 *   · 本自检的类路径里没有 net/minecraft，能加载出来就说明确实来自共享父
 *   · 只加载不初始化，避免触发静态块
 *   · 退出码 0 表示全部通过
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class SharedParentSelfTest {

    /** 抽取验证的两个原版类，一个入口一个常用类型 */
    private static final String[] VANILLA_CLASSES = {
            "net.minecraft.client.main.Main",
            "net.minecraft.world.entity.Entity",
            "net.minecraft.client.Minecraft"
    };

    private static int passed;
    private static int failed;

    private SharedParentSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.out.println("用法: SharedParentSelfTest <srg jar>");
            System.exit(1);
        }

        Path srgJar = Path.of(args[0]);
        check("srg jar 存在", Files.isRegularFile(srgJar));
        if (!Files.isRegularFile(srgJar)) {
            finish();
            return;
        }

        NewFogSharedClassLoader shared;
        try {
            shared = new NewFogSharedClassLoader("NewFogSharedClassLoader-Test",
                    new URL[]{srgJar.toUri().toURL()},
                    ClassLoader.getSystemClassLoader());
        } catch (Exception e) {
            System.out.println("[失败] 共享父创建失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        for (String name : VANILLA_CLASSES) {
            try {
                Class<?> type = Class.forName(name, false, shared);
                check(name + " 由共享父定义", type.getClassLoader() == shared);
            } catch (ClassNotFoundException e) {
                check(name + " 可加载（" + e.getMessage() + "）", false);
            } catch (Throwable t) {
                check(name + " 可加载（" + t + "）", false);
            }
        }

        // JDK 类必须仍由平台加载器提供，共享父不能自己定义
        try {
            Class<?> stringType = Class.forName("java.lang.String", false, shared);
            check("java.lang.String 未被共享父定义",
                    stringType.getClassLoader() != shared);
        } catch (ClassNotFoundException e) {
            check("java.lang.String 可加载", false);
        }

        // 非共享前缀的类不应由共享父定义
        try {
            Class.forName("it.unimi.dsi.fastutil.objects.Object2IntMap", false, shared);
            check("非共享类未被共享父定义", false);
        } catch (ClassNotFoundException e) {
            check("非共享类交给父加载器（共享父不越权）", true);
        }

        System.out.println("[统计] 共享父已定义 " + shared.getDefinedClasses().size()
                + " 个类: " + shared.getDefinedClasses());

        finish();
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
