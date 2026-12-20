package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * SandboxPlanWriter - 沙盒计划写入器（游戏进程侧读的计划）
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、3.2 节（类加载器职责）、
 *           03 号文档 12.0 节
 *
 * 职责：
 *   · 把"共享父 + 三兄弟房间"的类路径写成 newfog-sandbox.json
 *   · 共享层材料库按"官方补丁产物覆盖原 base"归一化：forge-client 在前，
 *     base 在后，再接上 Forge 房间的加载器库，保证签名闭包能解析到 Forge 类型
 *   · 用 SharedWhitelistResolver 算出 sharedWhitelist，落进计划
 *   · 每个房间写清：加载器名、类加载器名、私有库（安装产物）、模组 jar
 *
 * 不负责：
 *   · 类加载器本身（由游戏进程内的 GameBootstrap 创建）
 *   · 按白名单定义类（由 NewFogSharedClassLoader 执行）
 *   · 加载顺序与环组（由 LaunchPlanWriter 写进 newfog-rules.json）
 *
 * 被依赖：
 *   · LaunchStage - 拉起游戏前写入
 *
 * 与 newfog-rules.json 的分工：
 *   · rules 是给启动器看的（预检结果、加载顺序、短编号）
 *   · 本文件是给游戏进程看的（到底把哪些 jar 放进哪个房间、哪些类必须共享）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class SandboxPlanWriter {

    /** 计划文件名 */
    public static final String FILE_NAME = "newfog-sandbox.json";

    /** Forge 补丁产物在 libraries 下的根目录 */
    private static final String FORGE_ROOT = "net/minecraftforge/forge";

    /** 判定 Forge 补丁产物的文件名后缀 */
    private static final String FORGE_CLIENT_SUFFIX = "-client.jar";

    /**
     * 允许进共享层的加载器库路径前缀
     *
     * 只收 Forge / ModLauncher 自己的库；Mixin、ASM、日志、Gson 这些
     * 第三方库由系统类路径提供，进共享层会和已有版本各定义一份，
     * 直接打崩 Mixin 服务发现
     */
    private static final String[] SHARED_LIB_ROOTS = {
            "net/minecraftforge/",
            "net/neoforged/",
            "cpw/mods/",
            "com/electronwill/",
            "org/antlr/",
            "net/jodah/",
            "org/openjdk/nashorn/",
            "org/jline/",
            "net/minecrell/",
            "org/apache/maven/"
    };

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
     * @param cacheDir     缓存目录
     * @param gameVersion  游戏版本
     * @param librariesDir libraries 目录；游戏进程靠它找 intermediary 映射表
     * @param sharedLibs   共享父的类路径；空表示还没有共享层
     * @param rooms        房间列表
     * @param approvalPlan 审批单路径，可为空
     * @param logger       日志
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

            List<Room> kept = new ArrayList<>();
            if (rooms != null) {
                for (Room room : rooms) {
                    if (room != null && !room.isEmpty()) {
                        kept.add(room);
                    }
                }
            }

            // 共享层材料库：官方补丁产物在前，原 base 在后，再接 Forge 加载器库。
            // 不接 Forge 库的话，闭包走到 net.minecraftforge.* 就断了，
            // 运行期共享父也解析不到被补丁原版类引用的类型
            List<Path> shared = normalizeSharedLibs(cacheDir, librariesDir, sharedLibs, kept);
            SharedWhitelistResolver.Result whitelist = shared.isEmpty()
                    ? null : SharedWhitelistResolver.resolve(shared, logger);

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"gameVersion\": \"").append(esc(gameVersion)).append("\",\n");
            sb.append("  \"librariesDir\": \"")
                    .append(esc(librariesDir == null ? "" : slash(librariesDir)))
                    .append("\",\n");
            sb.append("  \"sharedLibs\": ").append(pathArray(shared)).append(",\n");
            sb.append("  \"sharedWhitelist\": ")
                    .append(stringArray(whitelist == null ? null : whitelist.classes))
                    .append(",\n");
            sb.append("  \"approvalPlan\": \"")
                    .append(esc(approvalPlan == null ? "" : slash(approvalPlan)))
                    .append("\",\n");
            sb.append("  \"rooms\": [\n");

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
            // 计划文件也要原子落盘：写一半被进程杀掉会让下次启动读到坏 JSON
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }

            logger.info(LogModule.Launcher,
                    "沙盒计划已写入: " + file.getFileName() + "（" + kept.size()
                            + " 个房间，共享层 " + shared.size() + " 个 jar，白名单 "
                            + (whitelist == null ? 0 : whitelist.classes.size()) + " 个类）");
            return file;

        } catch (IOException e) {
            logger.error(LogModule.Launcher, "沙盒计划写入失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 归一化共享层材料库
     *
     * 文档依据：11 号文档 2.6 节（共享层基线取 Forge 补丁结果）、
     *           3.1 节（补丁后的类进共享层）
     *
     * 顺序有意义：forge-client 在前，原 base 在后，先命中的 jar 优先；
     * Forge 加载器库放最后，它们只提供被补丁原版类引用的类型，
     * 不参与原版类本身的覆盖。
     *
     * @param librariesDir libraries 目录，可为空
     * @param sharedLibs   计划里的共享层，可为空
     * @param rooms        保留的房间列表
     * @return 去重后的材料库
     */
    private static List<Path> normalizeSharedLibs(Path cacheDir,
                                                  Path librariesDir,
                                                  List<Path> sharedLibs,
                                                  List<Room> rooms) {
        Set<Path> result = new LinkedHashSet<>();

        // 没有 Forge / NeoForge 房间时保持旧行为：共享层只含计划里的原 base，
        // 不掺入 Forge 补丁与 Forge 库（按房间自动判断，无需开关）
        if (!hasForgeRoom(rooms)) {
            if (sharedLibs != null) {
                for (Path lib : sharedLibs) {
                    if (usable(lib)) {
                        result.add(lib.toAbsolutePath().normalize());
                    }
                }
            }
            return new ArrayList<>(result);
        }

        // 预转换阶段合成好的"Forge 补丁覆盖 base"优先：审批与共享层必须
        // 用同一份字节，否则运行期哈希对不上
        Path composed = cacheDir == null ? null
                : cacheDir.resolve("transformed").resolve("base").resolve("client-srg-forge-at.jar");
        if (!usable(composed)) {
            composed = cacheDir == null ? null
                    : cacheDir.resolve("transformed").resolve("base")
                    .resolve("client-srg-forge.jar");
        }
        boolean useComposed = usable(composed);
        if (useComposed) {
            result.add(composed.toAbsolutePath().normalize());
        } else {
            Path forgeClient = findForgeClient(librariesDir);
            if (usable(forgeClient)) {
                result.add(forgeClient.toAbsolutePath().normalize());
            }
        }
        if (sharedLibs != null) {
            for (Path lib : sharedLibs) {
                if (!usable(lib)) {
                    continue;
                }
                if (useComposed && "client-srg-at.jar".equals(lib.getFileName().toString())) {
                    continue;
                }
                result.add(lib.toAbsolutePath().normalize());
            }
        }
        if (rooms != null) {
            for (Room room : rooms) {
                if (room == null || room.loader == null) {
                    continue;
                }
                String loader = room.loader.toLowerCase(Locale.ROOT);
                if (!"forge".equals(loader) && !"neoforge".equals(loader)) {
                    continue;
                }
                for (Path lib : room.libs) {
                    if (usable(lib) && underSharedRoots(lib)) {
                        result.add(lib.toAbsolutePath().normalize());
                    }
                }
            }
        }
        return new ArrayList<>(result);
    }

    /**
     * 计划里是否有 Forge / NeoForge 房间（决定是否掺入 Forge 补丁与库）
     *
     * @param rooms 房间列表，可为空
     * @return 有则 true
     */
    private static boolean hasForgeRoom(List<Room> rooms) {
        if (rooms == null) {
            return false;
        }
        for (Room room : rooms) {
            if (room == null || room.loader == null) {
                continue;
            }
            String loader = room.loader.toLowerCase(Locale.ROOT);
            if ("forge".equals(loader) || "neoforge".equals(loader)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 找 Forge 补丁产物
     *
     * @param librariesDir libraries 目录，可为空
     * @return forge-*-client.jar；找不到返回 null
     */
    private static Path findForgeClient(Path librariesDir) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve(FORGE_ROOT);
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 2)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(FORGE_CLIENT_SUFFIX))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 路径是否可用
     *
     * @param path 路径
     * @return 真实存在的普通文件返回 true
     */
    private static boolean usable(Path path) {
        return path != null && Files.isRegularFile(path);
    }

    /**
     * 是否属于允许进共享层的加载器库
     *
     * @param path jar 路径
     * @return 属于 Forge / ModLauncher 自己的库返回 true
     */
    private static boolean underSharedRoots(Path path) {
        String normalized = path.toAbsolutePath().normalize()
                .toString().replace('\\', '/');
        for (String root : SHARED_LIB_ROOTS) {
            if (normalized.contains("/" + root)) {
                return true;
            }
        }
        return false;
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
     * 字符串集合转 JSON 数组
     *
     * @param values 字符串集合，可为空
     * @return JSON 数组文本
     */
    private static String stringArray(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append("\"").append(esc(value)).append("\"");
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
                // M04-016 修复：其余 C0 控制字符统一转义为反斜杠 u 加 4 位十六进制
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
