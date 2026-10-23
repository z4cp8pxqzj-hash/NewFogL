#pragma once

#include <string>

#include <QString>
#include <QWidget>

#include <windows.h>

#include "core/Logger.h"
#include "ui/NFDialog.h"

/**
 * MemoryGuard.h - 启动前内存检查
 *
 * 职责：
 *   · 启动时读取系统可用内存，低于安全阈值就提示用户
 *   · 让用户在"退出启动器"与"仍然继续"之间做选择
 *   · 继续时把风险写进日志，便于事后排查
 *
 * 不负责：
 *   · 修改系统内存状态（不做任何优化或释放）
 *   · 游戏进程的内存限制（由实例设置与 JVM 参数负责）
 *
 * 依赖：
 *   · NFDialog - 自绘提示窗
 *   · Logger - 记录用户选择
 *   · windows.h - GlobalMemoryStatusEx
 *
 * 被依赖：
 *   · main.cpp - 进入主界面前检查
 *
 * 说明：
 *   · 阈值取"可用物理内存低于 512 MB 或低于总量 5%"，
 *     两者任一成立就视为不足，避免在大内存机器上过早打扰
 *   · 查询失败时不拦截，宁可放行也不误伤正常启动
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

/**
 * 检查可用内存，必要时询问用户
 *
 * @param parent 提示窗的父控件，可为空
 * @return 允许继续返回 true；用户选择退出返回 false
 *
 * 注意事项：
 *   · 继续使用存在写入中断的风险，提示中必须写明可能损坏文件
 *   · 本函数只负责询问与记录，不自行退出进程，退出与否由调用方决定
 */
inline bool ensureEnoughMemory(QWidget* parent = nullptr) {
    MEMORYSTATUSEX status;
    status.dwLength = sizeof(status);
    if (!GlobalMemoryStatusEx(&status)) return true;

    const long long totalMB =
        static_cast<long long>(status.ullTotalPhys / (1024 * 1024));
    const long long freeMB =
        static_cast<long long>(status.ullAvailPhys / (1024 * 1024));

    constexpr long long kMinFreeMB      = 512;   // 可用内存下限
    constexpr int       kMinFreePercent = 5;     // 可用比例下限

    const int freePercent =
        totalMB > 0 ? static_cast<int>(freeMB * 100 / totalMB) : 100;

    if (freeMB >= kMinFreeMB && freePercent >= kMinFreePercent) return true;

    const QString message = QString(
        "当前可用内存约 %1 MB（总内存 %2 MB），已经低于安全阈值。\n\n"
        "继续使用可能因为写入中断，导致配置文件、实例数据或存档损坏。\n"
        "建议先关闭其它程序，再重新打开本启动器。")
        .arg(freeMB).arg(totalMB);

    NFDialog dlg("内存不足", message, false, parent, "仍然继续", "退出启动器");
    const bool proceed = dlg.exec() == QDialog::Accepted;

    Logger::instance().warn("Launcher",
        "内存不足：可用 " + std::to_string(freeMB) + " MB / 总计 "
        + std::to_string(totalMB) + " MB，用户选择"
        + (proceed ? "继续使用" : "退出启动器"));

    return proceed;
}

}  // namespace NewFogL
