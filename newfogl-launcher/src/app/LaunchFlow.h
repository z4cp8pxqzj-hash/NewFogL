#pragma once

#include <string>

/**
 * LaunchFlow.h - 实例启动核心流程
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 串联 config / instance / process / ipc 等模块
 *   · 执行完整的启动阶段（检查环境 → 拉起加载器 → 等待结果）
 *
 * 不负责：
 *   · UI 界面渲染
 *   · 具体的文件校验（由下游模块负责）
 *
 * 依赖：
 *   · 所有底层模块
 *
 * 被依赖：
 *   · main.cpp
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class LaunchFlow {
    public:
        /**
         * 执行一次完整的启动流程
         *
         * 文档依据：04 号文档 13 节
         *
         * @param instanceName 要启动的实例名
         * @return 进程退出码（0 表示成功）
         *
         * 注意事项：
         *   · 当前没有 UI，状态和日志会输出到控制台
         *   · 会自动处理实例 Junction 同步和版本检查
         */
        static int run(const std::string& instanceName);
    };

}