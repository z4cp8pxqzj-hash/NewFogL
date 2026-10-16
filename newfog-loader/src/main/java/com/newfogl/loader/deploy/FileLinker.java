package com.newfogl.loader.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * FileLinker - 文件链接/复制工具
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.4 节
 *
 * 职责：
 *   · 把源文件放到目标位置
 *   · 优先硬链接，失败降级复制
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
 * 被依赖：
 *   · ModDeployer - 部署 mods 时调用
 */
public class FileLinker {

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

            // 2. 目标已存在 → 删除（硬链接要求目标不存在）
            if (Files.exists(target)) {
                Files.delete(target);
            }

            // 3. 尝试硬链接
            try {
                Files.createLink(target, source);
                return LinkResult.HARD_LINK;
            } catch (IOException | UnsupportedOperationException e) {
                // 跨盘符、非 NTFS、权限不足 → 降级
            }

            // 4. 降级复制
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            return LinkResult.COPIED;

        } catch (IOException e) {
            return LinkResult.FAILED;
        }
    }
}