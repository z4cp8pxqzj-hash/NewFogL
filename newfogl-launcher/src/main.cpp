#include <QApplication>
#include <QtPlugin>
#include <QDir>
#include <QFileInfo>
#include <QMessageBox>
#include <windows.h>

#include "core/Config.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/RuntimeDeployer.h"
#include "java/JavaResolver.h"
#include "ui/DisclaimerDialog.h"
#include "ui/MainWindow.h"
#include "ui/MemoryGuard.h"
#include "ui/NFDialog.h"

// 静态 Qt 下插件不会自动注册，必须显式导入：
// 平台插件决定窗口能不能起来，样式插件决定 Widgets 用不用原生 Windows 外观
Q_IMPORT_PLUGIN(QWindowsIntegrationPlugin)
Q_IMPORT_PLUGIN(QModernWindowsStylePlugin)

/**
 * main.cpp - 程序入口
 *
 * 职责：
 *   · 初始化 QApplication 与静态插件
 *   · 首次运行前确保配置文件存在，不存在则写入一份默认配置
 *   · 首次运行时先弹条款窗，同意后才进入主界面
 *   · 进入主界面前做一次内存检查
 *
 * 不负责：
 *   · 主界面布局与页面切换（由 MainWindow 负责）
 *   · 配置字段的业务含义（由 Config 负责）
 *
 * 依赖：
 *   · Config / PathResolver - 配置路径与读写
 *   · DisclaimerDialog - 首次运行条款窗
 *   · MainWindow - 主窗口
 *   · MemoryGuard - 内存检查
 *
 * 被依赖：
 *   · 无（进程入口）
 *
 * @author NewFogL
 * @since 1.0.0
 */
