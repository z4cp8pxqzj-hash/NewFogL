#include "MainWindow.h"
#include <QHBoxLayout>
#include <QVBoxLayout>

MainWindow::MainWindow(QWidget *parent) : FramelessWindow(parent) {
    setupUi();
    setupStyle();
    
    resize(900, 600);
    setWindowTitle("NewFogL");
}

void MainWindow::setupUi() {
    // 顶层布局（无外边距，直接贴边）
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);

    // 容器（用来画圆角背景）
    mainContainer_ = new QWidget(this);
    mainContainer_->setObjectName("mainContainer");
    rootLayout->addWidget(mainContainer_);

    auto *mainLayout = new QVBoxLayout(mainContainer_);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 1. 标题栏 =====
    titleBar_ = new QWidget(mainContainer_);
    titleBar_->setObjectName("titleBar");
    titleBar_->setFixedHeight(40);
    
    auto *titleLayout = new QHBoxLayout(titleBar_);
    titleLayout->setContentsMargins(15, 0, 15, 0);

    auto *titleLabel = new QLabel("NewFogL", titleBar_);
    titleLabel->setObjectName("titleLabel");
    
    btnMin_ = new QPushButton("—", titleBar_);
    btnMax_ = new QPushButton("□", titleBar_);
    btnClose_ = new QPushButton("✕", titleBar_);
    
    btnMin_->setFixedSize(36, 30);
    btnMax_->setFixedSize(36, 30);
    btnClose_->setFixedSize(36, 30);
    
    btnMin_->setObjectName("btnSys");
    btnMax_->setObjectName("btnSys");
    btnClose_->setObjectName("btnClose");

    titleLayout->addWidget(titleLabel);
    titleLayout->addStretch();
    titleLayout->addWidget(btnMin_);
    titleLayout->addWidget(btnMax_);
    titleLayout->addWidget(btnClose_);

    mainLayout->addWidget(titleBar_);

    // ===== 2. 内容区 =====
    contentArea_ = new QWidget(mainContainer_);
    contentArea_->setObjectName("contentArea");
    auto *contentLayout = new QVBoxLayout(contentArea_);

    auto *label = new QLabel("Qt 环境配置成功！\n这里是 Mac 终端风格的内容区。", contentArea_);
    label->setAlignment(Qt::AlignCenter);
    label->setObjectName("contentLabel");
    
    contentLayout->addWidget(label);
    mainLayout->addWidget(contentArea_, 1);

    // ===== 3. 按钮事件 =====
    connect(btnClose_, &QPushButton::clicked, this, &QWidget::close);
    connect(btnMin_, &QPushButton::clicked, this, &QWidget::showMinimized);
    connect(btnMax_, &QPushButton::clicked, this, [this]() {
        if (isMaximized()) showNormal();
        else showMaximized();
    });
}

void MainWindow::setupStyle() {
    // 白底极简风格 QSS
    this->setStyleSheet(R"(
        #mainContainer {
            background-color: #FFFFFF;
            border-radius: 10px;
            border: 1px solid #E0E0E0;
        }
        #titleBar {
            background-color: #F8F8F8;
            border-top-left-radius: 10px;
            border-top-right-radius: 10px;
            border-bottom: 1px solid #E0E0E0;
        }
        #titleLabel {
            color: #333333;
            font-weight: bold;
            font-size: 14px;
        }
        #contentArea {
            background-color: #FFFFFF;
            border-bottom-left-radius: 10px;
            border-bottom-right-radius: 10px;
        }
        #contentLabel {
            color: #555555;
            font-size: 20px;
            font-family: 'Cascadia Mono', Consolas, monospace;
        }
        QPushButton#btnSys {
            background: transparent;
            color: #666666;
            border: none;
            font-size: 14px;
        }
        QPushButton#btnSys:hover {
            background: #E5E5E5;
            color: #000000;
        }
        QPushButton#btnClose {
            background: transparent;
            color: #666666;
            border: none;
            font-size: 14px;
        }
        QPushButton#btnClose:hover {
            background: #E81123;
            color: #FFFFFF;
            border-top-right-radius: 10px;
        }
    )");
}