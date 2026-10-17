#pragma once

#include "FramelessWindow.h"
#include <QLabel>
#include <QPushButton>
#include <QStackedWidget>

// 前置声明
class Sidebar;
class LogPanel;
class VersionSelectPage;
class InstanceSettingsPage;

/**
 * MainWindow.h - 启动器主窗口
 *
 * 文档依据：11 UI设计文档 二、窗口结构
 *
 * 职责：
 *   · 组装自绘标题栏与左右分栏布局
 *   · 通过 QStackedWidget 管理右侧内容区的页面切换
 *   · 接收侧边栏和子页面的信号，调度界面状态
 *
 * 不负责：
 *   · 无边框拖动与缩放（由 FramelessWindow 负责）
 *   · 具体的页面内部排版（由各个 Page 负责）
 *
 * 依赖：
 *   · FramelessWindow / Sidebar / LogPanel / VersionSelectPage / InstanceSettingsPage
 *   · LaunchFlow
 *
 * 被依赖：
 *   · main.cpp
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
     * 初始化整体 UI 布局
     */
    void setupUi();

    /**
     * 加载主窗口的通用 QSS
     */
    void setupStyle();

    /**
     * 处理从侧边栏发出的启动请求
     *
     * 文档依据：04 号文档 13 节
     *
     * @param instanceName 要启动的实例名称
     */
    void handleLaunch(const QString& instanceName);

    QWidget *mainContainer_;
    QWidget *titleBar_;
    QWidget *contentArea_;
    
    QPushButton *btnClose_;
    QPushButton *btnMax_;
    QPushButton *btnMin_;
    
    Sidebar *sidebar_;
    
    // 右侧页面切换栈
    QStackedWidget *rightStack_;
    LogPanel *logPanel_;
    VersionSelectPage *versionSelectPage_;
    InstanceSettingsPage *instanceSettingsPage_;
};