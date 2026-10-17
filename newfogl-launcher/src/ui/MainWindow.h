#pragma once

#include "FramelessWindow.h"
#include <QLabel>
#include <QPushButton>
#include <QStackedWidget>

class Sidebar;
class LogPanel;
class VersionSelectPage; // 前置声明

/**
 * MainWindow.h - 启动器主窗口
 *
 * 文档依据：11 UI设计文档 二、窗口结构
 *
 * 职责：
 *   · 组装自绘标题栏与左右分栏布局
 *   · 管理右侧区域的页面切换（日志 / 版本选择）
 *
 * @author NewFogL
 * @since 1.0.0
 */
class MainWindow : public FramelessWindow {
    Q_OBJECT

public:
    explicit MainWindow(QWidget *parent = nullptr);

private:
    void setupUi();
    void setupStyle();
    void handleLaunch(const QString& instanceName);

    QWidget *mainContainer_;
    QWidget *titleBar_;
    QWidget *contentArea_;
    
    QPushButton *btnClose_;
    QPushButton *btnMax_;
    QPushButton *btnMin_;
    
    Sidebar *sidebar_;
    
    // 右侧页面切换组件
    QStackedWidget *rightStack_;
    LogPanel *logPanel_;
    VersionSelectPage *versionSelectPage_;
};