package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * SandboxPlanWriter - 沙盒计划写入器（游戏进程侧读的计划）
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 12.0 节
 *
 * 职责：
 *   · 把"共享父 + 三兄弟房间"的类路径写成 newfog-sandbox.json
 *   · 每个房间写清：加载器名、类加载器名、私有库（安装产物）、模组 jar
 *   · 输出到 {cacheDir}/newfog-sandbox.json，由游戏进程的 GameBootstrap 读取
 *
 * 不负责：
 *   · 类加载器本身（由游戏进程内的 GameBootstrap 创建）
 *   · 加载顺序与环组（由 LaunchPlanWriter 写进 newfog-rules.json）
 *
 * 被依赖：
 *   · LaunchStage - 拉起游戏前写入
 *
 * 与 newfog-rules.json 的分工：
 *   · rules 是给启动器看的（预检结果、加载顺序、短编号）
 *   · 本文件是给游戏进程看的（到底把哪些 jar 放进哪个房间）
 */
public final class SandboxPlanWriter {

    /** 计划文件名 */
    public static final String FILE_NAME = "newfog-sandbox.json";

    private SandboxPlanWriter() {
    }

    /**
     * 一个房间的类路径计划
     */
    public static final class Room {
        /** 加载器键：forge / neoforge / fabric / newfog */
        public final String loader;
        /** 类加载器名，与 SandboxPlanner 命名一致，便于日志对照 */
        public final String classLoaderName;
        /** 加载器私有库（安装产物里的 libraries） */
        public final List<Path> libs;
        /** 模组 jar（部署区里属于这个房间的） */
        public final List<Path> mods;
        /** 该房间需要的映射种类：none / intermediary / mojang_srg */
        public final String remap;
        /**
         * 该房间是否由宿主自己负责
         *
         * 走官方 Fabric 宿主时 fabric 房间归宿主，代理看到这个标记必须跳过，
         * 不能靠"房间键是 fabric"的隐式判断，否则以后加房间容易重复初始化
         */
        public final boolean hostOwned;

        public Room(String loader, String classLoaderName,
                    List<Path> libs, List<Path> mods) {
            this(loader, classLoaderName, libs, mods, "none", false);
        }

        public Room(String loader, String classLoaderName,
                    List<Path> libs, List<Path> mods, String remap) {
            this(loader, classLoaderName, libs, mods, remap, false);
        }

        public Room(String loader, String classLoaderName,
                    List<Path> libs, List<Path> mods, String remap,
                    boolean hostOwned) {
            this.loader = loader;
            this.classLoaderName = classLoaderName;
            this.libs = libs == null ? List.of() : List.copyOf(libs);
            this.mods = mods == null ? List.of() : List.copyOf(mods);
            this.remap = remap == null ? "none" : remap;
            this.hostOwned = hostOwned;
        }

        /**
         * 房间是否为空
         *
         * @return 既没有库也没有模组时返回 true
         */
        public boolean isEmpty() {
            return libs.isEmpty() && mods.isEmpty();
        }
    }

    /**
     * 写入沙盒计划
     *
     * @param cacheDir    缓存目录
     * @param gameVersion 游戏版本
     * @param librariesDir libraries 目录；游戏进程靠它找 intermediary 映射表
     * @param sharedLibs  共享父的类路径；第一阶段为空，原版由系统类路径提供
     * @param rooms       房间列表
     * @param logger      日志
     * @return 计划文件路径；写入失败返回 null
     */
    public static Path write(Path cacheDir,
                             String gameVersion,
                             Path librariesDir,
                             List<Path> sharedLibs,
                             List<Room> rooms,
                             Path approvalPlan,
                             NewFogLogger logger) {
        if (cacheDir == null) {
            return null;
        }

        try {
            Files.createDirectories(cacheDir);

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"gameVersion\": \"").append(esc(gameVersion)).append("\",\n");
            sb.append("  \"librariesDir\": \"")
                    .append(esc(librariesDir == null ? "" : slash(librariesDir)))
                    .append("\",\n");
            sb.append("  \"sharedLibs\": ").append(pathArray(sharedLibs)).append(",\n");
            sb.append("  \"approvalPlan\": \"")
                    .append(esc(approvalPlan == null ? "" : slash(approvalPlan)))
                    .append("\",\n");
            sb.append("  \"rooms\": [\n");

            List<Room> kept = new ArrayList<>();
            if (rooms != null) {
                for (Room room : rooms) {
                    if (room != null && !room.isEmpty()) {
                        kept.add(room);
                    }
                }
            }

            for (int i = 0; i < kept.size(); i++) {
                Room room = kept.get(i);
                sb.append("    {\n");
                sb.append("      \"loader\": \"").append(esc(room.loader)).append("\",\n");
                sb.append("      \"classLoaderName\": \"")
                        .append(esc(room.classLoaderName)).append("\",\n");
                sb.append("      \"remap\": \"").append(esc(room.remap)).append("\",\n");
                sb.append("      \"hostOwned\": ").append(room.hostOwned).append(",\n");
                sb.append("      \"libs\": ").append(pathArray(room.libs)).append(",\n");
                sb.append("      \"mods\": ").append(pathArray(room.mods)).append("\n");
                sb.append("    }");
                if (i < kept.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }

            sb.append("  ]\n");
            sb.append("}\n");

            Path file = cacheDir.resolve(FILE_NAME);
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);

            logger.info(LogModule.Launcher,
                    "沙盒计划已写入: " + file.getFileName() + "（" + kept.size() + " 个房间）");
            return file;

        } catch (IOException e) {
            logger.error(LogModule.Launcher, "沙盒计划写入失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 路径列表转 JSON 数组
     *
     * 统一转成正斜杠，避免 JSON 里出现大量反斜杠转义；
     * Windows 上 Java 的类路径与 URL 都接受正斜杠绝对路径。
     *
     * @param paths 路径列表
     * @return JSON 数组文本
     */
    private static String pathArray(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("\"").append(esc(slash(paths.get(i)))).append("\"");
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * 绝对路径转正斜杠文本
     *
     * @param path 路径
     * @return 正斜杠形式的绝对路径
     */
    private static String slash(Path path) {
        if (path == null) {
            return "";
        }
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    /**
     * JSON 字符串转义
     *
     * @param s 原始文本
     * @return 可安全放进 JSON 字符串的文本
     */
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
