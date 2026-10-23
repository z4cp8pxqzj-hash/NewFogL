#include <QApplication>
#include <QtPlugin>
#include <QDir>
#include <QFileInfo>

#include "core/Config.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/RuntimeDeployer.h"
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
    // 文档依据：04 号文档 第十四部分
    {
        if (cfg.runtime.autoRepairOnStartup) {
            std::string envError;
            if (!NewFogL::RuntimeDeployer::repairAll(envError)) {
                NFDialog dlg("自带环境异常",
                             QString::fromStdString(envError), false, nullptr);
                dlg.exec();
                return 5;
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
