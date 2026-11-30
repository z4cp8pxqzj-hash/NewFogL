package com.newfogl.loader.bootstrap.mapping;

import com.newfogl.loader.bootstrap.ModDiscovery;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SrgMappingsSelfTest - SRG 映射表的自检
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、B5 阶段（Forge 兼容层）
 *
 * 职责：
 *   · 打印映射表规模与拼接覆盖率，让"静默丢映射"变成可核对的数字
 *   · 随机抽样若干条映射，回查混淆 jar 里成员是否真实存在
 *   · 用真实模组 jar 验证 @Mod 注解扫描能不能命中入口
 *
 * 不负责：
 *   · 启动游戏
 *   · 改写字节码（只读校验）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.bootstrap.mapping.SrgMappingsSelfTest \
 *        &lt;libraries目录&gt; [混淆jar] [模组jar...]
 *
 * 说明：
 *   · 项目没有单元测试框架，这里用最小 main 做回归
 *   · 退出码 0 表示全部通过，1 表示有失败项
 *   · 抽样用固定种子，结果可复现
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class SrgMappingsSelfTest {

    /** 抽样条数 */
    private static final int SAMPLE_SIZE = 200;
    /** 拼接覆盖率下限 */
    private static final double MIN_JOIN_COVERAGE = 0.90;
    /** 抽样命中率下限 */
    private static final double MIN_SAMPLE_HIT = 0.95;
    /** 抽样随机种子，固定以保证可复现 */
    private static final long SAMPLE_SEED = 42L;

    private static int passed;
    private static int failed;

    private SrgMappingsSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.out.println("用法: SrgMappingsSelfTest <libraries目录> [混淆jar] [模组jar...]");
            System.exit(1);
        }

        Path librariesDir = Path.of(args[0]);
        Path obfJar = args.length > 1 && !args[1].isEmpty() ? Path.of(args[1]) : null;
        Path[] modJars = new Path[Math.max(0, args.length - 2)];
        for (int i = 0; i < modJars.length; i++) {
            modJars[i] = Path.of(args[i + 2]);
        }

        long startedAt = System.nanoTime();
        MojangSrgMappings maps;
        try {
            maps = MojangSrgMappings.load(librariesDir);
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 映射表加载失败: " + e.getMessage());
            System.exit(1);
            return;
        }
        long millis = (System.nanoTime() - startedAt) / 1_000_000L;

        System.out.println("[规模] 类 " + maps.classCount()
                + " / 字段 " + maps.fieldCount() + "（tsrg " + maps.tsrgFieldCount() + "）"
                + " / 方法 " + maps.methodCount() + "（tsrg " + maps.tsrgMethodCount() + "）"
                + "，耗时 " + millis + " ms");

        check(String.format(Locale.ROOT, "[覆盖率] 拼接 %d 行，成功 %d，覆盖 %.1f%%",
                        maps.joinAttempts(), maps.joinMatches(),
                        maps.joinCoverage() * 100),
                maps.joinCoverage() >= MIN_JOIN_COVERAGE);

        if (obfJar != null) {
            checkSample(maps, obfJar);
        } else {
            System.out.println("[跳过] 没有给混淆 jar，抽样校验跳过");
        }

        for (Path jar : modJars) {
            checkAnnotations(jar);
        }

        System.out.println(failed == 0
                ? "[结果] 通过（" + passed + " 项）"
                : "[结果] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------
    // 抽样校验
    // ------------------------------------------------------------------

    /**
     * 随机抽样，回查混淆 jar
     *
     * @param maps   映射表
     * @param obfJar 混淆 jar
     */
    private static void checkSample(MojangSrgMappings maps, Path obfJar) {
        if (!Files.isRegularFile(obfJar)) {
            check("[抽样] 混淆 jar 不存在: " + obfJar, false);
            return;
        }

        Random random = new Random(SAMPLE_SEED);
        int methodHit = 0;
        int methodTotal = 0;
        int fieldHit = 0;
        int fieldTotal = 0;
        List<String> misses = new ArrayList<>();

        try (ZipFile zip = new ZipFile(obfJar.toFile())) {
            int[] methodStat = sample(maps.methodEntries(), maps.classEntries(),
                    true, random, zip, misses);
            methodTotal = methodStat[1];
            methodHit = methodStat[0];

            int[] fieldStat = sample(maps.fieldEntries(), maps.classEntries(),
                    false, random, zip, misses);
            fieldTotal = fieldStat[1];
            fieldHit = fieldStat[0];
        } catch (IOException e) {
            check("[抽样] 读取混淆 jar 失败: " + e.getMessage(), false);
            return;
        }

        if (methodTotal > 0) {
            double rate = (double) methodHit / methodTotal;
            check(String.format(Locale.ROOT, "[抽样] 方法 %d/%d 命中（%.1f%%）",
                    methodHit, methodTotal, rate * 100), rate >= MIN_SAMPLE_HIT);
        }
        if (fieldTotal > 0) {
            double rate = (double) fieldHit / fieldTotal;
            check(String.format(Locale.ROOT, "[抽样] 字段 %d/%d 命中（%.1f%%）",
                    fieldHit, fieldTotal, rate * 100), rate >= MIN_SAMPLE_HIT);
        }

        if (!misses.isEmpty()) {
            System.out.println("[抽样] 未命中示例（最多 5 条）:");
            for (int i = 0; i < Math.min(5, misses.size()); i++) {
                System.out.println("        " + misses.get(i));
            }
        }
    }

    /**
     * 对一张映射表抽样，回查混淆 jar 里的成员
     *
     * @param entries  对照表
     * @param classMap 官方类 → 混淆类
     * @param isMethod true 校验方法，false 校验字段
     * @param random   随机源
     * @param zip      混淆 jar
     * @param misses   未命中记录的输出列表
     * @return 两元数组：{命中条数, 实际校验条数}
     */
    private static int[] sample(Map<String, String> entries,
                                Map<String, String> classMap,
                                boolean isMethod,
                                Random random, ZipFile zip, List<String> misses) {
        List<String> keys = new ArrayList<>(entries.keySet());
        if (keys.isEmpty()) {
            return new int[]{0, 0};
        }

        int size = Math.min(SAMPLE_SIZE, keys.size());
        int hit = 0;
        int checked = 0;

        for (int i = 0; i < size; i++) {
            String key = keys.get(random.nextInt(keys.size()));
            String obfName = entries.get(key);

            int colon = key.lastIndexOf(':');
            int dot = key.lastIndexOf('.', colon);
            if (colon < 0 || dot < 0) {
                continue;
            }
            String owner = key.substring(0, dot);
            String srg = key.substring(dot + 1, colon);
            String desc = key.substring(colon + 1);

            String obfClass = classMap.get(owner);
            if (obfClass == null) {
                checked++;
                addMiss(misses, key + " → 找不到混淆类 " + owner);
                continue;
            }

            String obfDesc = MojangSrgMappings.descToObf(desc, classMap);
            Members members = readMembersOf(zip, obfClass);
            checked++;

            if (members == null) {
                addMiss(misses, key + " → 读不了混淆类 " + obfClass);
                continue;
            }

            Set<String> table = isMethod ? members.methods : members.fields;
            if (table.contains(obfName + ":" + obfDesc)) {
                hit++;
            } else {
                addMiss(misses, owner + "." + srg + " → " + obfClass
                        + "." + obfName + " " + obfDesc);
            }
        }

        return new int[]{hit, checked};
    }

    /**
     * 记录一条未命中
     *
     * @param misses 输出列表
     * @param detail 描述
     */
    private static void addMiss(List<String> misses, String detail) {
        if (misses.size() < 20) {
            misses.add(detail);
        }
    }

    /**
     * 从混淆 jar 读一个类的成员表
     *
     * @param zip      混淆 jar
     * @param obfClass 混淆类内部名
     * @return 成员表；类不存在或格式不认识时返回 null
     */
    private static Members readMembersOf(ZipFile zip, String obfClass) {
        ZipEntry entry = zip.getEntry(obfClass + ".class");
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return readMembers(in.readAllBytes());
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 注解扫描校验
    // ------------------------------------------------------------------

    /**
     * 用真实模组 jar 验证 @Mod 扫描
     *
     * @param jar 模组 jar
     */
    private static void checkAnnotations(Path jar) {
        if (!Files.isRegularFile(jar)) {
            check("[注解] 模组不存在: " + jar, false);
            return;
        }

        List<ModDiscovery.DiscoveredMod> mods =
                ModDiscovery.scan(List.of(jar));
        if (mods.isEmpty()) {
            check("[注解] " + jar.getFileName() + " 未识别出模组清单", false);
            return;
        }

        int modEntries = 0;
        StringBuilder detail = new StringBuilder();
        for (ModDiscovery.DiscoveredMod mod : mods) {
            for (ModDiscovery.Entrypoint entry : mod.entrypoints) {
                if ("mod".equals(entry.type)) {
                    modEntries++;
                    if (detail.length() < 160) {
                        detail.append(detail.length() == 0 ? "" : ", ")
                                .append(entry.className);
                    }
                }
            }
        }

        check("[注解] " + jar.getFileName() + " 发现 " + mods.size()
                + " 个模组，@Mod 入口 " + modEntries + " 个"
                + (detail.length() == 0 ? "" : "（" + detail + "）"),
                modEntries > 0);
    }

    // ------------------------------------------------------------------
    // 断言与辅助
    // ------------------------------------------------------------------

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

    /**
     * 解析 class 文件里的字段与方法名
     *
     * 同包内可见：IntermediaryToOfficialSelfTest 复用它回查 srg jar
     */
    static final class Members {
        final Set<String> fields = new HashSet<>();
        final Set<String> methods = new HashSet<>();
    }

    /**
     * 读一个 class 文件的成员表
     *
     * @param bytes class 字节
     * @return 成员表；格式不认识返回 null
     */
    static Members readMembers(byte[] bytes) {
        if (bytes == null || bytes.length < 10) {
            return null;
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != 0xCAFEBABE) {
                return null;
            }
            in.readUnsignedShort();
            in.readUnsignedShort();

            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            int index = 1;
            while (index < count) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1:
                        utf8[index] = in.readUTF();
                        break;
                    case 3:
                    case 4:
                        skip(in, 4);
                        break;
                    case 5:
                    case 6:
                        skip(in, 8);
                        index += 2;
                        continue;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        skip(in, 2);
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        skip(in, 4);
                        break;
                    case 15:
                        skip(in, 3);
                        break;
                    default:
                        return null;
                }
                index++;
            }

            in.readUnsignedShort();
            in.readUnsignedShort();
            in.readUnsignedShort();

            int interfaces = in.readUnsignedShort();
            skip(in, interfaces * 2L);

            Members members = new Members();
            readMemberTable(in, utf8, members.fields);
            readMemberTable(in, utf8, members.methods);
            return members;

        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * 读字段或方法表
     *
     * @param in    输入流
     * @param utf8  常量池
     * @param into  输出集合
     * @throws IOException 读取失败
     */
    private static void readMemberTable(DataInputStream in, String[] utf8,
                                        Set<String> into) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            in.readUnsignedShort();
            int nameIndex = in.readUnsignedShort();
            int descIndex = in.readUnsignedShort();
            into.add(text(utf8, nameIndex) + ":" + text(utf8, descIndex));

            int attributes = in.readUnsignedShort();
            for (int j = 0; j < attributes; j++) {
                in.readUnsignedShort();
                skip(in, in.readInt());
            }
        }
    }

    /**
     * 取 Utf8 文本
     *
     * @param utf8  常量池
     * @param index 下标
     * @return 文本
     */
    private static String text(String[] utf8, int index) {
        if (index <= 0 || index >= utf8.length || utf8[index] == null) {
            return "";
        }
        return utf8[index];
    }

    /**
     * 跳过若干字节
     *
     * @param in     输入流
     * @param length 字节数
     * @throws IOException 读取失败
     */
    private static void skip(DataInputStream in, long length) throws IOException {
        long remaining = length;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                throw new IOException("跳过的字节数不足");
            }
            remaining -= skipped;
        }
    }
}
