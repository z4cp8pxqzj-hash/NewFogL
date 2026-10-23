#pragma once

#include <string>
#include <functional>

/**
 * LaunchFlow.h - 实例启动核心流程
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 串联 config / instance / process / ipc 等模块
 *   · 执行完整的启动阶段（检查环境 → 拉起加载器 → 等待结果）
 *   · 将加载器的输出实时转发给调用方（如 UI 层）
 *
 * 不负责：
 *   · UI 界面渲染与线程调度（由 ui 层负责）
 *   · 具体的文件校验（由下游模块负责）
 *
 * 依赖：
 *   · 所有底层业务模块（InstanceManager / ProcessLauncher / StateParser 等）
 *
 * 被依赖：
 *   · main.cpp - CLI 入口测试
 *   · ui/MainWindow - 图形界面拉起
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
         * @param onOutput     日志输出回调，会实时把加载器的 stdout 与内部状态喂给调用方
         * @param onEnvMissing 运行环境缺失回调，命中缺类关键词时触发一次，可为空
         * @return 进程退出码（0 表示成功）
         *
         * 注意事项：
         *   · 当前没有 UI 时，回调为空，内部会直接丢掉状态信息
         *   · onEnvMissing 在读取加载器输出的子线程中执行，UI 层需自行切回主线程
         *   · 此函数是阻塞的，UI 层调用时必须在子线程中执行
         */
        static int run(const std::string& instanceName,
                       std::function<void(const std::string&)> onOutput = nullptr,
                       std::function<void(const std::string&)> onEnvMissing = nullptr);
    };

}