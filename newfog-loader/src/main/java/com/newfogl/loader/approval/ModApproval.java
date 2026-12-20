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
 *   · 正常        全部通过（至少有一条请求）
 *   · 无修改请求  一条请求都没提，与"全部通过"必须区分
 *   · 部分降级    至少一条被拒，但还有通过的
 *   · 失效        全部被拒
 *
 * 说明：
 *   · 文档里的"入口初始化失败"要等运行期才知道，本阶段只能按裁决汇总
 *   · jarHash 由调用方传入；拿不到 jar 时为空串，不猜
 *   · M06-015（11 号文档 3.4 节）：零请求模组旧实现判成"正常"，让"扫描
 *     没解析出任何请求"与"请求全部通过"在审批单里长得一模一样，掩盖
 *     扫描侧的规则缺口；现在单独记"无修改请求"，汇总必须计数
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ModApproval {

    /** 正常 */
    public static final String STATE_OK = "正常";
    /** 无修改请求（M06-015：一条请求都没提，不算"正常"） */
    public static final String STATE_NO_REQUEST = "无修改请求";
    /** 部分降级 */
    public static final String STATE_PARTIAL = "部分降级";
    /** 失效 */
    public static final String STATE_DEAD = "失效";

    /** 模组 id */
    public final String modId;
    /** 所属加载器 */
    public final String loader;
    /** 模组版本（来自模组清单），读不到为空串；进审批单与指纹（11 号文档 3.4 节） */
    public final String version;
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

    public ModApproval(String modId, String loader, String version, String jarHash,
                       int total, int approved, int rejected) {
        this.modId = modId == null ? "" : modId;
        this.loader = loader == null ? "" : loader;
        this.version = version == null ? "" : version;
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
        if (total <= 0) {
            // M06-015：零请求不是"全部通过"
            return STATE_NO_REQUEST;
        }
        if (approved == total) {
            return STATE_OK;
        }
        return approved == 0 ? STATE_DEAD : STATE_PARTIAL;
    }
}
