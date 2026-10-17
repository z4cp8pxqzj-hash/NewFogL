#include "Sidebar.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include "instance/InstanceManager.h"
#include "NFSwitch.h"
#include <QSettings> // 新增：用于保存 UI 状态

/**
 * Sidebar.cpp - 启动器左侧边栏实现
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
        
        // 【核心新增】使用 QSettings 记录当前选中的实例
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

    // 1. 登录切换区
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

    // 2. 玩家信息区
    auto *nameLayout = new QVBoxLayout();
    userNameLabel_ = new QLabel("正版玩家", this); 
    userNameLabel_->setAlignment(Qt::AlignCenter);
    userNameLabel_->setObjectName("userName");
    
    nameLayout->addStretch();
    nameLayout->addWidget(userNameLabel_);
    nameLayout->addStretch();
    layout->addLayout(nameLayout, 1);

    updateLoginStyle(true);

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
            background-color: #2C74F1;
            color: #FFFFFF;
            border: none;
            border-radius: 8px;
            font-size: 14px;
            font-weight: bold;
            text-align: center; 
        }
        QPushButton#btnLaunch:hover {
            background-color: #3B82F6;
        }
        QPushButton#btnLaunch:pressed {
            background-color: #1D5EC4;
        }
        QPushButton#btnLaunch:disabled {
            background-color: #F0F0F0;
            color: #A0A0A0;
            border: 1px solid #E0E0E0;
        }
        
        QPushButton#btnSub {
            background-color: #FFFFFF;
            color: #333333;
            border: 1px solid #D0D0D0;
            border-radius: 8px;
            font-size: 13px;
            text-align: center; 
        }
        QPushButton#btnSub:hover {
            background-color: #F5F5F5;
        }
        QPushButton#btnSub:disabled {
            background-color: #F9F9F9;
            color: #C0C0C0;
            border: 1px solid #E5E5E5;
        }
    )");
}