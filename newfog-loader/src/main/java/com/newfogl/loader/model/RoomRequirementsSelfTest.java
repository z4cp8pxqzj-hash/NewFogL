package com.newfogl.loader.model;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * RoomRequirementsSelfTest - 房间能力要求的离线自检
 *
 * 文档依据：03 号文档 10.1 节（沙盒规划）、11 号文档 3.1 节
 *
 * 职责：
 *   · 验证外层 jar 与内嵌 jar 里的 mixin / coremod / 注解入口都能被识别
 *   · 重点覆盖 fabric-api 这类"配置全在内嵌模块里"的打包方式
 *
 * 不负责：
 *   · 判断我们是否具备这些能力（由 LoaderProfile 负责）
 *
 * 依赖：
 *   · RoomRequirements - 被测对象
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.model.RoomRequirementsSelfTest
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RoomRequirementsSelfTest {

    private static int passed;
    private static int failed;

    private RoomRequirementsSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("newfog-req-");
        try {
            check(temp, "外层 mixin 配置",
                    flatJar("x.mixins.json", "{}"), true, false, false);
            check(temp, "内嵌 jar 的 mixin 配置",
                    nestedJar("META-INF/jars/lib.jar", "y.mixins.json", "{}"),
                    true, false, false);
            check(temp, "内嵌清单声明 mixins",
                    nestedJar("META-INF/jars/lib.jar",
                            "fabric.mod.json", "{\"mixins\":[\"m.json\"]}"),
                    true, false, false);
            check(temp, "内嵌 jar 的 coremods.json",
                    nestedJar("META-INF/jarjar/lib.jar",
                            "META-INF/coremods.json", "{}"),
                    false, true, false);
            check(temp, "内嵌 jar 的 Forge 清单",
                    nestedJar("META-INF/jarjar/lib.jar",
                            "META-INF/mods.toml", "modLoader=\"javafml\""),
                    false, false, true);
            check(temp, "普通 jar",
                    flatJar("a/B.class", "x"), false, false, false);
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 用一个 jar 建房间并核对要求
     *
     * @param temp     临时根目录
     * @param label    用例名
     * @param jarBytes jar 字节
     * @param mixin    期望需要 mixin
     * @param coremod  期望需要 coremod
     * @param annot    期望需要注解入口
     * @throws IOException 写文件失败
     */
    private static void check(Path temp, String label, byte[] jarBytes,
                              boolean mixin, boolean coremod, boolean annot)
            throws IOException {
        Path room = temp.resolve("room-" + passed + "-" + failed);
        Files.createDirectories(room);
        Files.write(room.resolve("test.jar"), jarBytes);
        RoomRequirements needs = RoomRequirements.scan(room);
        boolean ok = needs.mixin == mixin
                && needs.coremod == coremod
                && needs.annotationEntry == annot;
        if (ok) {
            passed++;
            System.out.println("[通过] " + label);
        } else {
            failed++;
            System.out.println("[失败] " + label + " → " + needs);
        }
    }

    /**
     * 直接写一个平坦 jar
     *
     * @param pairs 条目名、内容交替
     * @return jar 字节
     * @throws IOException 写入失败
     */
    private static byte[] flatJar(String... pairs) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buffer)) {
            writeEntries(out, pairs);
        }
        return buffer.toByteArray();
    }

    /**
     * 写一个只含单个内嵌 jar 的外层 jar
     *
     * @param outerPath  内嵌 jar 在外层的路径
     * @param innerPairs 内嵌 jar 的条目名、内容交替
     * @return 外层 jar 字节
     * @throws IOException 写入失败
     */
    private static byte[] nestedJar(String outerPath, String... innerPairs)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buffer)) {
            out.putNextEntry(new ZipEntry(outerPath));
            out.write(flatJar(innerPairs));
            out.closeEntry();
        }
        return buffer.toByteArray();
    }

    /**
     * 按名字、内容交替写条目
     *
     * @param out   zip 输出
     * @param pairs 条目名、内容交替
     * @throws IOException 写入失败
     */
    private static void writeEntries(ZipOutputStream out, String... pairs)
            throws IOException {
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.putNextEntry(new ZipEntry(pairs[i]));
            out.write(pairs[i + 1].getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响结论
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }
}
