package com.newfogl.loader.approval;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * ApprovalFingerprint - 审批单指纹计算
 *
 * 文档依据：11 号文档 3.4 节（指纹算法）、3.6 节（运行期重算比对）
 *
 * 指纹 = SHA-256(
 *     游戏版本 +
 *     三家加载器版本 +
 *     按模组编号排序后的（模组编号 + 版本 + jar 哈希）+
 *     审批单格式版本
 * )
 *
 * 生成侧（ApprovalEngine 写单前）与运行期（RuntimeApprovalGate 读单后）
 * 共用同一实现：运行期按读回的审批单字段重算并与单内指纹比对，不一致
 * 说明模组集合、版本或单子字段被改动（换模组、手改步骤、旧格式单子），
 * 整单按过期处理拒绝放行，预检重新生成（M06-002 / M06-019 修复）。
 *
 * 与基线类哈希的关系：基线完整性由 ClassApproval.baselineSha1 逐类比对
 * 承担，指纹只覆盖"哪批模组、什么版本、什么单子格式"，两个维度不重复。
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalFingerprint {

    /**
     * 审批单格式版本：字段布局变化时 +1（旧单指纹全部失效，重新预检）
     *
     * 2：M06-003 在 classes 下新增 finalHash 字段
     */
    public static final int PLAN_VERSION = 2;

    private ApprovalFingerprint() {
    }

    /**
     * 计算审批单指纹
     *
     * @param gameVersion    游戏版本
     * @param loaderVersions 加载器版本列表（写入顺序无关，内部排序后摘要）
     * @param mods           模组汇总（modId + version + jarHash 参与摘要）
     * @param planVersion    审批单格式版本；生成侧传 PLAN_VERSION 常量，
     *                       运行期传读回的单内值（任何字段被篡改都会
     *                       导致重算结果与单内指纹不一致）
     * @return 十六进制小写 SHA-256
     */
    public static String compute(String gameVersion,
                                 List<String> loaderVersions,
                                 List<ModApproval> mods,
                                 int planVersion) {
        List<String> loaderLines = new ArrayList<>();
        if (loaderVersions != null) {
            for (String version : loaderVersions) {
                loaderLines.add(version == null ? "" : version);
            }
        }
        loaderLines.sort(String::compareTo);

        List<String> modLines = new ArrayList<>();
        if (mods != null) {
            for (ModApproval mod : mods) {
                modLines.add(mod.modId + ' '
                        + (mod.version == null ? "" : mod.version) + ' '
                        + (mod.jarHash == null ? "" : mod.jarHash));
            }
        }
        modLines.sort(String::compareTo);

        StringBuilder sb = new StringBuilder();
        sb.append(gameVersion == null ? "" : gameVersion).append('\n');
        sb.append("planVersion=").append(planVersion).append('\n');
        for (String line : loaderLines) {
            sb.append("loader=").append(line).append('\n');
        }
        for (String line : modLines) {
            sb.append("mod=").append(line).append('\n');
        }
        return sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 计算 SHA-256
     *
     * @param data 字节
     * @return 十六进制小写
     */
    static String sha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] sum = digest.digest(data);
            StringBuilder sb = new StringBuilder(sum.length * 2);
            for (byte b : sum) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，缺失属于运行环境损坏
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }
}
