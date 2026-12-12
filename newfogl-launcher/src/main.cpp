#include <QApplication>
#include <QtPlugin>
#include <QDir>
#include <QFileInfo>
#include <QWidget>
#include <QLabel>
#include <QVBoxLayout>
#include <QProgressBar>
#include <QPropertyAnimation>
#include <QEasingCurve>
#include <QScreen>
#include <QThread>
#include <QEventLoop>
#include <atomic>
#include <windows.h>

#include "core/Config.h"
#include "core/Logger.h"
#include "core/PathResolver.h"
#include "core/RuntimeDeployer.h"
#include "core/RuntimeCatalog.h"
#include "app/Daemon.h"
#include "java/JavaResolver.h"
#include "ui/DisclaimerDialog.h"
#include "ui/MainWindow.h"
#include "ui/MemoryGuard.h"
#include "ui/NFDialog.h"
#include "ui/NFTheme.h"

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
    // ===== 后台模式 =====
    // 玩家点"启动"后，界面进程会用 DETACHED_PROCESS 拉起本 exe 的 --daemon 分支，
    // 由它跑完整启动流程并看护游戏。界面可以立刻关闭，游戏不受影响。
    // 必须放在单实例检测与 QApplication 之前：后台进程不建窗口，
    // 也不能被界面的单实例锁挡住（两者会同时存在）。
    if (NewFogL::Daemon::isDaemonMode(argc, argv)) {
        return NewFogL::Daemon::run(argc, argv);
    }

    // ===== 单实例检测 =====
    // 必须放在 QApplication 之前：静态 Qt 构造要加载平台插件，耗时几百毫秒，
    // 锁放在它后面的话，用户在这段时间再点一次 exe，第二个进程会先把 Qt
    // 初始化完才退出，表现为"点了没反应、图标闪两下"。
    // 用命名互斥体判断，而不是查窗口：进程刚启动时窗口还没创建，查窗口会漏判。
    // Local\ 前缀把范围限制在当前登录会话，不同 Windows 用户可以各开一个互不干扰。
    // 互斥体句柄随进程结束由系统自动释放，异常退出也不会残留。
    HANDLE singleInstance = CreateMutexW(nullptr, TRUE,
        L"Local\\NewFogL-Launcher-SingleInstance");
    if (singleInstance != nullptr && GetLastError() == ERROR_ALREADY_EXISTS) {
        // 第一个实例可能还在初始化、窗口尚未创建，所以短时间循环找几次；
        // 找到就提到前台，找不到就安静退出
        for (int i = 0; i < 10; ++i) {
            HWND existing = FindWindowW(nullptr, L"NewFogL");
            if (existing != nullptr) {
                if (IsIconic(existing)) {
                    ShowWindow(existing, SW_RESTORE);
                }
                SetForegroundWindow(existing);
                break;
            }
            Sleep(100);
        }

        // 不弹提示框：弹框本身还要初始化 Qt，反而让用户觉得更卡
        CloseHandle(singleInstance);
        return 0;
    }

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

    // 玩家可编辑的版本清单：只在缺失时释放模板，已有文件不覆盖。
    // 失败不阻断启动，后面的 RuntimeCatalog 会回退到内置默认值
    {
        std::string configError;
        if (!NewFogL::RuntimeDeployer::ensureConfigDeployed(configError)) {
            NewFogL::Logger::instance().warn("Runtime",
                "释放 newfogl-runtime.json 失败，使用内置默认版本: " + configError);
        }
    }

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
            bool repairOk = true;

            // 首次启动要解压两个 JRE；同步跑在窗口创建之前时整屏空白，
            // 用户会误以为没启动成功并反复双击。这里先摆一个极轻的占位窗，
            // 补全丢到后台线程，主线程持续跑消息循环，窗口不会假死。
            //
            // 占位窗不用系统标题栏：无边框加自绘圆角卡片，跟主界面同一套暖色，
            // 否则加载时突然蹦出一个灰白系统窗，观感和界面完全脱节。
            QWidget splash;
            splash.setWindowTitle("NewFogL");
            splash.setWindowFlags(Qt::Window | Qt::FramelessWindowHint);
            splash.setAttribute(Qt::WA_TranslucentBackground, true);
            splash.setFixedSize(420, 148);
            splash.setStyleSheet(NFTheme::styleSheet(R"(
                QWidget#prepareCard {
                    background-color: @bgPanel;
                    border: 1px solid @borderSoft;
                    border-radius: 12px;
                }
                QLabel#prepareTitle {
                    color: @textPrimary;
                    font-size: 15px;
                    font-weight: bold;
                }
                QLabel#prepareHint {
                    color: @textSecondary;
                    font-size: 12px;
                }
                QProgressBar#prepareBar {
                    background-color: @bgInput;
                    border: none;
                    border-radius: 3px;
                }
                QProgressBar#prepareBar::chunk {
                    background-color: @accent;
                    border-radius: 3px;
                }
            )"));

            auto *prepareCard = new QWidget(&splash);
            prepareCard->setObjectName("prepareCard");
            prepareCard->setAttribute(Qt::WA_StyledBackground, true);

            auto *cardLayout = new QVBoxLayout(prepareCard);
            cardLayout->setContentsMargins(26, 24, 26, 24);
            cardLayout->setSpacing(8);

            auto *prepareTitle = new QLabel("正在准备运行环境", prepareCard);
            prepareTitle->setObjectName("prepareTitle");
            auto *prepareHint = new QLabel("首次启动需要解压内置运行环境，请稍候…",
                                           prepareCard);
            prepareHint->setObjectName("prepareHint");

            auto *prepareBar = new QProgressBar(prepareCard);
            prepareBar->setObjectName("prepareBar");
            prepareBar->setRange(0, 100);
            prepareBar->setValue(0);
            prepareBar->setTextVisible(false);
            prepareBar->setFixedHeight(6);

            cardLayout->addWidget(prepareTitle);
            cardLayout->addWidget(prepareHint);
            cardLayout->addSpacing(4);
            cardLayout->addWidget(prepareBar);

            auto *splashLayout = new QVBoxLayout(&splash);
            splashLayout->setContentsMargins(0, 0, 0, 0);
            splashLayout->addWidget(prepareCard);

            // 居中到屏幕，避免无边框窗默认落到左上角
            splash.move(QApplication::primaryScreen()->availableGeometry().center()
                        - splash.rect().center());
            splash.show();
            app.processEvents();

            // 补全回调在后台线程触发，界面更新必须投递回主线程，
            // 直接跨线程碰控件会崩；主循环的 processEvents 负责执行投递
            auto onProgress = [&splash, prepareBar, prepareHint](
                                  int percent, const std::string& stage) {
                const QString text = QString::fromStdString(stage);
                QMetaObject::invokeMethod(&splash,
                    [prepareBar, prepareHint, percent, text]() {
                        prepareHint->setText(text);

                        // 补齐是按阶段跳的，直接赋值会让进度条一下弹到目标位置；
                        // 用属性动画把 value 推过去，视觉上连续一些。
                        // 先把可能还在跑的上一条动画停掉，否则两条动画会抢同一个属性
                        const auto running =
                            prepareBar->findChildren<QPropertyAnimation *>();
                        for (QPropertyAnimation *old : running) {
                            old->stop();
                        }

                        auto *anim = new QPropertyAnimation(
                            prepareBar, "value", prepareBar);
                        anim->setDuration(400);
                        anim->setStartValue(prepareBar->value());
                        anim->setEndValue(percent);
                        anim->setEasingCurve(QEasingCurve::OutCubic);
                        anim->start(QAbstractAnimation::DeleteWhenStopped);
                    }, Qt::QueuedConnection);
            };

            std::atomic<bool> repairDone{false};
            QThread *repairThread = QThread::create(
                [&repairOk, &envError, &repairDone, &onProgress]() {
                    repairOk = NewFogL::RuntimeDeployer::repairAll(
                        envError, onProgress);
                    repairDone.store(true);
                });
            repairThread->start();
            while (!repairDone.load()) {
                app.processEvents(QEventLoop::AllEvents, 50);
                QThread::msleep(10);
            }
            repairThread->wait();
            delete repairThread;

            // 版本清单：配置缺失或非法时回退默认值，只记录不阻断
            const NewFogL::RuntimeCatalog catalog =
                NewFogL::RuntimeCatalog::load(NewFogL::PathResolver::getMcDir());
            NewFogL::Logger::instance().info("Launcher",
                "版本清单: " + catalog.summary());
            splash.close();

            if (!repairOk) {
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
