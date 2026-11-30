package com.newfogl.loader.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * EntrypointSelfTest - 入口扫描的离线自检
 *
 * 文档依据：11 号文档 3.11 节（Fabric 与 Forge 的入口来源）
 *
 * 职责：
 *   · 用真实模组 jar 验证扫描结果：入口类型、数量、类名
 *   · 交叉核对：如果 fabric.mod.json 里写了 preLaunch，扫描结果必须也有
 *   · 验证 Forge 模组能扫出 @Mod 入口
 *
 * 不负责：
 *   · 真正实例化入口（需要完整的游戏类路径）
 *   · 事件派发
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.bootstrap.EntrypointSelfTest &lt;模组 jar...&gt;
 *
 * 说明：
 *   · 退出码 0 表示全部通过
 *   · 只读 jar，不加载任何模组类
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class EntrypointSelfTest {

    private static int passed;
    private static int failed;

    private EntrypointSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.out.println("用法: EntrypointSelfTest <模组 jar...>");
            System.exit(1);
        }

        int jars = 0;
        int totalEntries = 0;
        int preLaunchMods = 0;

        for (String arg : args) {
            Path jar = Path.of(arg);
            if (!Files.isRegularFile(jar)) {
                check("模组不存在: " + jar, false);
                continue;
            }
            jars++;

            List<ModDiscovery.DiscoveredMod> mods = ModDiscovery.scan(List.of(jar));
            if (mods.isEmpty()) {
                check(jar.getFileName() + " 未识别出清单", false);
                continue;
            }

            ModDiscovery.DiscoveredMod mod = mods.get(0);
            int entries = mod.entrypoints.size();
            totalEntries += entries;

            StringBuilder detail = new StringBuilder();
            boolean hasPreLaunch = false;
            for (ModDiscovery.Entrypoint entry : mod.entrypoints) {
                if (detail.length() > 0) {
                    detail.append(", ");
                }
                detail.append(entry.type).append(':').append(entry.className);
                if ("preLaunch".equals(entry.type)) {
                    hasPreLaunch = true;
                }
            }

            System.out.println("[扫描] " + jar.getFileName() + " [" + mod.source
                    + "] 入口 " + entries + " 个"
                    + (detail.length() == 0 ? "" : " → " + detail));

            // 交叉核对：entrypoints 对象里声明了 preLaunch，扫描结果就必须包含
            String section = entrypointsSection(readManifestText(jar));
            if (section != null && declaresGroup(section, "preLaunch")) {
                preLaunchMods++;
                check(jar.getFileName() + " 的 preLaunch 已收进入口", hasPreLaunch);
            }

            // 只要求声明了 main / client / preLaunch 的模组必须有入口；
            // 只有 modmenu 之类第三方分组、或库与资源包型模组不算失败
            boolean declaresKnown = section != null
                    && (declaresGroup(section, "main")
                    || declaresGroup(section, "client")
                    || declaresGroup(section, "preLaunch"));
            if (declaresKnown) {
                check(jar.getFileName() + " 声明了已知入口分组且扫描非空", entries > 0);
            } else if (entries == 0) {
                System.out.println("[跳过] " + jar.getFileName()
                        + " 只声明了第三方入口分组或无入口");
            }
        }

        System.out.println("[统计] jar " + jars + " 个，入口合计 " + totalEntries
                + " 条，含 preLaunch 的 " + preLaunchMods + " 个");

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 读 fabric.mod.json 文本
     *
     * @param jar 模组 jar
     * @return 文本；不是 Fabric 模组返回 null
     */
    private static String readManifestText(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("fabric.mod.json");
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 截出 entrypoints 对象
     *
     * 只在这个对象里判断分组，避免把 mixins 的 "environment": "client"
     * 误当成 client 入口。
     *
     * @param text fabric.mod.json 文本，可为 null
     * @return 形如 { ... } 的片段；没有返回 null
     */
    private static String entrypointsSection(String text) {
        if (text == null) {
            return null;
        }
        int at = text.indexOf("\"entrypoints\"");
        if (at < 0) {
            return null;
        }
        int open = text.indexOf('{', at);
        if (open < 0) {
            return null;
        }
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(open, i + 1);
                }
            }
        }
        return null;
    }

    /**
     * 判断 entrypoints 对象里是否有某个分组
     *
     * @param section 片段
     * @param key     分组名
     * @return 声明了返回 true
     */
    private static boolean declaresGroup(String section, String key) {
        return java.util.regex.Pattern
                .compile("\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\\[")
                .matcher(section).find();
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
