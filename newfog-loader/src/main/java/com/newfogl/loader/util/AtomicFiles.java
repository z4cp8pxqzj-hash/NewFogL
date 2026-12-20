package com.newfogl.loader.util;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * AtomicFiles - 文件级原子写入工具
 *
 * M04-004 / M04-005 修复：启动计划 newfog-rules.json、缓存指纹、部署
 * 清单、mod.ini、分析报告、options.txt、版本 json、代理 jar 等写盘点
 * 此前直写目标文件，写盘中途进程被杀 / 断电 / 磁盘满会留下截断的
 * 半成品；而沙盒计划、审批单、AT 转换已各自实现"临时文件 + 原子
 * 替换"。此工具把同一模式沉淀为单份实现，供上述写盘点统一复用
 *（docs/12 B3：临时文件 → 校验/完成 → 原子替换）。
 *
 * @author NewFogL
 * @since 1.3.0
 */
public final class AtomicFiles {

    private AtomicFiles() {
    }

    /**
     * 原子写入文本
     *
     * @param target  目标文件
     * @param content 文本内容
     * @param charset 字符集
     * @throws IOException 写入失败（临时文件已尽力清理）
     */
    public static void writeString(Path target, CharSequence content, Charset charset)
            throws IOException {
        write(target, content.toString().getBytes(charset));
    }

    /**
     * 原子写入字节
     *
     * 同目录写临时文件 → ATOMIC_MOVE 替换目标；文件系统不支持原子
     * 移动时回退普通 REPLACE_EXISTING 移动。任何失败都会清理临时
     * 文件，目标要么是旧内容、要么是完整新内容
     *
     * @param target 目标文件
     * @param bytes  完整内容
     * @throws IOException 写入失败（临时文件已尽力清理）
     */
    public static void write(Path target, byte[] bytes) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName().toString()
                + ".newfogl-tmp-" + Long.toHexString(System.nanoTime()));
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                // 同目录理论上支持原子替换；文件系统不支持时退回普通移动
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // 临时文件清理失败不能掩盖主错误
            }
            throw e;
        }
    }
}
