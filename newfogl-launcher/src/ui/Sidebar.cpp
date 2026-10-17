#include "Sidebar.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QFontMetrics>
#include "instance/InstanceManager.h"
#include "NFSwitch.h"

/**
 * Sidebar.cpp - 启动器左侧边栏实现
 */
Sidebar::Sidebar(QWidget *parent) : QWidget(parent) {
    setAttribute(Qt::WA_StyledBackground, true);
    setupUi();
    setupStyle();
    
    // 加载实例列表
    auto instances = NewFogL::InstanceManager::loadAll();
    for (const auto& inst : instances) {
        if (inst.instanceName.find("__smoke") != std::string::npos) continue;
        comboInstances_->addItem(QString::fromStdString(inst.instanceName));
    }
    if (comboInstances_->count() == 0) {
        comboInstances_->addItem("__smoke_test__");
    }
    
    // 初始化当前实例名
    if (comboInstances_->count() > 0) {
        setCurrentInstance(comboInstances_->itemText(0));
    }
}

void Sidebar::setCurrentInstance(const QString& instanceName) {
    currentInstanceName_ = instanceName;
    
    // 同步更新隐藏下拉框的值
    int idx = comboInstances_->findText(instanceName);
    if (idx >= 0) {
        comboInstances_->setCurrentIndex(idx);
    } else {
        comboInstances_->addItem(instanceName);
        comboInstances_->setCurrentIndex(comboInstances_->count() - 1);
    }
    
    updateButtonTexts();
}

void Sidebar::updateButtonTexts() {
    QString displayName = currentInstanceName_;
    if (displayName.isEmpty()) displayName = "未选择";

    // 为了防止文字太长撑破按钮，利用 QFontMetrics 截断文字
    QFontMetrics metrics(btnLaunch_->font());
    int maxTextWidth = btnLaunch_->width() - 30; // 减去 padding
    if (maxTextWidth <= 0) maxTextWidth = 150; // 初始兜底

    QString elidedName = metrics.elidedText(displayName, Qt::ElideRight, maxTextWidth);

    btnLaunch_->setText("启动 " + elidedName);
    btnSetVer_->setText("实例设置");
}

void Sidebar::setupUi() {
    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(20);

    // ===== 1. 登录切换区 =====
    auto *loginLayout = new QHBoxLayout();
    loginLayout->addStretch(); 

    labelOnline_ = new QLabel("正版", this);
    labelOnline_->setAlignment(Qt::AlignCenter);
    labelOnline_->setFixedSize(54, 26);
    
    switchLogin_ = new NFSwitch(this);
    switchLogin_->setOn(true); 
    
    labelOffline_ = new QLabel("离线", this);
    labelOffline_->setAlignment(Qt::AlignCenter);
    labelOffline_->setFixedSize(54, 26);

    loginLayout->addWidget(labelOnline_);
    loginLayout->addSpacing(15);
    loginLayout->addWidget(switchLogin_);
    loginLayout->addSpacing(15);
    loginLayout->addWidget(labelOffline_);
    loginLayout->addStretch(); 
    layout->addLayout(loginLayout);

    auto updateLoginStyle = [this](bool isOnline) {
        if (isOnline) {
            labelOnline_->setStyleSheet("background-color: #2C74F1; color: #FFFFFF; border-radius: 13px; font-size: 13px; font-weight: bold;");
            labelOffline_->setStyleSheet("background-color: #F0F0F0; color: #999999; border-radius: 13px; font-size: 13px;");
            userNameLabel_->setText("正版玩家");
        } else {
            labelOnline_->setStyleSheet("background-color: #F0F0F0; color: #999999; border-radius: 13px; font-size: 13px;");
            labelOffline_->setStyleSheet("background-color: #2C74F1; color: #FFFFFF; border-radius: 13px; font-size: 13px; font-weight: bold;");
            userNameLabel_->setText("离线玩家");
        }
    };

    connect(switchLogin_, &NFSwitch::toggled, this, [updateLoginStyle](bool on) {
        updateLoginStyle(on);
    });

    // ===== 2. 玩家信息区 =====
    auto *nameLayout = new QVBoxLayout();
    userNameLabel_ = new QLabel("正版玩家", this); 
    userNameLabel_->setAlignment(Qt::AlignCenter);
    userNameLabel_->setObjectName("userName");
    
    nameLayout->addStretch();
    nameLayout->addWidget(userNameLabel_);
    nameLayout->addStretch();
    layout->addLayout(nameLayout, 1);

    updateLoginStyle(true);

    // ===== 3. 底部按钮区 =====
    auto *bottomLayout = new QVBoxLayout();
    bottomLayout->setSpacing(12);

    comboInstances_ = new QComboBox(this);
    comboInstances_->hide(); 

    btnLaunch_ = new QPushButton("启动 未选择", this);
    auto *btnSelectVer = new QPushButton("实例选择", this); 
    btnSetVer_ = new QPushButton("实例设置", this);
    
    btnLaunch_->setObjectName("btnLaunch");
    btnSelectVer->setObjectName("btnSub");
    btnSetVer_->setObjectName("btnSub");
    
    btnLaunch_->setFixedHeight(42);
    btnSelectVer->setFixedHeight(42);
    btnSetVer_->setFixedHeight(42);

    connect(btnSelectVer, &QPushButton::clicked, this, [this]() {
        emit openInstanceSelect();
    });
    
    // 点击实例设置，发出信号
    connect(btnSetVer_, &QPushButton::clicked, this, [this]() {
        emit openInstanceSettings(currentInstanceName_);
    });

    bottomLayout->addWidget(comboInstances_);
    bottomLayout->addWidget(btnLaunch_);
    bottomLayout->addWidget(btnSelectVer);
    bottomLayout->addWidget(btnSetVer_);
    layout->addLayout(bottomLayout);

    connect(btnLaunch_, &QPushButton::clicked, this, [this]() {
        emit launchRequested(currentInstanceName_);
    });
}

void Sidebar::setupStyle() {
    this->setStyleSheet(R"(
        Sidebar {
            background-color: #FFFFFF;
            border-right: 1px solid #EAEAEA;
            border-bottom-left-radius: 8px;
        }
        QLabel#userName {
            color: #333333;
            font-size: 16px;
            font-weight: bold;
        }
        QPushButton#btnLaunch {
            background-color: #2C74F1; /* 变成主色，更显眼 */
            color: #FFFFFF;
            border: none;
            border-radius: 8px;
            font-size: 14px;
            font-weight: bold;
            text-align: left;
            padding-left: 15px;
        }
        QPushButton#btnLaunch:hover {
            background-color: #3B82F6;
        }
        QPushButton#btnSub {
            background-color: #FFFFFF;
            color: #333333;
            border: 1px solid #D0D0D0;
            border-radius: 8px;
            font-size: 13px;
            text-align: left;
            padding-left: 15px;
        }
        QPushButton#btnSub:hover {
            background-color: #F5F5F5;
        }
    )");
}