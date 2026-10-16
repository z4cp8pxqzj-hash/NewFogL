#include "ipc/LogForwarder.h"

/**
 * LogForwarder.cpp - 加载器日志转发实现
 *
 * 文档依据：04 号文档（启动器开发文档）10.3 节
 *
 * 职责：
 *   · 跳过 [STATE] 行，其余转发给 UI 回调
 *
 * 依赖：
 *   · LogForwarder.h
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace NewFogL {

    namespace {

        // 状态行前缀，与 StateParser 保持一致
        // 文档依据：02 号接口文档 4.4 节
        constexpr const char* kStatePrefix = "[STATE]";

    }

    void LogForwarder::setUiCallback(
        std::function<void(const std::string&)> callback) {
        uiCallback_ = std::move(callback);
    }

    void LogForwarder::forward(const std::string& line) {
        // [STATE] 行交给 StateParser，这里不转发
        const std::string prefix(kStatePrefix);
        if (line.size() >= prefix.size()
            && line.compare(0, prefix.size(), prefix) == 0) {
            return;
        }

        if (uiCallback_) {
            uiCallback_(line);
        }
    }

}