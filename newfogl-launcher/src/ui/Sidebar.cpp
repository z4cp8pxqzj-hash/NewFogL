#include "Sidebar.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QComboBox>
#include "instance/InstanceManager.h"
#include "NFSwitch.h"
#include "NFTheme.h"
#include <QSettings>

/**
 * Sidebar.cpp - 启动器左侧边栏实现
 *
 * 职责：
 *   · 登录方式切换（正版 / 离线），并把选择持久化到 QSettings
 *   · 展示当前玩家名
 *   · 底部提供启动、实例选择、实例设置三个入口
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · Sidebar.h 只做前置声明，故此处需包含控件的完整定义
 *
 * @author NewFogL
 * @since 1.0.0
 */
Sidebar::Sidebar(QWidget *parent) : QWidget(parent) {
    setAttribute(Qt::WA_StyledBackground, true);
    setupUi();
    setupStyle();
    
    auto instances = NewFogL::InstanceManager::loadAll();
    for (const auto& inst : instances) {
        if (inst.instanceName.find("__smoke") != std::string::npos) continue;
        comboInstances_->addItem(QString::fromStdString(inst.instanceName));
    }
    
    updateButtonTexts();
}

void Sidebar::setCurrentInstance(const QString& instanceName) {
    currentInstanceName_ = instanceName;
    
    if (!instanceName.isEmpty()) {
        int idx = comboInstances_->findText(instanceName);
        if (idx >= 0) {
            comboInstances_->setCurrentIndex(idx);
        } else {
            comboInstances_->addItem(instanceName);
            comboInstances_->setCurrentIndex(comboInstances_->count() - 1);
        }
        
        // 使用 QSettings 记录当前选中的实例
        QSettings settings("NewFogL", "Launcher");
        settings.setValue("lastInstance", instanceName);
        
    } else {
        comboInstances_->setCurrentIndex(-1);
    }
    
    updateButtonTexts();
}

void Sidebar::updateButtonTexts() {
    if (currentInstanceName_.isEmpty()) {
        btnLaunch_->setText("请选择实例");
        btnLaunch_->setEnabled(false);
        btnSetVer_->setEnabled(false);
    } else {
        btnLaunch_->setText("启动 " + currentInstanceName_);
        btnLaunch_->setEnabled(true);
        btnSetVer_->setEnabled(true);
    }
    btnSetVer_->setText("实例设置");
}

void Sidebar::setupUi() {
    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(20);

    // 读取上次选择的登录方式（默认正版），避免每次进来都重置
    QSettings settings("NewFogL", "Launcher");
    const bool isOnlineSaved = settings.value("login/isOnline", true).toBool();

    // 1. 登录切换区
    auto *loginLayout = new QHBoxLayout();
    loginLayout->addStretch(); 

    labelOnline_ = new QLabel("正版", this);
    labelOnline_->setAlignment(Qt::AlignCenter);
    labelOnline_->setFixedSize(54, 26);
    
    switchLogin_ = new NFSwitch(this);
    switchLogin_->setOn(isOnlineSaved, false);   // 不播动画，直接落到上次的位置
    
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
            labelOnline_->setStyleSheet(NFTheme::styleSheet(
                "background-color: @accent; color: @textOnAccent; border-radius: 13px; font-size: 13px; font-weight: bold;"));
            labelOffline_->setStyleSheet(NFTheme::styleSheet(
                "background-color: @bgPillIdle; color: @textMuted; border-radius: 13px; font-size: 13px;"));
            userNameLabel_->setText("正版玩家");
        } else {
            labelOnline_->setStyleSheet(NFTheme::styleSheet(
                "background-color: @bgPillIdle; color: @textMuted; border-radius: 13px; font-size: 13px;"));
            labelOffline_->setStyleSheet(NFTheme::styleSheet(
                "background-color: @accent; color: @textOnAccent; border-radius: 13px; font-size: 13px; font-weight: bold;"));
            userNameLabel_->setText("离线玩家");
        }
    };

    connect(switchLogin_, &NFSwitch::toggled, this, [updateLoginStyle](bool on) {
        updateLoginStyle(on);

        // 记下这次的选择，下次进来沿用它
        QSettings settings("NewFogL", "Launcher");
        settings.setValue("login/isOnline", on);
    });

    // 2. 玩家信息区
    auto *nameLayout = new QVBoxLayout();
    userNameLabel_ = new QLabel("正版玩家", this); 
    userNameLabel_->setAlignment(Qt::AlignCenter);
    userNameLabel_->setObjectName("userName");
    
    nameLayout->addStretch();
    nameLayout->addWidget(userNameLabel_);
    nameLayout->addStretch();
    layout->addLayout(nameLayout, 1);

    updateLoginStyle(isOnlineSaved);

    // 3. 底部按钮区
    auto *bottomLayout = new QVBoxLayout();
    bottomLayout->setSpacing(12);

    comboInstances_ = new QComboBox(this);
    comboInstances_->hide(); 

    btnLaunch_ = new QPushButton("请选择实例", this);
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
    
    connect(btnSetVer_, &QPushButton::clicked, this, [this]() {
        if (!currentInstanceName_.isEmpty()) {
            emit openInstanceSettings(currentInstanceName_);
        }
    });

    bottomLayout->addWidget(comboInstances_);
    bottomLayout->addWidget(btnLaunch_);
    bottomLayout->addWidget(btnSelectVer);
    bottomLayout->addWidget(btnSetVer_);
    layout->addLayout(bottomLayout);

    connect(btnLaunch_, &QPushButton::clicked, this, [this]() {
        if (!currentInstanceName_.isEmpty()) {
            emit launchRequested(currentInstanceName_);
        }
    });
}

void Sidebar::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        Sidebar {
            background-color: @bgPanel;
            border-right: 1px solid @borderSoft;
            border-bottom-left-radius: 8px;
        }
        QLabel#userName {
            color: @textPrimary;
            font-size: 16px;
            font-weight: bold;
        }
        
        QPushButton#btnLaunch {
            background-color: @accent;
            color: @textOnAccent;
            border: none;
            border-radius: 8px;
            font-size: 14px;
            font-weight: bold;
            text-align: center; 
        }
        QPushButton#btnLaunch:hover {
            background-color: @accentHover;
        }
        QPushButton#btnLaunch:pressed {
            background-color: @accentPress;
        }
        QPushButton#btnLaunch:disabled {
            background-color: @bgControl;
            color: @textDisabled;
            border: 1px solid @borderDisabled;
        }
        
        /* 次按钮：浅灰底 + 1px 中灰细边，圆角沿用原来的 8px */
        QPushButton#btnSub {
            background-color: @bgControl;
            color: @textStrong;
            border: 1px solid @borderControl;
            border-radius: 8px;
            font-size: 13px;
            text-align: center; 
        }
        QPushButton#btnSub:hover {
            background-color: @bgControlHover;
            border: 1px solid @borderControlHover;
        }
        QPushButton#btnSub:pressed {
            background-color: @bgControlPress;
        }
        QPushButton#btnSub:disabled {
            background-color: @bgDisabled;
            color: @textDisabled;
            border: 1px solid @borderDisabled;
        }
    )"));
}