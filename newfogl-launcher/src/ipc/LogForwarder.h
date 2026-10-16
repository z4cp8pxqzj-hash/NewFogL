#pragma once

#include <string>
#include <functional>

/**
 * LogForwarder.h - 加载器日志转发
 *
 * 文档依据：04 号文档（启动器开发文档）10.3 节
 *          02 号接口文档 4.7 节
 *
 * 职责：
 *   · 把加载器输出中的"日志行 / 其他行"转发给 UI 日志面板
 *   · 跳过 [STATE] 行（由 StateParser 负责，不重复处理）
 *
 * 不负责：
 *   · 读取 stdout（由 ProcessLauncher 负责）
 *   · 解析 [STATE] 行（由 StateParser 负责）
 *   · 过滤日志级别（由调用方或 UI 自行处理）
 *
 * 依赖：
 *   · 标准库 <string> / <functional>
 *
 * 被依赖：
 *   · main 流程 - ProcessLauncher 的 onOutput 回调里调用
 *
 * 说明：
 *   · 非静态类，可实例化（持有 UI 回调）
 *   · 未设置回调时 forward 静默丢弃，不崩
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    class LogForwarder {
    public:
        /**
         * 注册 UI 回调
         *
         * @param callback 每转发一行时调用；传空可取消注册
         */
        void setUiCallback(std::function<void(const std::string&)> callback);

        /**
         * 转发一行加载器输出
         *
         * 文档依据：04 号文档 10.3 节、02 号接口文档 4.7 节
         *
         * @param line 待转发的行（不含换行符）
         *
         * 注意事项：
         *   · 以 "[STATE]" 开头的行会被跳过
         *   · 其余行（[时间戳] 日志行、其他行）原样转发
         *   · 未设置回调时静默丢弃
         */
        void forward(const std::string& line);

    private:
        std::function<void(const std::string&)> uiCallback_;
    };

}