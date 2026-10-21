#include "Sidebar.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QComboBox>
#include <QSettings>
#include "instance/InstanceManager.h"
#include "core/Config.h"
#include "core/PathResolver.h"
#include "NFSwitch.h"
#include "NFButton.h"
#include "NFTheme.h"

/**
 * Sidebar.cpp - 启动器左侧边栏实现
 *
 * 说明：
 *   · 登录徽标改成可点击的 NFButton，点击发 loginRequested
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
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
    refreshLoginState();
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

        QSettings settings("NewFogL", "Launcher");
        settings.setValue("lastInstance", instanceName);
    } else {
        comboInstances_->setCurrentIndex(-1);
    }

    updateButtonTexts();
}

void Sidebar::setLaunchEnabled(bool enabled) {
    launchAllowed_ = enabled;
    updateButtonTexts();
}

void Sidebar::updateButtonTexts() {
    if (!launchAllowed_) {
        btnLaunch_->setText("请先阅读并同意声明");
        btnLaunch_->setEnabled(false);
    } else if (currentInstanceName_.isEmpty()) {
        btnLaunch_->setText("请选择实例");
        btnLaunch_->setEnabled(false);
    } else {
        btnLaunch_->setText("启动 " + currentInstanceName_);
        btnLaunch_->setEnabled(true);
    }

    btnSetVer_->setEnabled(!currentInstanceName_.isEmpty());
    btnSetVer_->setText("实例设置");
}

void Sidebar::refreshLoginState() {
    if (!btnLogin_ || !userNameLabel_) return;

    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    if (!NewFogL::Config::hasLoggedInAccount(cfg)) {
        btnLogin_->setText("未登录");
        btnLogin_->setStyleType(NFButton::StyleType::Normal);
        userNameLabel_->setText("未登录");
        return;
    }

    const NewFogL::Account* account = nullptr;
    for (const auto& acc : cfg.accounts) {
        if (acc.type != "microsoft" || acc.username.empty()) continue;
        if (!account || acc.isDefault) account = &acc;
    }

    btnLogin_->setText("正版登录");
    btnLogin_->setStyleType(NFButton::StyleType::Primary);
    userNameLabel_->setText(QString::fromStdString(account->username));
}

void Sidebar::setupUi() {
    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(20);

    // 1. 登录入口
    auto *loginLayout = new QHBoxLayout();
    loginLayout->addStretch();

    btnLogin_ = new NFButton("未登录", this);
    btnLogin_->setStyleType(NFButton::StyleType::Normal);
    btnLogin_->setFixedSize(84, 26);
    btnLogin_->setFontSize(12);
    connect(btnLogin_, &NFButton::clicked, this, [this]() {
        emit loginRequested();
    });

    loginLayout->addWidget(btnLogin_);
    loginLayout->addStretch();
    layout->addLayout(loginLayout);

    // 2. 玩家信息区
    auto *nameLayout = new QVBoxLayout();
    userNameLabel_ = new QLabel("未登录", this);
    userNameLabel_->setAlignment(Qt::AlignCenter);
    userNameLabel_->setObjectName("userName");

    nameLayout->addStretch();
    nameLayout->addWidget(userNameLabel_);
    nameLayout->addStretch();
    layout->addLayout(nameLayout, 1);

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
        if (!launchAllowed_) return;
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
        QPushButton#btnLaunch:hover    { background-color: @accentHover; }
        QPushButton#btnLaunch:pressed  { background-color: @accentPress; }
        QPushButton#btnLaunch:disabled {
            background-color: @bgControl;
            color: @textDisabled;
            border: 1px solid @borderDisabled;
        }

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
        QPushButton#btnSub:pressed { background-color: @bgControlPress; }
        QPushButton#btnSub:disabled {
            background-color: @bgDisabled;
            color: @textDisabled;
            border: 1px solid @borderDisabled;
        }
    )"));
}