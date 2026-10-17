#include "MainWindow.h"
#include "Sidebar.h"
#include "LogPanel.h"
#include "VersionSelectPage.h"
#include "InstanceSettingsPage.h"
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
 *   · 调度侧边栏、日志面板、版本选择、实例设置页面的显示与隐藏
 *   · 管理后台启动线程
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
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);

    mainContainer_ = new QWidget(this);
    mainContainer_->setObjectName("mainContainer");
    rootLayout->addWidget(mainContainer_);

    auto *mainLayout = new QVBoxLayout(mainContainer_);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 1. 顶部导航栏 =====
    titleBar_ = new QWidget(mainContainer_);
    titleBar_->setObjectName("titleBar");
    titleBar_->setFixedHeight(48);
    auto *titleLayout = new QHBoxLayout(titleBar_);
    titleLayout->setContentsMargins(20, 0, 10, 0);
    
    auto *btnHome = new QPushButton("启动", titleBar_);
    auto *btnSettings = new QPushButton("设置", titleBar_);
    btnHome->setObjectName("btnNav");
    btnSettings->setObjectName("btnNav");
    
    titleLayout->addWidget(btnHome);
    titleLayout->addWidget(btnSettings);
    titleLayout->addStretch();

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

    // ===== 2. 核心内容区 =====
    contentArea_ = new QWidget(mainContainer_);
    contentArea_->setObjectName("contentArea");
    auto *contentLayout = new QHBoxLayout(contentArea_);
    contentLayout->setContentsMargins(0, 0, 0, 0); 
    contentLayout->setSpacing(0); 

    sidebar_ = new Sidebar(contentArea_);
    sidebar_->setFixedWidth(260); 

    rightStack_ = new QStackedWidget(contentArea_);
    rightStack_->setObjectName("rightStack");
    
    logPanel_ = new LogPanel(rightStack_);
    versionSelectPage_ = new VersionSelectPage(rightStack_);
    instanceSettingsPage_ = new InstanceSettingsPage(rightStack_);
    
    rightStack_->addWidget(logPanel_);         
    rightStack_->addWidget(versionSelectPage_); 
    rightStack_->addWidget(instanceSettingsPage_); 
    
    rightStack_->setCurrentWidget(logPanel_); 

    contentLayout->addWidget(sidebar_);
    contentLayout->addWidget(rightStack_, 1); 
    mainLayout->addWidget(contentArea_, 1);

    // ===== 3. 信号与槽绑定 =====
    connect(btnClose_, &QPushButton::clicked, this, &QWidget::close);
    connect(btnMin_, &QPushButton::clicked, this, &QWidget::showMinimized);
    connect(btnMax_, &QPushButton::clicked, this, [this]() {
        if (isMaximized()) showNormal(); else showMaximized();
    });
    
    // 启动请求
    connect(sidebar_, &Sidebar::launchRequested, this, &MainWindow::handleLaunch);
    
    // 实例选择请求（隐藏左侧边栏，铺满全屏）
    connect(sidebar_, &Sidebar::openInstanceSelect, this, [this]() {
        sidebar_->hide(); 
        rightStack_->setCurrentWidget(versionSelectPage_);
    });
    
    // 实例设置请求（隐藏左侧边栏，铺满全屏）
    connect(sidebar_, &Sidebar::openInstanceSettings, this, [this](const QString& name) {
        sidebar_->hide();
        instanceSettingsPage_->setInstanceName(name);
        rightStack_->setCurrentWidget(instanceSettingsPage_);
    });
    
    // 从实例选择返回
    connect(versionSelectPage_, &VersionSelectPage::goBack, this, [this]() {
        sidebar_->show();
        rightStack_->setCurrentWidget(logPanel_);
    });
    
    // 从实例设置返回
    connect(instanceSettingsPage_, &InstanceSettingsPage::goBack, this, [this]() {
        sidebar_->show();
        rightStack_->setCurrentWidget(logPanel_);
    });
    
    // 同步实例选中状态
    connect(versionSelectPage_, &VersionSelectPage::instanceSelected, sidebar_, &Sidebar::setCurrentInstance);
}

void MainWindow::handleLaunch(const QString& instanceName) {
    // 启动时自动切回日志页
    rightStack_->setCurrentWidget(logPanel_);

    logPanel_->appendLog("准备启动实例: " + instanceName);

    QThread *thread = QThread::create([this, instanceName]() {
        try {
            NewFogL::LaunchFlow::run(instanceName.toStdString(), [this](const std::string& msg) {
                QString qmsg = QString::fromStdString(msg);
                QMetaObject::invokeMethod(this, [this, qmsg]() {
                    logPanel_->appendLog(qmsg);
                }, Qt::QueuedConnection);
            });
        } catch (...) {
            QMetaObject::invokeMethod(this, [this]() {
                logPanel_->appendLog("[严重错误] 启动线程发生未知异常，已被拦截。");
            }, Qt::QueuedConnection);
        }
        
        QMetaObject::invokeMethod(this, [this]() {
            logPanel_->appendLog("流程结束。");
        }, Qt::QueuedConnection);
    });
    
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void MainWindow::setupStyle() {
    this->setStyleSheet(R"(
        #mainContainer { 
            background-color: #FFFFFF; 
            border-radius: 8px; 
            border: 1px solid #D0D0D0; 
        }
        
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
        
        #rightStack {
            background-color: transparent;
        }
    )");
}