package com.newfogl.loader.bootstrap.mapping;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * IntermediaryToOfficialSelfTest - Fabric → 官方 + SRG 转换链的自检
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、B6 阶段（统一运行时命名空间）
 *
 * 职责：
 *   · 抽样校验"intermediary → 官方类名 + SRG 成员名"这条链
 *   · 回查对象是 Forge 的 srg jar（官方类名 + SRG 成员名）
 *   · 打印规模与命中率，把"链断了但不报错"变成可核对的数字
 *
 * 不负责：
 *   · 改写模组字节码（后续的部署期转换器负责）
 *   · 启动游戏
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialSelfTest \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;srg jar&gt;
 *
 * 说明：
 *   · 抽样用固定种子，结果可复现
 *   · 退出码 0 表示全部通过，1 表示有失败项
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class IntermediaryToOfficialSelfTest {

    /** 抽样条数 */
    private static final int SAMPLE_SIZE = 200;
    /** 命中率下限 */
    private static final double MIN_HIT = 0.95;
    /** 固定随机种子 */
    private static final long SAMPLE_SEED = 42L;

    private static int passed;
    private static int failed;

    private IntermediaryToOfficialSelfTest() {
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            System.out.println("用法: IntermediaryToOfficialSelfTest "
                    + "<intermediary jar> <libraries 目录> <srg jar>");
            System.exit(1);
        }

        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);

        IntermediaryToOfficialMappings chain;
        try {
            long startedAt = System.nanoTime();
            chain = IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;
            System.out.println("[规模] intermediary → 官方：类 " + chain.classCount()
                    + " / 字段 " + chain.fieldCount()
                    + " / 方法 " + chain.methodCount()
                    + "，耗时 " + millis + " ms");
        } catch (IOException | RuntimeException e) {
            System.out.println("[失败] 映射链加载失败: " + e.getMessage());
            System.exit(1);
            return;
        }

        try (ZipFile zip = new ZipFile(srgJar.toFile())) {
            checkClasses(chain, zip);
            checkMethods(chain, zip);
            checkFields(chain, zip);
        } catch (IOException e) {
            System.out.println("[失败] 读取 srg jar 失败: " + e.getMessage());
            failed++;
        }

        System.out.println(failed == 0
                ? "[结果] 通过（" + passed + " 项）"
                : "[结果] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------
    // 三类抽样
    // ------------------------------------------------------------------

    /**
     * 抽查类映射：intermediary 类名 → 官方类名，并确认 srg jar 里有这个类
     *
     * @param chain 转换链
     * @param zip   srg jar
     */
    private static void checkClasses(IntermediaryToOfficialMappings chain, ZipFile zip) {
        Random random = new Random(SAMPLE_SEED);
        List<String> keys = new ArrayList<>(chain.classEntries().keySet());
        int size = Math.min(SAMPLE_SIZE, keys.size());
        int hit = 0;
        List<String> misses = new ArrayList<>();

        for (int i = 0; i < size; i++) {
            String from = keys.get(random.nextInt(keys.size()));
            String to = chain.mapClass(from);
            if (to != null && zip.getEntry(to + ".class") != null) {
                hit++;
            } else {
                addMiss(misses, from + " → " + to);
            }
        }

        report("类", hit, size, misses);
    }

    /**
     * 抽查方法映射
     *
     * @param chain 转换链
     * @param zip   srg jar
     */
    private static void checkMethods(IntermediaryToOfficialMappings chain, ZipFile zip) {
        sampleMembers(chain.methodEntries(), true, chain, zip);
    }

    /**
     * 抽查字段映射
     *
     * @param chain 转换链
     * @param zip   srg jar
     */
    private static void checkFields(IntermediaryToOfficialMappings chain, ZipFile zip) {
        sampleMembers(chain.fieldEntries(), false, chain, zip);
    }

    /**
     * 成员抽样的公共实现
     *
     * @param entries  对照表，键形如 owner.name:desc
     * @param isMethod true 校验方法，false 校验字段
     * @param chain    转换链
     * @param zip      srg jar
     */
    private static void sampleMembers(Map<String, String> entries,
                                      boolean isMethod,
                                      IntermediaryToOfficialMappings chain,
                                      ZipFile zip) {
        Random random = new Random(SAMPLE_SEED + (isMethod ? 1 : 2));
        List<String> keys = new ArrayList<>(entries.keySet());
        int size = Math.min(SAMPLE_SIZE, keys.size());
        int hit = 0;
        List<String> misses = new ArrayList<>();

        for (int i = 0; i < size; i++) {
            String key = keys.get(random.nextInt(keys.size()));
            int colon = key.lastIndexOf(':');
            int dot = key.lastIndexOf('.', colon);
            if (colon < 0 || dot < 0) {
                continue;
            }
            String owner = key.substring(0, dot);
            String name = key.substring(dot + 1, colon);
            String desc = key.substring(colon + 1);

            String officialClass = chain.mapClass(owner);
            String srgName = isMethod
                    ? chain.mapMethod(owner, name, desc)
                    : chain.mapField(owner, name, desc);
            String officialDesc = chain.officialDescOfIntermediary(desc);

            if (officialClass == null || srgName == null) {
                addMiss(misses, key + " → " + officialClass + "." + srgName);
                continue;
            }

            SrgMappingsSelfTest.Members members = readMembersOf(zip, officialClass);
            if (members == null) {
                addMiss(misses, key + " → 读不了 " + officialClass);
                continue;
            }
            Set<String> table = isMethod ? members.methods : members.fields;
            if (table.contains(srgName + ":" + officialDesc)) {
                hit++;
            } else {
                addMiss(misses, owner + "." + name
                        + " → " + officialClass + "." + srgName + " " + officialDesc);
            }
        }

        report(isMethod ? "方法" : "字段", hit, size, misses);
    }

    /**
     * 从 srg jar 读一个类的成员表
     *
     * @param zip           srg jar
     * @param officialClass 官方内部名
     * @return 成员表；类不存在返回 null
     */
    private static SrgMappingsSelfTest.Members readMembersOf(ZipFile zip,
                                                             String officialClass) {
        ZipEntry entry = zip.getEntry(officialClass + ".class");
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return SrgMappingsSelfTest.readMembers(in.readAllBytes());
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 输出
    // ------------------------------------------------------------------

    /**
     * 输出一项抽样结果
     *
     * @param label  类 / 方法 / 字段
     * @param hit    命中条数
     * @param total  抽样条数
     * @param misses 未命中示例
     */
    private static void report(String label, int hit, int total, List<String> misses) {
        double rate = total == 0 ? 0.0 : (double) hit / total;
        check(String.format(Locale.ROOT, "[抽样] %s %d/%d 命中（%.1f%%）",
                label, hit, total, rate * 100), rate >= MIN_HIT);

        if (!misses.isEmpty()) {
            System.out.println("[抽样] " + label + " 未命中示例（最多 5 条）:");
            for (int i = 0; i < Math.min(5, misses.size()); i++) {
                System.out.println("        " + misses.get(i));
            }
        }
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
