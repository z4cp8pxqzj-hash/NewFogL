package com.newfogl.loader.bootstrap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * LoadOrderRecorder - 动态加载顺序记录器
 *
 * 文档依据：03 号文档 8.1 节（加载顺序）、11 号文档 3.1 节（房间）
 *
 * 【重要】这个类运行在游戏进程侧，不在加载器侧。
 *   · 加载器侧只算"打算怎么加载"（newfog-analysis.json，静态）
 *   · 本类记录"实际怎么加载"：每个模组初始化的真实顺序、耗时、结果
 *
 * 职责：
 *   · 按初始化发生的先后记录条目
 *   · 统计成功、失败、跳过（未声明入口）三类数量
 *   · 把记录写成 newfog-loadorder.json，并打一行摘要到 stdout
 *
 * 不负责：
 *   · 入口调用本身（由 ModDiscovery 负责）
 *   · 依赖排序（由加载器侧 TopologicalSorter 负责）
 *
 * 被依赖：
 *   · ModDiscovery - 每个模组初始化前后调用 record
 *   · GameBootstrap - 全部房间初始化完成后调用 write
 *
 * 说明：
 *   · 只有沙盒路径会产出本文件；Fabric 宿主路径下模组由 Knot 加载，
 *     真实顺序来自 Fabric 自己的日志
 */
public final class LoadOrderRecorder {

    /** 报告文件名，与沙盒计划放在同一目录 */
    public static final String FILE_NAME = "newfog-loadorder.json";

    private static final String PREFIX = "[NewFog] ";

    /** 一条动态记录 */
    public static final class Entry {

        /** 序号，从 1 开始 */
        public final int index;
        /** 所属房间（类加载器名） */
        public final String room;
        /** 模组 id，识别不出时用 jar 名 */
        public final String modId;
        /** 版本，可为空 */
        public final String version;
        /** jar 文件名 */
        public final String jar;
        /** 结果：ok / no-entry / failed */
        public final String result;
        /** 失败原因，成功时为空 */
        public final String detail;
        /** 耗时（毫秒） */
        public final long millis;

        Entry(int index, String room, String modId, String version,
              String jar, String result, String detail, long millis) {
            this.index = index;
            this.room = room;
            this.modId = modId;
            this.version = version;
            this.jar = jar;
            this.result = result;
            this.detail = detail;
            this.millis = millis;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    /**
     * 记录一个模组的初始化
     *
     * @param room    房间名
     * @param modId   模组 id
     * @param version 版本
     * @param jar     jar 文件名
     * @param result  结果：ok / no-entry / failed
     * @param detail  失败原因，成功传 null
     * @param millis  耗时（毫秒）
     */
    public synchronized void record(String room, String modId, String version,
                                    String jar, String result, String detail,
                                    long millis) {
        entries.add(new Entry(entries.size() + 1, room,
                modId == null || modId.isEmpty() ? jar : modId,
                version == null ? "" : version,
                jar == null ? "" : jar,
                result == null ? "unknown" : result,
                detail == null ? "" : detail,
                millis));
    }

    /**
     * 打一行摘要到 stdout
     *
     * 启动器会把它当成普通日志转发，用户不必去翻 json
     */
    public synchronized void printSummary() {
        int ok = 0;
        int skipped = 0;
        int failed = 0;
        for (Entry entry : entries) {
            if ("ok".equals(entry.result)) {
                ok++;
            } else if ("no-entry".equals(entry.result)) {
                skipped++;
            } else {
                failed++;
            }
        }

        System.out.println(PREFIX + "动态分析·顺序 " + entries.size()
                + " 个（成功 " + ok + " / 跳过 " + skipped + " / 失败 " + failed + "）");

        StringBuilder chain = new StringBuilder();
        int shown = 0;
        for (Entry entry : entries) {
            if (shown >= 12) {
                chain.append(" → …");
                break;
            }
            if (chain.length() > 0) {
                chain.append(" → ");
            }
            chain.append(entry.modId);
            shown++;
        }
        if (chain.length() > 0) {
            System.out.println(PREFIX + "动态分析·实际顺序: " + chain);
        }
        System.out.flush();
    }

    /**
     * 写动态报告
     *
     * @param file 目标文件；null 时只打摘要不落盘
     */
    public synchronized void write(Path file) {
        printSummary();
        if (file == null) {
            return;
        }

        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"total\": ").append(entries.size()).append(",\n");
            sb.append("  \"entries\": [\n");

            for (int i = 0; i < entries.size(); i++) {
                Entry entry = entries.get(i);
                sb.append("    {");
                sb.append("\"index\": ").append(entry.index).append(", ");
                sb.append("\"room\": \"").append(esc(entry.room)).append("\", ");
                sb.append("\"modId\": \"").append(esc(entry.modId)).append("\", ");
                sb.append("\"version\": \"").append(esc(entry.version)).append("\", ");
                sb.append("\"jar\": \"").append(esc(entry.jar)).append("\", ");
                sb.append("\"result\": \"").append(esc(entry.result)).append("\", ");
                sb.append("\"millis\": ").append(entry.millis).append(", ");
                sb.append("\"detail\": \"").append(esc(entry.detail)).append("\"");
                sb.append("}");
                if (i < entries.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }

            sb.append("  ]\n");
            sb.append("}\n");

            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            System.out.println(PREFIX + "动态分析报告已写入: " + file.getFileName());
            System.out.flush();

        } catch (IOException | RuntimeException e) {
            System.out.println(PREFIX + "动态分析报告写入失败: " + e.getMessage());
            System.out.flush();
        }
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:   sb.append(c);
            }
        }
        return sb.toString();
    }
}