int main(int argc, char *argv[]) {
    QApplication app(argc, argv);

    // 设置全局字体抗锯齿
    QFont font = app.font();
    font.setFamily("Microsoft YaHei");
    app.setFont(font);

    // ===== 单实例检测 =====
    // 用命名互斥体判断，而不是查窗口：进程刚启动时窗口还没创建，查窗口会漏判。
    // Local\ 前缀把范围限制在当前登录会话，不同 Windows 用户可以各开一个互不干扰。
    // 互斥体句柄随进程结束由系统自动释放，异常退出也不会残留。
    HANDLE singleInstance = CreateMutexW(nullptr, TRUE,
        L"Local\\NewFogL-Launcher-SingleInstance");
    if (singleInstance != nullptr && GetLastError() == ERROR_ALREADY_EXISTS) {
        // 已有实例在运行：先把它的窗口提到前台，再提示并退出
        HWND existing = FindWindowW(nullptr, L"NewFogL");
        if (existing != nullptr) {
            if (IsIconic(existing)) {
                ShowWindow(existing, SW_RESTORE);
            }
            SetForegroundWindow(existing);
        }

        QMessageBox::information(nullptr, "NewFogL",
            "NewFogL 已经在运行中，不能重复启动。\n"
            "请切换到已打开的启动器窗口。");
        CloseHandle(singleInstance);
        return 0;
    }

    // 配置路径基于 exe 所在目录拼成绝对路径，与启动时的当前工作目录无关
    const std::string configPath = NewFogL::PathResolver::getConfigPath();
    const QString configFile = QString::fromStdString(configPath);

    // 配置目录不存在就先建出来，否则下面的写入会失败
    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getNewFogLDir()));

    // 初始化文件日志：否则 Logger 的输出只留在内存，日志目录永远是空的
    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getLogsDir()));
    NewFogL::Logger::instance().init(
        NewFogL::PathResolver::getLogsDir() + "\\launcher.log", true);

    // 背景图片目录：用户把图片放进来，设置页扫描
    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getBackgroundsDir()));

    // 先读配置：自带环境维护开关需要尽早生效
    NewFogL::GlobalConfig cfg;
    if (QFileInfo::exists(configFile)) {
        cfg = NewFogL::Config::loadGlobal(configPath);
    } else {
        // 首次运行：先落一份默认配置，之后读到的就是完整的默认值
        NewFogL::Config::saveGlobal(configPath, cfg);
    }

    // 自带环境：按设置校验内置 JRE 与加载器 jar，需要时自动补全
    // 文档依据：04 号文档 第十四部分、13.4 节
    //
    // 补全失败不再直接退出：先找本机 Java 兜底，实在没有才拦下用户。
    // 内置 JRE 只是"省得用户装 Java"的手段，不是启动的前置条件。
    {
        if (cfg.runtime.autoRepairOnStartup) {
            std::string envError;
            if (!NewFogL::RuntimeDeployer::repairAll(envError)) {
                NewFogL::Logger::instance().warn("Runtime",
                    "自带环境补全失败: " + envError);

                const NewFogL::EnvironmentStatus after =
                    NewFogL::RuntimeDeployer::verify();

                // NewFog 加载器 jar 缺失时本机 Java 也救不了，只能拦下
                if (!after.loaderOk) {
                    NFDialog dlg("自带环境异常",
                                 QString::fromStdString(envError)
                                     + "\n\nNewFog 加载器 jar 缺失，无法启动游戏。",
                                 false, nullptr);
                    dlg.exec();
                    return 5;
                }

                // 内置 JRE 不可用：跳过内置层，直接扫本机已装 Java
                const NewFogL::JavaPick loaderJava =
                    NewFogL::JavaResolver::resolveNewFogLoaderJava(
                        cfg.java.jre21Path, "");
                const NewFogL::JavaPick gameJava =
                    NewFogL::JavaResolver::resolveGameJava(
                        cfg.java.jre17Path, "", 17);

                if (!loaderJava.ok() || !gameJava.ok()) {
                    NFDialog dlg("自带环境异常",
                                 QString::fromStdString(envError)
                                     + "\n\n本机也没有找到可用的 Java。\n"
                                       "请安装 Java 21（NewFog 加载器用）"
                                       "与 Java 17 以上（游戏用）后重试。",
                                 false, nullptr);
                    dlg.exec();
                    return 5;
                }

                // 写回配置，让启动流程第一层直接用上本机 Java，
                // 否则它仍会优先挑那个已经坏掉的内置 JRE
                cfg.java.jre21Path = loaderJava.exePath;
                if (cfg.java.gameJavaPath.empty()) {
                    cfg.java.jre17Path = gameJava.exePath;
                }
                NewFogL::Config::saveGlobal(configPath, cfg);

                NewFogL::Logger::instance().warn("Runtime",
                    "已改用本机 Java 兜底: " + loaderJava.describe()
                    + " / " + gameJava.describe());

                NFDialog dlg("已改用本机 Java",
                             "内置运行环境补全失败：\n"
                                 + QString::fromStdString(envError)
                                 + "\n\n已改用本机 Java 兜底：\n"
                                   "· NewFog 加载器: "
                                 + QString::fromStdString(loaderJava.describe())
                                 + "\n· 游戏: "
                                 + QString::fromStdString(gameJava.describe())
                                 + "\n\n如需改回内置环境，清空设置里的 Java"
                                   "路径后重启即可。",
                             false, nullptr);
                dlg.exec();
            }
        } else {
            const NewFogL::EnvironmentStatus status =
                NewFogL::RuntimeDeployer::verify();
            if (!status.allOk()) {
                NewFogL::Logger::instance().warn("Runtime",
                    "自带环境不完整，已按设置跳过自动补全:\n" + status.summary());
            }
        }
    }

    // 内存不足时先让用户决定：退出，或承担写入失败的风险继续
    if (!NewFogL::ensureEnoughMemory()) {
        return 0;
    }

    // 首次运行条款窗：只弹一次，同意后把标记写回配置
    if (!cfg.firstRunTipShown) {
        DisclaimerDialog dlg(10);
        if (dlg.exec() != QDialog::Accepted) {
            return 0;   // 不同意直接退出，不进入主界面
        }

        cfg.firstRunTipShown = true;
        NewFogL::Config::saveGlobal(configPath, cfg);
    }

    MainWindow window;
    window.show();

    return app.exec();
}
