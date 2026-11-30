package com.newfogl.loader.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * SrgBase - SRG 运行时基座的定位
 *
 * 文档依据：11 号文档 3.5 节（可选预转换）、3.8 节（命名空间统一）
 *
 * 职责：
 *   · 判断是否启用 SRG 基座（系统属性 newfogl.srgbase）
 *   · 定位基座组成：预转换后的 srg jar + Forge 的 extra jar
 *   · 决定房间从部署区读 jar 还是从预转换产物目录读
 *
 * 不负责：
 *   · 生成预转换产物（由 PreTransformStage 负责）
 *   · 拼接命令行与拉起进程（由 GameProcessLauncher 负责）
 *
 * 被依赖：
 *   · LaunchStage        - 选基座、选房间目录
 *   · GameProcessLauncher - 用基座替换原版 client jar
 *   · SrgBaseSelfTest    - 离线验证定位逻辑
 *
 * 为什么基座不止一个 jar：
 *   · 1.20.1 的 client-*-srg.jar 只有类（7436），不含资源
 *   · 资源在 client-*-extra.jar（13517 条目），两者缺一不可
 *   · 原版 client jar 必须完全不上类路径，否则同名类会按顺序抢定义
 *
 * 默认关闭：
 *   · 文档 3.5 节要求先走 RUNTIME_TRANSFORM，预转换路径作为后续选项
 *   · 打开方式：-Dnewfogl.srgbase=true，且必须已有预转换产物
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class SrgBase {

    /** 打开 SRG 基座的系统属性 */
    public static final String ENABLED_PROPERTY = "newfogl.srgbase";

    /** 预转换产物目录名 */
    private static final String TRANSFORMED_DIR = "transformed";

    /** 基座子目录与文件名，与 PreTransformStage 的约定一致 */
    private static final String BASE_DIR = "base";
    private static final String BASE_JAR = "client-srg-at.jar";

    private SrgBase() {
    }

    /**
     * 是否启用 SRG 基座
     *
     * @return 系统属性为 true 时返回 true
     */
    public static boolean enabled() {
        return Boolean.getBoolean(ENABLED_PROPERTY);
    }

    /**
     * 基座组成
     */
    public static final class Base {
        /** 应用过访问转换的 srg jar */
        public final Path srgJar;
        /** Forge 的 extra jar（资源） */
        public final Path extraJar;

        Base(Path srgJar, Path extraJar) {
            this.srgJar = srgJar;
            this.extraJar = extraJar;
        }

        /**
         * 由共享父定义的 jar（原版类来源）
         *
         * @return 只含 srg jar
         */
        public List<Path> parentJars() {
            return List.of(srgJar);
        }

        /**
         * 替代原版 client jar 上类路径的 jar
         *
         * extra jar 只有资源，不含 net.minecraft 类，放在系统类路径上
         * 既能让资源加载器找到 assets，也不会抢原版类的定义权。
         *
         * @return 只含 extra jar
         */
        public List<Path> classpathJars() {
            return List.of(extraJar);
        }
    }

    /**
     * 定位基座
     *
     * @param cacheDir     实例缓存目录
     * @param librariesDir libraries 根目录
     * @return 基座；缺少任一项返回 null
     */
    public static Base find(Path cacheDir, Path librariesDir) {
        Path srgJar = cacheDir.resolve(TRANSFORMED_DIR).resolve(BASE_DIR).resolve(BASE_JAR);
        if (!Files.isRegularFile(srgJar)) {
            return null;
        }

        Path extraJar = findExtraJar(librariesDir);
        if (extraJar == null) {
            return null;
        }

        return new Base(srgJar, extraJar);
    }

    /**
     * 在 libraries 下找 Forge 的 extra jar
     *
     * @param librariesDir libraries 根目录
     * @return jar 路径；找不到返回 null
     */
    private static Path findExtraJar(Path librariesDir) {
        if (librariesDir == null) {
            return null;
        }
        Path root = librariesDir.resolve("net").resolve("minecraft").resolve("client");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> stream = Files.walk(root, 3)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith("-extra.jar"))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 取某个房间实际要加载的 jar 目录
     *
     * 启用基座时优先用预转换产物；产物目录不存在或为空时退回部署区，
     * 保证"打了开关但没产物"不会把房间变成空的。
     *
     * @param cacheDir        实例缓存目录
     * @param deployedModsDir 部署区根目录
     * @param roomKey         房间键
     * @return jar 目录
     */
    public static Path roomDir(Path cacheDir, Path deployedModsDir, String roomKey) {
        Path deployed = deployedModsDir.resolve(roomKey);
        if (!enabled()) {
            return deployed;
        }
        Path transformed = cacheDir.resolve(TRANSFORMED_DIR).resolve(roomKey);
        if (hasJar(transformed)) {
            return transformed;
        }
        return deployed;
    }

    /**
     * 判断目录里有没有 jar
     *
     * @param dir 目录
     * @return 至少一个 jar 时返回 true
     */
    private static boolean hasJar(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.anyMatch(p -> p.getFileName().toString()
                    .toLowerCase(Locale.ROOT).endsWith(".jar"));
        } catch (IOException e) {
            return false;
        }
    }
}
