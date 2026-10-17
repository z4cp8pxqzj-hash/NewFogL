#include "MainWindow.h"
#include "Sidebar.h"
#include "LogPanel.h"
#include "VersionSelectPage.h"
#include "InstanceSettingsPage.h"
#include <QHBoxLayout>
#include <QVBoxLayout>
#include <QThread>
#include <QTimer>
#include <QMetaObject>
#include <QApplication>
#include "app/LaunchFlow.h"

/**
 * MainWindow.cpp - 启动器主窗口构造、调度与动画逻辑
 *
 * 文档依据：UI设计文档 一 2
 *
 * 职责：
 *   · 构建顶部渐变标题栏（启动器名 + 导航按钮 + 窗口按钮）与左右分栏布局
 *   · 绑定标题栏按钮与侧边栏导航信号，调度页面切换
 *   · handleLaunch：后台 QThread 调用 LaunchFlow::run，实时回调写入 LogPanel
 *   · animatePageSwitch：页面切换 300ms 交叉淡入淡出动画
 *
 * 不负责：
 *   · 具体的启动流程实现（由 app/LaunchFlow 负责）
 *   · 各子页面的内部布局（由各自 Page 负责）
 *
 * 依赖：
 *   · app/LaunchFlow - 核心启动流程
 *   · Sidebar / LogPanel / VersionSelectPage / InstanceSettingsPage
 *   · FramelessWindow - 无边框窗口基类
 *
 * 被依赖：
 *   · main.cpp - 程序入口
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

    // 启动器名：位于导航按钮左侧
    launcherNameLabel_ = new QLabel("NewFogL", titleBar_);
    launcherNameLabel_->setObjectName("launcherName");

    auto *btnHome = new QPushButton("启动", titleBar_);
    auto *btnSettings = new QPushButton("设置", titleBar_);
    btnHome->setObjectName("btnNav");
    btnSettings->setObjectName("btnNav");

    titleLayout->addWidget(launcherNameLabel_);
    titleLayout->addSpacing(24);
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
    rightStack_->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);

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

    // 实例选择 —— 隐藏侧边栏后刷新布局再切页
    connect(sidebar_, &Sidebar::openInstanceSelect, this, [this]() {
        sidebar_->hide();
        // 强制把 sidebar 释放的宽度同步写进 rightStack_ 的真实像素尺寸
        contentArea_->layout()->invalidate();
        contentArea_->layout()->activate();
        QApplication::processEvents(QEventLoop::ExcludeUserInputEvents);
        animatePageSwitch(versionSelectPage_);
    });

    // 实例设置 —— 隐藏侧边栏后刷新布局再切页
    connect(sidebar_, &Sidebar::openInstanceSettings, this, [this](const QString& name) {
        sidebar_->hide();
        instanceSettingsPage_->setInstanceName(name);
        contentArea_->layout()->invalidate();
        contentArea_->layout()->activate();
        QApplication::processEvents(QEventLoop::ExcludeUserInputEvents);
        animatePageSwitch(instanceSettingsPage_);
    });

    // 从实例选择返回
    connect(versionSelectPage_, &VersionSelectPage::goBack, this, [this]() {
        sidebar_->show();
        animatePageSwitch(logPanel_);
    });

    // 从实例设置返回
    connect(instanceSettingsPage_, &InstanceSettingsPage::goBack, this, [this]() {
        sidebar_->show();
        animatePageSwitch(logPanel_);
    });

    // 同步实例选中状态
    connect(versionSelectPage_, &VersionSelectPage::instanceSelected, sidebar_, &Sidebar::setCurrentInstance);
}

void MainWindow::handleLaunch(const QString& instanceName) {
    // 切到日志页
    animatePageSwitch(logPanel_);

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

void MainWindow::animatePageSwitch(QWidget* targetWidget) {
    QWidget* currentWidget = rightStack_->currentWidget();

    // 同一页面不切换
    if (currentWidget == targetWidget) return;

    // 创建白色遮罩，覆盖整个 rightStack_ 区域。
    // 从此刻起所有切页操作都在遮罩底下进行，用户只看到遮罩的变化。
    auto* overlay = new QWidget(rightStack_);
    overlay->setStyleSheet("background-color: #F3F4F6;");
    overlay->setGeometry(rightStack_->rect());
    overlay->raise();
    overlay->show();

    // 遮罩下面：旧页淡出（150ms）
    auto* currentEffect = new QGraphicsOpacityEffect(currentWidget);
    currentWidget->setGraphicsEffect(currentEffect);
    currentEffect->setOpacity(1.0);

    auto* fadeOut = new QPropertyAnimation(currentEffect, "opacity", this);
    fadeOut->setDuration(150);
    fadeOut->setStartValue(1.0);
    fadeOut->setEndValue(0.0);
    fadeOut->setEasingCurve(QEasingCurve::InOutQuad);

    connect(fadeOut, &QPropertyAnimation::finished, this, [=]() {
        // 清理旧特效，在遮罩底下悄悄切到目标页
        currentWidget->setGraphicsEffect(nullptr);
        rightStack_->setCurrentWidget(targetWidget);

        // 遮罩淡出（150ms），露出新页面
        auto* overlayEffect = new QGraphicsOpacityEffect(overlay);
        overlay->setGraphicsEffect(overlayEffect);
        overlayEffect->setOpacity(1.0);

        auto* unveil = new QPropertyAnimation(overlayEffect, "opacity", this);
        unveil->setDuration(150);
        unveil->setStartValue(1.0);
        unveil->setEndValue(0.0);
        unveil->setEasingCurve(QEasingCurve::InOutQuad);

        connect(unveil, &QPropertyAnimation::finished, overlay, &QWidget::deleteLater);
        unveil->start(QAbstractAnimation::DeleteWhenStopped);
    });

    fadeOut->start(QAbstractAnimation::DeleteWhenStopped);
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

        QLabel#launcherName {
            color: #FFFFFF;
            font-size: 16px;
            font-weight: bold;
            letter-spacing: 1px;
            background: transparent;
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