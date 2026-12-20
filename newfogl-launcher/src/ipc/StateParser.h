#pragma once

#include <string>

/**
 * StateParser.h - [STATE] 行解析
 *
 * 文档依据：04 号文档（启动器开发文档）10.2 节
 *          02 号接口文档 4.4 / 4.5 节
 *
 * 职责：
 *   · 判断一行是否为 [STATE] 行
 *   · 把 [STATE] 行拆成"阶段 + 参数"两部分
 *
 * 不负责：
 *   · 读取 stdout（由 ProcessLauncher 负责）
 *   · 更新 UI 状态（由调用方负责）
 *   · 解析日志行（由 LogForwarder 负责）
 *
 * 依赖：
 *   · 无（纯字符串处理）
 *
 * 被依赖：
 *   · main 流程 - ProcessLauncher 的 onOutput 回调里调用
 *   · UI 状态机 - 根据返回值更新界面
 *
 * 说明：
 *   · 全部方法为静态方法，无需实例化
 *   · 行尾的 \r / \n / 空白会被自动剥掉
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    /**
     * 加载器状态阶段
     *
     * 文档依据：02 号接口文档 4.5 节
     *
     * 枚举值：
     *   · SCAN_START      - 开始扫描
     *   · SCAN_DONE       - 扫描完成，参数为模组数量
     *   · PREFLIGHT_START - 开始静态预检
     *   · PREFLIGHT_DONE  - 预检完成，参数为 PASS / FAIL
     *   · RESOLVE_START   - 开始依赖解析
     *   · RESOLVE_DONE    - 解析完成，参数为 PASS / FAIL
     *   · DEPLOY_START    - 开始部署
     *   · DEPLOY_DONE     - 部署完成，参数为文件数
     *   · SANDBOX_START   - 开始沙盒规划
     *   · SANDBOX_DONE    - 沙盒完成，参数为 PASS / FAIL
     *   · PRETRANSFORM_START - 开始预转换
     *   · PRETRANSFORM_DONE  - 预转换完成
     *   · INSTALL_START   - 开始静默安装加载器
     *   · INSTALL_DONE    - 安装完成，参数为摘要
     *   · CACHE_MATCH     - 指纹缓存命中，可跳过部署
     *   · CACHE_MISS      - 指纹不一致或无缓存，需要重新部署
     *   · PLAN_READY      - 启动计划已生成，参数为脚本路径
     *   · ABORT           - 中止，参数为原因
     *   · GAME_EXIT       - 游戏进程已退出，参数为原始退出码
     *                       （Java LoaderPipeline 返回 9 之前发出；
     *                       M09-026 修复：此前该阶段归 UNKNOWN，游戏原始
     *                       退出码在 STATE 协议层丢失）
     *   · UNKNOWN         - 非 [STATE] 行，或阶段名无法识别
     */
    enum class LoaderState {
        SCAN_START,
        SCAN_DONE,
        PREFLIGHT_START,
        PREFLIGHT_DONE,
        RESOLVE_START,
        RESOLVE_DONE,
        DEPLOY_START,
        DEPLOY_DONE,
        SANDBOX_START,
        SANDBOX_DONE,
        PRETRANSFORM_START,
        PRETRANSFORM_DONE,
        INSTALL_START,
        INSTALL_DONE,
        CACHE_MATCH,
        CACHE_MISS,
        PLAN_READY,
        ABORT,
        GAME_EXIT,
        PROGRESS,
        ESTIMATE,
        UNKNOWN
    };

    /**
     * [STATE] 行解析器
     *
     * 文档依据：04 号文档 10.2 节
     */
    class StateParser {
    public:
        /**
         * 解析一行加载器输出
         *
         * 文档依据：04 号文档 10.2 节、02 号接口文档 4.4 节
         *
         * @param line  待解析的行
         * @param param 输出参数：阶段后面的剩余内容；无参数时为空串
         * @return 解析出的阶段；非 [STATE] 行或阶段名不识别时返回 UNKNOWN
         *
         * 注意事项：
         *   · 行必须以 "[STATE]" 开头，且其后紧跟空格或制表符
         *   · 阶段名与参数之间按第一个空白拆分
         *   · 返回 UNKNOWN 时 param 被清空
         */
        static LoaderState parseState(const std::string& line, std::string& param);

        /**
         * 取得阶段的中文名称
         *
         * 用途：日志输出、UI 状态栏、调试
         *
         * @param state 阶段
         * @return 中文名称
         */
        static std::string toString(LoaderState state);
    };

}