package com.newfogl.loader.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * AgentJarWriter - 生成带 Premain 的代理 jar
 *
 * 文档依据：11 号文档 3.1 节（共享层与环境层）、03 号文档 12.3 节（启动路径接管）
 *
 * 职责：
 *   · 把 newfog-loader.jar 复制成 newfog-agent.jar，并在 MANIFEST 里加 Premain-Class
 *   · 输出到 {cacheDir}/newfog-agent.jar，源 jar 更新时自动重建
 *
 * 不负责：
 *   · 代理里的挂载逻辑（由 bootstrap\HostAgent 负责）
 *   · 启动命令组装（由 LaunchStage 负责）
 *
 * 被依赖：
 *   · LaunchStage - 走官方宿主路径时，挂载 Forge / NeoForge 房间之前调用
 *
 * 为什么要复制而不是直接用原 jar：
 *   · -javaagent 只认 MANIFEST 里的 Premain-Class，直接改原 jar 会污染启动器侧的 jar
 *   · 复制一份只多几百 KB，且可以按修改时间缓存，不必每次重写
 *
 * 为什么要剔除 net/fabricmc/**：
 *   · 代理 jar 会进入游戏进程的系统类路径，而宿主是官方 Fabric 加载器
 *   · 我们自己写的 Fabric API 替身一旦进去，会遮蔽真实的 fabric-loader API，
 *     把 Fabric 模组的入口全部搞坏
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class AgentJarWriter {

    /** 代理 jar 的文件名 */
    public static final String FILE_NAME = "newfog-agent.jar";

    /** 代理入口类，必须与 HostAgent 的全名一致 */
    private static final String PREMAIN_CLASS = "com.newfogl.loader.bootstrap.HostAgent";

    /** 不属于宿主进程、且会遮蔽真实 API 的包 */
    private static final String STUB_PREFIX = "net/fabricmc/";

    private AgentJarWriter() {
    }

    /**
     * 确保代理 jar 存在且是最新的
     *
     * @param cacheDir 缓存目录，代理 jar 写在这里
     * @return 代理 jar 路径；找不到加载器 jar 或写入失败时返回 null
     */
    public static Path ensure(Path cacheDir) {
        if (cacheDir == null) {
            return null;
        }

        Path source = findLoaderJar();
        if (source == null) {
            return null;
        }

        Path target = cacheDir.resolve(FILE_NAME);
        try {
            if (Files.isRegularFile(target)
                    && Files.getLastModifiedTime(target)
                    .compareTo(Files.getLastModifiedTime(source)) >= 0
                    // M04-006 修复：mtime 命中后校验 jar 可用性——上次写到
                    // 一半的半截 zip 的 mtime 已被推进到不早于源 jar，旧实现
                    // 会直接复用，-javaagent 加载到损坏 jar、额外房间挂载失败
                    && isAgentJarUsable(target)) {
                return target;
            }
            Files.createDirectories(cacheDir);
            rewrite(source, target);
            return target;
        } catch (IOException | RuntimeException e) {
            System.err.println("[NewFog] 生成代理 jar 失败: " + e.getMessage());
            return null;
        }
    }

    /**
     * 代理 jar 是否可用：zip 能打开，且 MANIFEST 含 Premain-Class
     *
     * M04-006：mtime 缓存复用前的完整性校验，半截 jar 一律重建
     *
     * @param target 代理 jar
     * @return 可用返回 true
     */
    private static boolean isAgentJarUsable(Path target) {
        try (ZipFile zip = new ZipFile(target.toFile())) {
            ZipEntry manifest = zip.getEntry("META-INF/MANIFEST.MF");
            if (manifest == null) {
                return false;
            }
            try (InputStream in = zip.getInputStream(manifest)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return text.contains("Premain-Class: " + PREMAIN_CLASS);
            }
        } catch (IOException | RuntimeException e) {
            // zip 打不开 = 半截 jar，按不可用处理走重建
            return false;
        }
    }

    /**
     * 在当前进程的类路径里找 newfog-loader.jar
     *
     * @return jar 路径；找不到返回 null
     */
    private static Path findLoaderJar() {
        String classpath = System.getProperty("java.class.path", "");
        for (String entry : classpath.split(java.io.File.pathSeparator)) {
            if (!entry.endsWith("newfog-loader.jar")) {
                continue;
            }
            Path path = Path.of(entry);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }

    /**
     * 复制 jar 并替换 MANIFEST
     *
     * @param source 原始加载器 jar
     * @param target 目标代理 jar
     * @throws IOException 读写失败
     */
    private static void rewrite(Path source, Path target) throws IOException {
        // M04-005/006 修复：先写同目录临时文件再原子替换——直接写目标会在
        // 中途失败时留下半截 zip，而 mtime 已被推进，下次 ensure 的 mtime
        // 缓存会把半截当"最新"复用。临时文件在失败时清理
        Path temporary = target.resolveSibling(target.getFileName().toString()
                + ".newfogl-tmp-" + Long.toHexString(System.nanoTime()));
        try {
            try (ZipFile zip = new ZipFile(source.toFile());
                 ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(temporary))) {

                // 原清单要保留：Main-Class 之类的属性丢了，jar 就不能再当可执行 jar 用
                String originalManifest = readManifest(zip);

                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.equalsIgnoreCase("META-INF/MANIFEST.MF")
                            || name.startsWith(STUB_PREFIX)) {
                        continue;
                    }

                    ZipEntry copy = new ZipEntry(name);
                    copy.setTime(entry.getTime());
                    out.putNextEntry(copy);
                    if (!entry.isDirectory()) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            in.transferTo(out);
                        }
                    }
                    out.closeEntry();
                }

                out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                out.write(manifest(originalManifest).getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }

            // 流正常关闭后（zip 目录结构完整）再原子替换目标
            try {
                Files.move(temporary, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
                Files.move(temporary, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // 临时文件清理失败不能掩盖主错误
            }
            throw e;
        }

        if (!Files.isRegularFile(target)) {
            throw new FileSystemException("代理 jar 未生成: " + target);
        }
    }

    /**
     * 读原 jar 的清单
     *
     * @param zip 源 jar
     * @return 清单文本；没有清单返回空串
     * @throws IOException 读取失败
     */
    private static String readManifest(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return "";
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 代理 jar 的清单：保留原属性，追加 Premain / Agent 两项
     *
     * @param original 原清单文本，可为空
     * @return MANIFEST 文本
     */
    private static String manifest(String original) {
        StringBuilder sb = new StringBuilder();
        if (!original.isEmpty()) {
            // 统一成 CRLF 并去掉结尾空行，避免和追加属性之间多出空行
            sb.append(original.replace("\r\n", "\n").replace("\n", "\r\n").stripTrailing())
                    .append("\r\n");
        }
        sb.append("Premain-Class: ").append(PREMAIN_CLASS).append("\r\n");
        sb.append("Agent-Class: ").append(PREMAIN_CLASS).append("\r\n");
        sb.append("Can-Redefine-Classes: false\r\n");
        sb.append("Can-Retransform-Classes: false\r\n");
        sb.append("\r\n");
        return sb.toString();
    }
}
