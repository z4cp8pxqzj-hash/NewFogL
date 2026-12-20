package com.newfogl.loader.deploy;

import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * FingerprintGenerator - 指纹生成器
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.1 节
 *
 * 职责：
 *   · 对每个 jar 计算 SHA-256，写入 ModDescriptor.fileHash
 *   · 按短编号排序，拼接所有条目
 *   · 对拼接串再算一次 SHA-256，作为整份清单的总指纹
 *
 * 不负责：
 *   · 指纹比对（由 CacheValidator 负责）
 *   · 文件重命名/部署（由 ModDeployer 负责）
 *
 * 被依赖：
 *   · CacheValidator - 比对本次指纹与上次缓存
 *   · ModDeployer - 决定是否需要重新部署
 */
public class FingerprintGenerator {

    /**
     * 生成整份 mod 清单的总指纹
     *
     * 副作用：为每个 ModDescriptor 计算并写入 fileHash
     *
     * M04-015 修复口径：jar 读取失败不再记空串（空串会让缺失 / 损坏
     * jar 与"无哈希"混淆，两次启动互相命中缓存），按部署失败上抛；
     * version 为 null 时以显式标记 unknown 入指纹，不再拼字面量 "null"。
     *
     * @param mods 所有已解析的模组
     * @return 总指纹（十六进制字符串）
     */
    public static String generate(List<ModDescriptor> mods) {
        // 1. 计算每个 jar 的 SHA-256
        for (ModDescriptor mod : mods) {
            if (mod.getFileHash() == null || mod.getFileHash().isEmpty()) {
                String hash = hashJar(mod.getJarPath());
                mod.setFileHash(hash);
            }
        }

        // 2. 按短编号排序（保证顺序稳定）
        List<ModDescriptor> sorted = new ArrayList<>(mods);
        sorted.sort(Comparator.comparing(
                m -> m.getShortId() == null ? "" : m.getShortId()));

        // 3. 拼接所有条目
        StringBuilder sb = new StringBuilder();
        for (ModDescriptor mod : sorted) {
            sb.append(mod.getShortId()).append(":")
              .append(mod.getVersion() == null ? "unknown" : mod.getVersion()).append(":")
              .append(mod.getFileHash()).append(";");
        }

        // 4. 对拼接串再算一次 SHA-256
        return sha256(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * 计算 jar 文件的 SHA-256
     *
     * M04-015：读取失败按部署失败上抛，不吞不降级。源 jar 读不出
     * （被移动 / 占用 / 损坏）属模组侧/环境问题，走 DeployStage 的
     * RuntimeException 分支 → 退出码 3，不是 L4（07 号文档补充
     * 文档-2 1.5 节）。旧实现返回空串，缺失 / 损坏 jar 不改变指纹，
     * 缓存判定仍然 MATCH，与"模组失败被缓存成成功"（M04-001）
     * 是同一类问题。
     */
    private static String hashJar(Path jarPath) {
        if (jarPath == null || !Files.exists(jarPath)) {
            throw new IllegalStateException("指纹计算失败，jar 不存在: " + jarPath);
        }

        try (InputStream in = Files.newInputStream(jarPath)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                md.update(buffer, 0, n);
            }
            return toHex(md.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("指纹计算失败: " + jarPath, e);
        }
    }

    /**
     * 计算字节数组的 SHA-256
     */
    private static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 不可用", e);
        }
    }

    /**
     * byte[] 转十六进制字符串
     */
    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}