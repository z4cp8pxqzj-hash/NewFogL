#pragma once

#include "FramelessWindow.h"
#include <QLabel>
#include <QPushButton>
#include <QStackedWidget>
#include <QPropertyAnimation>
#include <QGraphicsOpacityEffect>

// 前置声明
class Sidebar;
class LogPanel;
class VersionSelectPage;
class InstanceSettingsPage;
class SettingsPage;
class DisclaimerPanel;

/**
 * MainWindow.h - 启动器主窗口
 *
 * 职责：
 *   · 组装自绘标题栏（启动器名 + 导航按钮 + 窗口按钮）与左右分栏布局
 *   · 通过 QStackedWidget 管理右侧内容区的页面切换
 *   · 启动时先展示条款页，同意后才切回日志并解锁启动
 *   · 未登录时点击启动会先弹登录窗口，登录成功后再继续
 *
 * 不负责：
 *   · 无边框拖动与缩放（由 FramelessWindow 负责）
 *   · 具体的页面内部排版（由各个 Page 负责）
 *   · 登录协议本身（由 auth/MicrosoftAuth 负责）
 *
 * 依赖：
 *   · FramelessWindow / Sidebar / LogPanel / VersionSelectPage / InstanceSettingsPage
 *   · SettingsPage / DisclaimerPanel / LoginDialog
 *   · LaunchFlow / Config / PathResolver
 *
 * 被依赖：
 *   · main.cpp - 程序入口
 *
 * @author NewFogL
 * @since 1.0.0
 */
class MainWindow : public FramelessWindow {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父窗口指针
     */
    explicit MainWindow(QWidget *parent = nullptr);

private:
    /**
     * 初始化整体 UI 布局与信号连接
     */
    void setupUi();

    /**
     * 加载主窗口的通用 QSS
     */
    void setupStyle();

    /**
     * 处理从侧边栏发出的启动请求
     *
     * 未登录时先打开登录窗口，登录成功才继续拉起游戏
     *
     * 文档依据：启动器开发文档 13 节
     *
     * @param instanceName 要启动的实例名称
     */
    void handleLaunch(const QString& instanceName);

    /**
     * 返回当前"启动"分支的首页
     *
     * 条款未同意时是条款页，同意后是日志页
     *
     * @return 首页控件
     */
    QWidget* homePage() const;

    /**
     * 带动画效果的页面切换
     *
     * 参数对齐 PCL 的 MyPageRight 进入/退出动画
     *
     * @param targetWidget 要切换到的目标页面指针
     */
    void animatePageSwitch(QWidget* targetWidget);

    QWidget *mainContainer_;   // 承载标题栏与内容区的圆角容器
    QWidget *titleBar_;        // 渐变标题栏
    QWidget *contentArea_;     // 侧边栏 + 右侧页面栈

    // 标题栏左侧的启动器名
    QLabel *launcherNameLabel_;

    QPushButton *btnClose_;    // 关闭按钮
    QPushButton *btnMax_;      // 最大化/还原按钮
    QPushButton *btnMin_;      // 最小化按钮

    Sidebar *sidebar_;         // 左侧边栏

    // 右侧页面切换栈
    QStackedWidget *rightStack_;
    LogPanel *logPanel_;                          // 日志页
    VersionSelectPage *versionSelectPage_;        // 实例选择页
    InstanceSettingsPage *instanceSettingsPage_;  // 实例设置页
    SettingsPage *settingsPage_;                  // 全局设置页
    DisclaimerPanel *disclaimerPanel_;            // 启动条款页

    bool disclaimerAgreed_ = false;   // 本次运行是否已同意条款
};