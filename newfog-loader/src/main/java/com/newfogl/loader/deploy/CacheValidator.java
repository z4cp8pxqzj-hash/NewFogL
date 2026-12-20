package com.newfogl.loader.deploy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * CacheValidator - 缓存校验器
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.2 节
 *
 * 职责：
 *   · 读取上次生成的指纹文件
 *   · 与本次指纹比对
 *   · 返回"是否一致"的判定结果
 *
 * 不负责：
 *   · 生成指纹（由 FingerprintGenerator 负责）
 *   · 部署（由 ModDeployer 负责）
 *
 * 缓存文件：{cacheDir}/newfog-fingerprint.sha256
 *
 * 被依赖：
 *   · ModDeployer - 决定是否跳过部署
 */
public class CacheValidator {

    private static final String FINGERPRINT_FILE = "newfog-fingerprint.sha256";

    /**
     * 判定结果
     */
    public enum Verdict {
        /** 缓存不存在 → 需要全量部署 */
        NO_CACHE,
        /** 指纹一致 → 可跳过部署 */
        MATCH,
        /** 指纹不一致 → 需要重新部署 */
        MISMATCH
    }

    /**
     * 比对指纹
     *
     * @param cacheDir        缓存目录
     * @param currentFingerprint 本次指纹
     * @return 判定结果
     */
    public static Verdict validate(Path cacheDir, String currentFingerprint) {
        if (cacheDir == null || currentFingerprint == null) {
            return Verdict.NO_CACHE;
        }

        Path fingerprintPath = cacheDir.resolve(FINGERPRINT_FILE);
        if (!Files.exists(fingerprintPath)) {
            return Verdict.NO_CACHE;
        }

        try {
            String cached = Files.readString(fingerprintPath, StandardCharsets.UTF_8).trim();
            if (cached.equals(currentFingerprint)) {
                return Verdict.MATCH;
            }
            return Verdict.MISMATCH;
        } catch (IOException e) {
            // 读取失败，视作无缓存
            return Verdict.NO_CACHE;
        }
    }

    /**
     * 写入指纹文件
     *
     * @param cacheDir   缓存目录
     * @param fingerprint 指纹字符串
     */
    public static void writeFingerprint(Path cacheDir, String fingerprint) {
        if (cacheDir == null || fingerprint == null) {
            return;
        }

        try {
            if (!Files.exists(cacheDir)) {
                Files.createDirectories(cacheDir);
            }
            Path fingerprintPath = cacheDir.resolve(FINGERPRINT_FILE);
            // M04-005：指纹封存改原子写——半截指纹会按无缓存处理走全量
            // 部署（安全方向但丢性能），原子写保证要么旧指纹要么新指纹
            com.newfogl.loader.util.AtomicFiles.writeString(fingerprintPath, fingerprint,
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 写入失败不影响主流程
        }
    }
}