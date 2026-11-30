package com.newfogl.loader.approval;

/**
 * ModApproval - 一个模组的审批汇总
 *
 * 文档依据：11 号文档 3.4 节（ModApproval）
 *
 * 职责：
 *   · 汇总某个模组本次提出的修改总数、通过与拒绝数、整体状态
 *
 * 不负责：
 *   · 单个类的逐步明细（在 ClassApproval 里）
 *   · 判断入口是否初始化成功（入口在运行期才执行）
 *
 * 状态取值：
 *   · 正常      全部通过
 *   · 部分降级  至少一条被拒，但还有通过的
 *   · 失效      全部被拒
 *
 * 说明：
 *   · 文档里的"入口初始化失败"要等运行期才知道，本阶段只能按裁决汇总
 *   · jarHash 由调用方传入；拿不到 jar 时为空串，不猜
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ModApproval {

    /** 正常 */
    public static final String STATE_OK = "正常";
    /** 部分降级 */
    public static final String STATE_PARTIAL = "部分降级";
    /** 失效 */
    public static final String STATE_DEAD = "失效";

    /** 模组 id */
    public final String modId;
    /** 所属加载器 */
    public final String loader;
    /** 模组文件哈希（SHA-1），拿不到为空串 */
    public final String jarHash;
    /** 修改总数 */
    public final int total;
    /** 通过数 */
    public final int approved;
    /** 拒绝数（含无法验证） */
    public final int rejected;
    /** 整体状态 */
    public final String state;

    public ModApproval(String modId, String loader, String jarHash,
                       int total, int approved, int rejected) {
        this.modId = modId == null ? "" : modId;
        this.loader = loader == null ? "" : loader;
        this.jarHash = jarHash == null ? "" : jarHash;
        this.total = total;
        this.approved = approved;
        this.rejected = rejected;
        this.state = stateOf(total, approved);
    }

    /**
     * 由通过与总数推状态
     *
     * @param total    总数
     * @param approved 通过数
     * @return 状态
     */
    private static String stateOf(int total, int approved) {
        if (total <= 0 || approved == total) {
            return STATE_OK;
        }
        return approved == 0 ? STATE_DEAD : STATE_PARTIAL;
    }
}
