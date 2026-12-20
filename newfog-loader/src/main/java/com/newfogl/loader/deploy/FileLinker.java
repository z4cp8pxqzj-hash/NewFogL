package com.newfogl.loader.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * FileLinker - 文件链接/复制工具
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.4 节、07 号文档 4.3 节（原子替换）
 *
 * 职责：
 *   · 把源文件放到目标位置
 *   · 优先硬链接，失败降级复制
 *   · 降级复制先写临时文件，SHA-256 校验通过后再原子替换
 *   · 提供"源与目标是否同一卷"判断，供调用方统计跨卷降级
 *
 * 不负责：
 *   · 文件命名规则（由调用方决定）
 *   · 部署决策（由 ModDeployer 负责）
 *
 * 通用设计：
 *   · 本类不掺 mods 特化逻辑
 *   · mod 部署、加载器安装器部署、JRE 释放都用同一套逻辑
 *   （加载器安装器和 JRE 的部署由启动器侧处理）
 *
 * 硬链接失败的情况：
 *   · 跨盘符
 *   · 非 NTFS 文件系统（FAT32、exFAT）
 *   · 权限不足
 *   · 目标已存在（先删除再建）
 *
 * 为什么复制要绕临时文件：
 *   · 直接写目标时若中途断电 / 磁盘满，会留下半个 jar，
 *     下次启动把它当完整模组加载，属于数据损坏
 *   · 先写同目录临时文件，校验通过再原子改名，
 *     目标要么是旧文件，要么是完整新文件
 *
 * 被依赖：
 *   · ModDeployer - 部署 mods 时调用
 */
public class FileLinker {

    /** 复制缓冲区大小：64 KB，兼顾机械盘顺序读与内存占用 */
    private static final int BUFFER_SIZE = 64 * 1024;

    /**
     * 链接结果
     */
    public enum LinkResult {
        /** 硬链接成功 */
        HARD_LINK,
        /** 硬链接失败，降级复制 */
        COPIED,
        /** 完全失败 */
        FAILED
    }

    /**
     * 判断源文件与目标位置是否在同一文件存储卷
     *
     * 文档依据：03 号文档 9.4 节
     *
     * @param source 源文件（必须存在）
     * @param target 目标文件或目标目录；文件不存在时比较其父目录
     * @return 同一卷或无法判定返回 true
     *
     * 注意事项：
     *   · 无法判定时返回 true：宁可少报跨卷，也不误报
     *   · 本方法只做判断，不创建目录、不写文件
     */
    public static boolean isSameStore(Path source, Path target) {
        if (source == null || target == null || !Files.exists(source)) {
            return true;
        }
        Path probe = target;
        try {
            if (!Files.exists(probe)) {
                Path parent = probe.getParent();
                if (parent == null || !Files.exists(parent)) {
                    return true;
                }
                probe = parent;
            }
            return Files.getFileStore(source).equals(Files.getFileStore(probe));
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * 把 source 放到 target 位置
     *
     * @param source 源文件
     * @param target 目标文件
     * @return 结果（硬链接/复制/失败）
     */
    public static LinkResult linkOrCopy(Path source, Path target) {
        if (source == null || target == null) {
            return LinkResult.FAILED;
        }
        if (!Files.exists(source)) {
            return LinkResult.FAILED;
        }

        try {
            // 1. 确保目标目录存在
            Path parent = target.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }

            // 2. M04-003 修复：旧目标让位而非删除——旧实现"先 delete 再建链"，
            // 链接与降级复制都失败时（AccessDenied / 磁盘满叠加）旧部署 jar
            // 已不可恢复，部署区该模组位置为空。让位副本保持到新目标成功
            // 落地，链接与复制全失败时滚回，恢复上一轮部署现场
            Path retired = null;
            if (Files.exists(target)) {
                retired = target.resolveSibling(target.getFileName().toString()
                        + ".retired-" + Long.toHexString(System.nanoTime()));
                Files.move(target, retired);
            }

            // 3. 尝试硬链接
            try {
                Files.createLink(target, source);
                if (retired != null) {
                    Files.deleteIfExists(retired);
                }
                return LinkResult.HARD_LINK;
            } catch (IOException | UnsupportedOperationException e) {
                // 跨盘符、非 NTFS、权限不足 → 降级
            }

            // 4. 降级复制：临时文件 → 校验 → 原子替换
            LinkResult copied = copyAtomically(source, target);
            if (retired != null) {
                if (copied == LinkResult.FAILED) {
                    try {
                        Files.move(retired, target);
                    } catch (IOException rollbackFailed) {
                        // 回滚也失败属磁盘级故障，保持 FAILED 返回，
                        // 让位路径留在日志外层由部署计数暴露
                    }
                } else {
                    Files.deleteIfExists(retired);
                }
            }
            return copied;

        } catch (IOException e) {
            return LinkResult.FAILED;
        }
    }

    /**
     * 复制到临时文件，校验后原子替换目标
     *
     * @param source 源文件
     * @param target 目标文件
     * @return 成功返回 COPIED，否则 FAILED
     */
    private static LinkResult copyAtomically(Path source, Path target) {
        Path temporary = null;
        try {
            temporary = target.resolveSibling(target.getFileName().toString()
                    + ".newfogl-tmp-" + Long.toHexString(System.nanoTime()));

            // 复制的同时算"读到的源内容"哈希
            String copiedHash = copyAndHash(source, temporary);
            // 再算一次落盘内容的哈希：两者不一致说明写入不完整
            String landedHash = sha256(temporary);
            if (!copiedHash.equals(landedHash)) {
                Files.deleteIfExists(temporary);
                return LinkResult.FAILED;
            }

            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // 同一目录理论上支持原子替换；文件系统不支持时退回普通移动
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return LinkResult.COPIED;

        } catch (IOException e) {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // 临时文件清理失败不能掩盖主错误
                }
            }
            return LinkResult.FAILED;
        }
    }

    /**
     * 复制文件并返回复制过程中读到的内容哈希
     *
     * @param source 源文件
     * @param target 临时文件
     * @return SHA-256 十六进制串
     * @throws IOException 读写失败
     */
    private static String copyAndHash(Path source, Path target) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream in = Files.newInputStream(source);
             OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        return hex(digest.digest());
    }

    /**
     * 计算文件 SHA-256
     *
     * @param file 文件
     * @return 十六进制串
     * @throws IOException 读取失败
     */
    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return hex(digest.digest());
    }

    /**
     * 取得 SHA-256 摘要器
     *
     * @return 摘要器
     *
     * 说明：JDK 必须自带 SHA-256；缺失属于运行环境损坏（L4）
     */
    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256 实现", e);
        }
    }

    /**
     * 字节数组转小写十六进制
     *
     * @param bytes 字节
     * @return 十六进制串
     */
    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
