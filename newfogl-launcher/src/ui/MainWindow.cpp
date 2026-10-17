#include "MainWindow.h"
#include "Sidebar.h"
#include "LogPanel.h"
#include "VersionSelectPage.h"
#include <QHBoxLayout>
#include <QVBoxLayout>
#include <QThread>
#include <QMetaObject>
#include "app/LaunchFlow.h"

/**
 * MainWindow.cpp - 启动器主窗口实现
 *
 * 文档依据：11 UI设计文档 二、窗口结构
 *
 * 职责：
 *   · 构建顶部三加载器渐变导航栏
 *   · 划分左侧操作边栏与右侧内容区
 *   · 通过 QStackedWidget 管理右侧区域的页面切换（日志 / 版本选择）
 *   · 接收侧边栏指令，调度后台线程执行启动流程
 *
 * 不负责：
 *   · 无边框拖动与缩放（由 FramelessWindow 负责）
 *   · 具体的 UI 页面内部排版（由 Sidebar / LogPanel / VersionSelectPage 负责）
 *
 * 依赖：
 *   · MainWindow.h
 *   · Sidebar / LogPanel / VersionSelectPage
 *   · LaunchFlow
 *
 * @author NewFogL
 * @since 1.0.0
 */
MainWindow::MainWindow(QWidget *parent) : FramelessWindow(parent) {
    setupUi();
    setupStyle();
    resize(1000, 650);
    setWindowTitle("NewFogL");
}

void MainWindow::setupUi() {
    // 顶层布局，无外边距
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);

    mainContainer_ = new QWidget(this);
    mainContainer_->setObjectName("mainContainer");
    rootLayout->addWidget(mainContainer_);

    auto *mainLayout = new QVBoxLayout(mainContainer_);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 1. 顶部自绘导航栏 =====
    titleBar_ = new QWidget(mainContainer_);
    titleBar_->setObjectName("titleBar");
    titleBar_->setFixedHeight(48);
    auto *titleLayout = new QHBoxLayout(titleBar_);
    titleLayout->setContentsMargins(20, 0, 10, 0);
    
    // 顶部导航按钮
    auto *btnHome = new QPushButton("启动", titleBar_);
    auto *btnSettings = new QPushButton("设置", titleBar_);
    btnHome->setObjectName("btnNav");
    btnSettings->setObjectName("btnNav");
    
    titleLayout->addWidget(btnHome);
    titleLayout->addWidget(btnSettings);
    titleLayout->addStretch();

    // 右上角窗口控制按钮
    btnMin_ = new QPushButton("—", titleBar_);
    btnMax_ = new QPushButton("□", titleBar_);
    btnClose_ = new QPushButton("✕", titleBar_);
    btnMin_->setFixedSize(36, 30); 
    btnMax_->setFixedSize(36, 30); 
    btnClose_->setFixedSize(36, 30);
    btnMin_->setObjectName("btnSys"); 
    btnMax_->setObjectName("btnSys"); 
    btnClose_->setObjectName("btnClose");
    
    titleLayout->addWidget(btnMin_); 
    titleLayout->addWidget(btnMax_); 
    titleLayout->addWidget(btnClose_);
    mainLayout->addWidget(titleBar_);

    // ===== 2. 主体内容区（左导航，右页面栈） =====
    contentArea_ = new QWidget(mainContainer_);
    contentArea_->setObjectName("contentArea");
    auto *contentLayout = new QHBoxLayout(contentArea_);
    contentLayout->setContentsMargins(0, 0, 0, 0); 
    contentLayout->setSpacing(0); 

    // --- 左侧侧边栏 ---
    sidebar_ = new Sidebar(contentArea_);
    sidebar_->setFixedWidth(260); 

    // --- 右侧页面栈 ---
    rightStack_ = new QStackedWidget(contentArea_);
    rightStack_->setObjectName("rightStack");
    
    // 初始化页面
    logPanel_ = new LogPanel(rightStack_);
    versionSelectPage_ = new VersionSelectPage(rightStack_);
    
    // 将页面加入栈（0: 日志，1: 版本选择）
    rightStack_->addWidget(logPanel_);         
    rightStack_->addWidget(versionSelectPage_); 
    
    // 默认显示日志页
    rightStack_->setCurrentWidget(logPanel_); 

    contentLayout->addWidget(sidebar_);
    contentLayout->addWidget(rightStack_, 1); // 右侧占满剩余空间
    mainLayout->addWidget(contentArea_, 1);

    // ===== 3. 信号与槽绑定 =====
    connect(btnClose_, &QPushButton::clicked, this, &QWidget::close);
    connect(btnMin_, &QPushButton::clicked, this, &QWidget::showMinimized);
    connect(btnMax_, &QPushButton::clicked, this, [this]() {
        if (isMaximized()) showNormal(); else showMaximized();
    });
    
    // 接收侧边栏的启动请求
    connect(sidebar_, &Sidebar::launchRequested, this, &MainWindow::handleLaunch);
    
    // 接收侧边栏的“实例选择”请求，切换到版本选择页面
    connect(sidebar_, &Sidebar::openInstanceSelect, this, [this]() {
        rightStack_->setCurrentWidget(versionSelectPage_);
    });
    
    // 接收版本选择页面的“返回”请求，切换回日志页面
    connect(versionSelectPage_, &VersionSelectPage::goBack, this, [this]() {
        rightStack_->setCurrentWidget(logPanel_);
    });
        // 接收侧边栏的“实例选择”请求，切换到版本选择页面
    connect(sidebar_, &Sidebar::openInstanceSelect, this, [this]() {
        rightStack_->setCurrentWidget(versionSelectPage_);
    });
    
    // 接收版本选择页面的“返回”请求，切换回日志页面
    connect(versionSelectPage_, &VersionSelectPage::goBack, this, [this]() {
        rightStack_->setCurrentWidget(logPanel_);
    });

    // 【核心打通】右侧列表选中实例后，同步给左侧侧边栏更新按钮文字
    connect(versionSelectPage_, &VersionSelectPage::instanceSelected, sidebar_, &Sidebar::setCurrentInstance);
}

