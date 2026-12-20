package com.newfogl.loader.bootstrap.mapping;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RuntimeMappingFile - 生成官方 fabric-loader 用的 intermediary→SRG 映射文件
 *
 * 文档依据：官方 fabric-loader 的 MappingConfiguration（读 mappings/mappings.tiny 或
 *           -Dfabric.mappingPath 指向的同格式文件）
 *
 * 职责：
 *   · 把 NewFog 已有的两张表（intermediary→混淆、混淆→官方+SRG）拼成 tiny v2 文件
 *   · 源命名空间 intermediary，目标命名空间 srg（类名用官方名，成员名用 SRG 名）
 *
 * 不负责：
 *   · 模组字节码重映射（部署期已完成，产物落盘就是 SRG）
 *   · 运行期翻译（官方 MappingResolver 只服务模组主动查询）
 *
 * 为什么需要：
 *   · 我们的运行时命名空间是 SRG，而模组代码里的常量与反射字符串按 intermediary 写
 *   · 没有这张表时官方会打印 "Mappings not present!"，
 *     MappingResolver 查任何名字都得不到结果
 *
 * tiny v2 结构（Tab 分隔）：
 *   tiny	2	0	intermediary	srg
 *   c	<intermediary 类名>	<srg 类名>
 *   	f	<intermediary 描述符>	<名字>	<srg 描述符>	<SRG 名字>
 *   	m	<intermediary 描述符>	<名字>	<srg 描述符>	<SRG 名字>
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RuntimeMappingFile {

    /** 文件名；同一实例固定一份，输入指纹一致时复用 */
    public static final String FILE_NAME = "fabric-runtime-mappings.tiny";

    /** M05-002：输入指纹 sidecar，内容为两张表条目计数的组合 */
    public static final String FINGERPRINT_SUFFIX = ".fingerprint";

    private static final String HEADER = "tiny\t2\t0\tintermediary\tsrg";

    private RuntimeMappingFile() {
    }

    /**
     * 输入指纹：intermediary 三张视图 + SRG 七个计数的组合
     *
     * M05-002 修复：计划目录跨版本/跨映射包复用时，旧产物靠"文件存在
     * 即复用"会带着过期映射进运行期。这里以表条目计数组合作指纹——
     * 两个不同输入让全部计数恰好相等的概率实际为零，且 O(1) 无需
     * 全表哈希
     *
     * @param intermediary intermediary 表
     * @param srg          官方名 + SRG 表
     * @return 指纹串
     */
    private static String inputFingerprint(IntermediaryMappings intermediary,
                                            MojangSrgMappings srg) {
        return "v1,"
                + intermediary.classEntries().size() + ','
                + intermediary.fieldEntries().size() + ','
                + intermediary.methodEntries().size() + ','
                + srg.classCount() + ','
                + srg.fieldCount() + ','
                + srg.methodCount() + ','
                + srg.tsrgFieldCount() + ','
                + srg.tsrgMethodCount() + ','
                + srg.joinAttempts() + ','
                + srg.joinMatches();
    }

    /**
     * 缺文件或输入指纹不一致时（重新）生成
     *
     * @param intermediary intermediary 表
     * @param srg          官方名 + SRG 表
     * @param dir          输出目录
     * @return 映射文件路径
     * @throws IOException 写入失败
     */
    public static Path writeIfMissing(IntermediaryMappings intermediary,
                                      MojangSrgMappings srg,
                                      Path dir) throws IOException {
        Path target = dir.resolve(FILE_NAME);
        Path marker = dir.resolve(FILE_NAME + FINGERPRINT_SUFFIX);
        String expected = inputFingerprint(intermediary, srg);
        if (Files.isRegularFile(target) && Files.size(target) > 0) {
            String recorded = null;
            try {
                recorded = Files.readString(marker, StandardCharsets.UTF_8);
            } catch (IOException noMarker) {
                // 指纹文件缺失/读失败：按旧版产物处理，走重生成
            }
            if (expected.equals(recorded)) {
                return target;
            }
            if (recorded == null || recorded.isEmpty()) {
                System.out.println("[NewFog] 运行期映射缺少输入指纹（旧版产物），"
                        + "重新生成: " + target.getFileName());
            } else {
                System.out.println("[NewFog] 运行期映射输入已变化，"
                        + "重新生成: " + target.getFileName());
            }
            Files.deleteIfExists(target);
            Files.deleteIfExists(marker);
        }

        long startedAt = System.nanoTime();
        Map<String, List<String>> members = new LinkedHashMap<>();
        int fields = collectFields(intermediary, srg, members);
        int methods = collectMethods(intermediary, srg, members);
        int classes = 0;

        try (BufferedWriter writer = Files.newBufferedWriter(target,
                StandardCharsets.UTF_8)) {
            writer.write(HEADER);
            writer.newLine();
            for (Map.Entry<String, String> entry : intermediary.classEntries().entrySet()) {
                String intClass = entry.getKey();
                String srgClass = srgClassOf(entry.getValue(), srg, intClass);
                writer.write("c\t" + intClass + '\t' + srgClass);
                writer.newLine();
                classes++;
                List<String> lines = members.get(intClass);
                if (lines == null) {
                    continue;
                }
                for (String line : lines) {
                    writer.write('\t');
                    writer.write(line);
                    writer.newLine();
                }
            }
        }

        long millis = (System.nanoTime() - startedAt) / 1_000_000L;
        System.out.println("[NewFog] 运行期映射已生成: 类 " + classes
                + " / 字段 " + fields + " / 方法 " + methods
                + "，耗时 " + millis + " ms（" + target.getFileName() + "）");

        // M05-002：指纹随产物落盘，下次启动据此判断是否可复用
        Files.writeString(marker, expected, StandardCharsets.UTF_8);
        return target;
    }

    /**
     * 收集字段行
     *
     * @return 成功映射的条数
     */
    private static int collectFields(IntermediaryMappings intermediary,
                                     MojangSrgMappings srg,
                                     Map<String, List<String>> members) {
        int mapped = 0;
        for (Map.Entry<String, String> entry : intermediary.fieldEntries().entrySet()) {
            String key = entry.getKey();
            int dot = key.lastIndexOf('.');
            int colon = key.indexOf(':', dot + 1);
            if (dot < 0 || colon < 0) {
                continue;
            }
            String intOwner = key.substring(0, dot);
            String intName = key.substring(dot + 1, colon);
            String intDesc = key.substring(colon + 1);

            String obfOwner = intermediary.classToObf(intOwner);
            if (obfOwner == null) {
                obfOwner = intOwner;
            }
            String srgName = srg.srgFieldOfObf(obfOwner, entry.getValue());
            if (srgName == null) {
                continue;
            }
            String srgDesc = officialDesc(intermediary, srg, intDesc);
            if (srgDesc == null) {
                continue;
            }
            addMember(members, intOwner,
                    "f\t" + intDesc + '\t' + intName + '\t' + srgDesc + '\t' + srgName);
            mapped++;
        }
        return mapped;
    }

    /**
     * 收集方法行
     *
     * @return 成功映射的条数
     */
    private static int collectMethods(IntermediaryMappings intermediary,
                                      MojangSrgMappings srg,
                                      Map<String, List<String>> members) {
        int mapped = 0;
        for (Map.Entry<String, String> entry : intermediary.methodEntries().entrySet()) {
            String key = entry.getKey();
            int dot = key.lastIndexOf('.');
            int colon = key.indexOf(':', dot + 1);
            if (dot < 0 || colon < 0) {
                continue;
            }
            String intOwner = key.substring(0, dot);
            String intName = key.substring(dot + 1, colon);
            String intDesc = key.substring(colon + 1);

            String obfOwner = intermediary.classToObf(intOwner);
            if (obfOwner == null) {
                obfOwner = intOwner;
            }
            String obfDesc = intermediary.descToObf(intDesc);
            String srgName = srg.srgMethodOfObf(obfOwner, entry.getValue(), obfDesc);
            if (srgName == null) {
                continue;
            }
            String srgDesc = srg.officialDescOfObf(obfDesc);
            if (srgDesc == null) {
                continue;
            }
            addMember(members, intOwner,
                    "m\t" + intDesc + '\t' + intName + '\t' + srgDesc + '\t' + srgName);
            mapped++;
        }
        return mapped;
    }

    private static void addMember(Map<String, List<String>> members, String owner,
                                  String line) {
        members.computeIfAbsent(owner, key -> new java.util.ArrayList<>()).add(line);
    }

    /**
     * SRG 空间的类名：官方名；查不到时退回 intermediary 名（原版未改名类）
     */
    private static String srgClassOf(String obfClass, MojangSrgMappings srg,
                                     String fallback) {
        String official = srg.officialClassOfObf(obfClass);
        return official == null ? fallback : official;
    }

    /**
     * intermediary 描述符 → SRG 描述符（类名换成官方名）
     */
    private static String officialDesc(IntermediaryMappings intermediary,
                                       MojangSrgMappings srg, String intDesc) {
        return srg.officialDescOfObf(intermediary.descToObf(intDesc));
    }
}
