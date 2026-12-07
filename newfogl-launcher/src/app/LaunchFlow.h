#pragma once

#include <string>
#include <functional>
#include <atomic>
#include <memory>

#include "ipc/MultiVersionReport.h"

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
         * 启动进度回调
         *
         * @param percent 0~100；小于 0 表示只刷新阶段文字，不改动进度条
         * @param stage   玩家可见的阶段文字
         */
        using ProgressCallback = std::function<void(int percent, const std::string& stage)>;

        /**
         * 启动超时回调
         *
         * 说明：在守护线程中触发一次，UI 应切回主线程弹窗
         */
        using TimeoutCallback = std::function<void()>;

        /**
         * 执行一次完整的启动流程
         *
         * 文档依据：04 号文档 13 节
         *
         * @param instanceName 要启动的实例名
         * @param onOutput     日志输出回调，会实时把加载器的 stdout 与内部状态喂给调用方
         * @param onEnvMissing 运行环境缺失回调，触发一次；参数为具体原因，
         *                     可为空
         * @param onMultiVersionReport 多版本冲突报告回调，触发一次；
         *                             参数为报告文件绝对路径，可为空
         * @param onProgress   启动进度回调，可为空；UI 用它驱动进度条
         * @param onTimeout    启动超时回调，可为空；触发后由玩家决定继续等待或强制关闭
         * @param abortRequest 玩家选择强制关闭时置 true；守护线程发现后终止进程树
         *
         * 触发条件只有两种：
         *   · 启动前 JavaModules 体检没有找到模块完整的 Java
         *   · 加载器输出里出现行首 [NEWFOG_ENV] 标记
         *
         * 不再按 NoClassDefFoundError / ClassNotFoundException 等裸关键词触发，
         * 避免模组探测可选类时误报。
         *
         * 多版本冲突只认行首 [NEWFOG_MULTIVERSION] 标记；
         * 报告由加载器写到 cache 目录，启动器只负责回传路径。
         * @return 进程退出码（0 表示成功）
         *
         * 注意事项：
         *   · 当前没有 UI 时，回调为空，内部会直接丢掉状态信息
         *   · onEnvMissing / onMultiVersionReport / onProgress / onTimeout
         *     均在读取加载器输出或守护线程中执行，UI 层需自行切回主线程
         *   · 此函数是阻塞的，UI 层调用时必须在子线程中执行
         */
        static int run(const std::string& instanceName,
                       std::function<void(const std::string&)> onOutput = nullptr,
                       std::function<void(const std::string&)> onEnvMissing = nullptr,
                       std::function<void(const std::string&)> onMultiVersionReport = nullptr,
                       ProgressCallback onProgress = nullptr,
                       TimeoutCallback onTimeout = nullptr,
                       std::shared_ptr<std::atomic<bool>> abortRequest = nullptr);

        /**
         * 读取多版本冲突报告
         *
         * 文档依据：03 号文档 7.2 节
         *
         * @param reportPath 报告文件绝对路径
         * @param report     输出参数：解析结果
         * @param error      输出参数：失败原因
         * @return 解析成功返回 true
         *
         * 说明：
         *   · UI 层通过本方法读取报告，不直接调用 ipc 解析器
         *   · 解析细节由 ipc/MultiVersionReport 负责
         */
        static bool loadMultiVersionReport(const std::string& reportPath,
                                           MultiVersionReport& report,
                                           std::string& error);
    };

}