void MainWindow::handleLaunch(const QString& instanceName) {
    // 【核心功能】强制切换右侧面板到日志页，确保用户能看到实时输出
    rightStack_->setCurrentWidget(logPanel_);

    logPanel_->appendLog("准备启动实例: " + instanceName);

    // 将耗时的启动流程放到后台线程，防止主界面卡死
    QThread *thread = QThread::create([this, instanceName]() {
        try {
            NewFogL::LaunchFlow::run(instanceName.toStdString(), [this](const std::string& msg) {
                QString qmsg = QString::fromStdString(msg);
                
                // 使用 QueuedConnection 跨线程更新 UI
                QMetaObject::invokeMethod(this, [this, qmsg]() {
                    logPanel_->appendLog(qmsg);
                }, Qt::QueuedConnection);
            });
        } catch (...) {
            // 底层抛出任何异常，都在此拦截，防止主进程崩溃
            QMetaObject::invokeMethod(this, [this]() {
                logPanel_->appendLog("[严重错误] 启动线程发生未知异常，已被拦截。");
            }, Qt::QueuedConnection);
        }
        
        // 流程结束后的 UI 恢复
        QMetaObject::invokeMethod(this, [this]() {
            logPanel_->appendLog("流程结束。");
        }, Qt::QueuedConnection);
    });
    
    // 线程结束后自动销毁对象
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void MainWindow::setupStyle() {
    // 文档依据：11 UI设计文档 1.3 / 1.4 节
    this->setStyleSheet(R"(
        #mainContainer { 
            background-color: #FFFFFF; 
            border-radius: 8px; 
            border: 1px solid #D0D0D0; 
        }
        
        /* 顶部：三加载器融合渐变 */
        #titleBar { 
            background-color: qlineargradient(x1:0, y1:0, x2:1, y2:0, 
                stop:0 #E87D0D, 
                stop:0.5 #F16436, 
                stop:1 #DBCDA0); 
            border-top-left-radius: 8px; 
            border-top-right-radius: 8px; 
        }
        
        QPushButton#btnNav {
            background: transparent; 
            color: #FFFFFF; 
            border: none; 
            font-size: 14px; 
            padding: 0 12px;
        }
        QPushButton#btnNav:hover {
            background: rgba(255, 255, 255, 0.2); 
            border-radius: 4px;
        }
        
        QPushButton#btnSys { 
            background: transparent; 
            color: #FFFFFF; 
            border: none; 
            font-size: 14px; 
        }
        QPushButton#btnSys:hover { 
            background: rgba(255, 255, 255, 0.2); 
        }
        
        QPushButton#btnClose { 
            background: transparent; 
            color: #FFFFFF; 
            border: none; 
            font-size: 14px; 
        }
        QPushButton#btnClose:hover { 
            background: #E81123; 
            border-top-right-radius: 8px; 
        }
        
        #contentArea { 
            background-color: #F3F4F6;
            border-bottom-left-radius: 8px; 
            border-bottom-right-radius: 8px; 
        }
        
        /* 页面栈背景透明，由内部页面自身决定底色 */
        #rightStack {
            background-color: transparent;
        }
    )");
}