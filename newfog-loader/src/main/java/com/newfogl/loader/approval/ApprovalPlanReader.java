package com.newfogl.loader.approval;

import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ApprovalPlanReader - 审批单读取
 *
 * 文档依据：11 号文档 3.4 节（审批单结构）
 *
 * 职责：
 *   · 把 newfog-approval.json 读成 ApprovalPlan
 *   · 字段缺失按拒绝侧处理：裁决缺失记 UNVERIFIED，哈希缺失记空串
 *
 * 不负责：
 *   · 生成与写入（由 ApprovalEngine / ApprovalPlanWriter 负责）
 *   · 校验（由 RuntimeApprovalGate 负责）
 *
 * 被依赖：
 *   · GameBootstrap - 建共享父之前读入审批单
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ApprovalPlanReader {

    private ApprovalPlanReader() {
    }

    /**
     * 读取审批单
     *
     * @param file 审批单文件
     * @return 审批单
     * @throws IOException 读取或解析失败
     */
    public static ApprovalPlan read(Path file) throws IOException {
        Map<String, Object> root = Json.parseObject(file);

        // M06-002：planVersion 缺失按 0（比一切已知格式都旧，指纹重算
        // 必然不匹配，旧单自然整体拒绝重新预检）；loaderVersions 缺失
        // 按空表，同样导致旧单指纹不匹配
        int planVersion = Json.integer(root, "planVersion", 0);
        String gameVersion = Json.string(root, "gameVersion", "");
        List<String> loaderVersions = new ArrayList<>();
        for (Object item : Json.array(root, "loaderVersions")) {
            if (item instanceof String) {
                loaderVersions.add((String) item);
            }
        }
        String fingerprint = Json.string(root, "fingerprint", "");

        Map<String, ClassApproval> classes = new LinkedHashMap<>();
        Map<String, Object> classNodes = Json.object(root, "classes");
        for (Map.Entry<String, Object> entry : classNodes.entrySet()) {
            Map<String, Object> node = Json.asObject(entry.getValue());
            if (node.isEmpty()) {
                continue;
            }
            String baseline = Json.string(node, "baseline", "");

            List<TransformStep> steps = new ArrayList<>();
            for (Object item : Json.array(node, "steps")) {
                Map<String, Object> stepNode = Json.asObject(item);
                if (stepNode.isEmpty()) {
                    continue;
                }
                steps.add(new TransformStep(
                        Json.integer(stepNode, "step", 0),
                        Json.string(stepNode, "requestId", ""),
                        Json.string(stepNode, "modId", ""),
                        Json.string(stepNode, "loader", ""),
                        kindOf(Json.string(stepNode, "kind", "")),
                        Json.string(stepNode, "target", ""),
                        Json.integer(stepNode, "priority", 0),
                        verdictOf(Json.string(stepNode, "verdict", "")),
                        Json.string(stepNode, "reason", ""),
                        Json.string(stepNode, "hashAfter", "")));
            }

            classes.put(entry.getKey(), new ClassApproval(entry.getKey(), baseline, steps));
            // M06-003：单内声明的 finalHash 故意不读回——它由基线与步骤推导
            // （ClassApproval.deriveFinalHash）。指纹只覆盖模组与版本，
            // 直接信任单内声明值会让被篡改的"预期结果"变成校验依据
        }

        List<ModApproval> mods = new ArrayList<>();
        for (Object item : Json.array(root, "mods")) {
            Map<String, Object> modNode = Json.asObject(item);
            if (modNode.isEmpty()) {
                continue;
            }
            mods.add(new ModApproval(
                    Json.string(modNode, "modId", ""),
                    Json.string(modNode, "loader", ""),
                    Json.string(modNode, "version", ""),
                    Json.string(modNode, "jarHash", ""),
                    Json.integer(modNode, "total", 0),
                    Json.integer(modNode, "approved", 0),
                    Json.integer(modNode, "rejected", 0)));
        }

        List<String> externalTargets = new ArrayList<>();
        for (Object item : Json.array(root, "externalTargets")) {
            if (item instanceof String && !((String) item).isEmpty()) {
                externalTargets.add((String) item);
            }
        }

        return new ApprovalPlan(planVersion, gameVersion, loaderVersions,
                fingerprint, classes, mods, externalTargets);
    }

    /**
     * 解析修改类型
     *
     * M06-018 修复：不认识时按 UNKNOWN 拒绝侧兜底（与裁决的 UNVERIFIED
     * 同方向）——旧实现兜底 MIXIN，字段损坏 / 被篡改的步骤会被误按
     * Mixin 路径登记进目标名单；UNKNOWN 不等于任何已知类型，所有按
     * 类型放行的判断（如 collectMixinTargets 的 kind == MIXIN）天然
     * 不命中，坏步骤不会生效
     *
     * @param text 文本
     * @return 类型；不认识时按 UNKNOWN 处理
     */
    private static TransformKind kindOf(String text) {
        for (TransformKind kind : TransformKind.values()) {
            if (kind.name().equalsIgnoreCase(text)) {
                return kind;
            }
        }
        return TransformKind.UNKNOWN;
    }

    /**
     * 解析裁决
     *
     * @param text 文本
     * @return 裁决；不认识时按 UNVERIFIED（默认拒绝）
     */
    private static TransformVerdict verdictOf(String text) {
        for (TransformVerdict verdict : TransformVerdict.values()) {
            if (verdict.name().equalsIgnoreCase(text)) {
                return verdict;
            }
        }
        return TransformVerdict.UNVERIFIED;
    }
}
