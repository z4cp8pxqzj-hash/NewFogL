#include "Sidebar.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QSettings>
#include <QThread>
#include <QPointer>
#include <QPixmap>
#include "instance/InstanceManager.h"
#include "core/Config.h"
#include "core/PathResolver.h"
#include "auth/AvatarLoader.h"
#include "NFSwitch.h"
#include "NFButton.h"
#include "NFDialog.h"
#include "NFTheme.h"

/**
 * Sidebar.cpp - 启动器左侧边栏实现
 *
 * 说明：
 *   · 登录徽标可点击：未登录发起登录，已登录弹出退出确认
 *   · 退出确认按钮标红，并延迟 2 秒才可点击，避免误触丢凭证
 *   · 登录后展示头像与玩家名，头像由皮肤纹理裁剪生成
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *
 * @author NewFogL
 * @since 1.0.0
 */
Sidebar::Sidebar(QWidget *parent) : QWidget(parent) {
    setAttribute(Qt::WA_StyledBackground, true);
    setupUi();
    setupStyle();

    updateButtonTexts();
    refreshLoginState();
}

void Sidebar::setCurrentInstance(const QString& instanceName) {
    currentInstanceName_ = instanceName;

    // 记住上次选中的实例，下次启动由实例选择页恢复
    if (!instanceName.isEmpty()) {
        QSettings settings("NewFogL", "Launcher");
        settings.setValue("lastInstance", instanceName);
    }

    updateButtonTexts();
}

void Sidebar::setLaunchEnabled(bool enabled) {
    launchAllowed_ = enabled;
    updateButtonTexts();
}

void Sidebar::updateButtonTexts() {
    if (launching_) {
        btnLaunch_->setText("正在启动...");
        btnLaunch_->setEnabled(false);
        btnLaunch_->setToolTip(QString());
    } else if (instanceRunning_) {
        btnLaunch_->setText("游戏运行中");
        btnLaunch_->setEnabled(false);
        btnLaunch_->setToolTip("该实例已在运行，请勿重复启动");
    } else if (!launchAllowed_) {
        btnLaunch_->setText("请先阅读并同意声明");
        btnLaunch_->setEnabled(false);
        btnLaunch_->setToolTip(QString());
    } else if (currentInstanceName_.isEmpty()) {
        btnLaunch_->setText("请选择实例");
        btnLaunch_->setEnabled(false);
        btnLaunch_->setToolTip(QString());
    } else {
        // 长实例名会超出按钮宽度，超出部分用省略号，完整名放进提示
        const int avail = qMax(60, btnLaunch_->width() - 24);
        const QString shown = btnLaunch_->fontMetrics().elidedText(
            currentInstanceName_, Qt::ElideRight, avail);
        btnLaunch_->setText("启动 " + shown);
        btnLaunch_->setToolTip(currentInstanceName_);
        btnLaunch_->setEnabled(true);
    }

    btnSetVer_->setEnabled(!currentInstanceName_.isEmpty());
    btnSetVer_->setText("实例设置");
}

void Sidebar::setLaunching(bool launching) {
    launching_ = launching;
    updateButtonTexts();
}

void Sidebar::setInstanceRunning(bool running) {
    instanceRunning_ = running;
    updateButtonTexts();
}

void Sidebar::refreshLoginState() {
    if (!btnLogin_ || !userNameLabel_) return;

    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    if (!NewFogL::Config::hasLoggedInAccount(cfg)) {
        btnLogin_->setText("未登录");
        btnLogin_->setStyleType(NFButton::StyleType::Normal);
        userNameLabel_->setText("未登录");
        if (avatarLabel_) {
            avatarLabel_->clear();
            avatarLabel_->hide();
        }
        return;
    }

    const NewFogL::Account* account = nullptr;
    for (const auto& acc : cfg.accounts) {
        if (acc.type != "microsoft" || acc.username.empty()) continue;
        if (!account || acc.isDefault) account = &acc;
    }

    if (!account) return;

    btnLogin_->setText("正版登录");
    btnLogin_->setStyleType(NFButton::StyleType::Primary);
    userNameLabel_->setText(QString::fromStdString(account->username));

    if (avatarLabel_) avatarLabel_->show();
    loadAvatarAsync(account->uuid, account->skinUrl);
}

void Sidebar::loadAvatarAsync(const std::string& uuid, const std::string& skinUrl) {
    if (uuid.empty() || !avatarLabel_) return;

    // 线程持有弱引用：窗口提前销毁时回调直接放弃，避免访问已释放对象
    QPointer<Sidebar> self(this);

    QThread* thread = QThread::create([self, uuid, skinUrl]() {
        std::string error;
        const NewFogL::AvatarImages images =
            NewFogL::AvatarLoader::loadAvatar(uuid, skinUrl, error);
        if (images.face.isNull() || !self) return;

        QMetaObject::invokeMethod(self, [self, images]() {
            if (!self || !self->faceLabel_ || !self->hairLabel_) return;

            // 最近邻放大，保留像素边缘
            self->faceLabel_->setPixmap(QPixmap::fromImage(images.face.scaled(
                48, 48, Qt::IgnoreAspectRatio, Qt::FastTransformation)));

            if (images.hair.isNull()) {
                self->hairLabel_->clear();
            } else {
                self->hairLabel_->setPixmap(QPixmap::fromImage(images.hair.scaled(
                    56, 56, Qt::IgnoreAspectRatio, Qt::FastTransformation)));
            }
        }, Qt::QueuedConnection);
    });

    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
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
        NewFogL::GlobalConfig cfg =
            NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

        // 未登录：走登录流程
        if (!NewFogL::Config::hasLoggedInAccount(cfg)) {
            emit loginRequested();
            return;
        }

        // 已登录：退出确认按钮标红，并延迟 2 秒才允许点击
        NFDialog dlg("退出登录",
                     "确定退出当前正版账号吗？\n本地保存的登录凭证会被删除，"
                     "需要重新登录才能再次使用正版相关功能。",
                     false, this, "退出登录", "取消", true, 2);
        if (dlg.exec() != QDialog::Accepted) return;

        for (const auto& acc : cfg.accounts) {
            if (acc.type == "microsoft") {
                NewFogL::AvatarLoader::clearCache(acc.uuid);
            }
        }

        // 读改写放进同一把锁，避免与登录线程的保存互相覆盖
        NewFogL::Config::updateGlobal(NewFogL::PathResolver::getConfigPath(),
            [](NewFogL::GlobalConfig& c) {
                c.accounts.clear();
            });

        refreshLoginState();
    });

    loginLayout->addWidget(btnLogin_);
    loginLayout->addStretch();
    layout->addLayout(loginLayout);

    // 2. 玩家信息区
    auto *nameLayout = new QVBoxLayout();
    nameLayout->setSpacing(6);

    // 头像容器必须完全透明：皮肤像素本身就是成品，不再叠底色与圆角
    avatarLabel_ = new QLabel(this);
    avatarLabel_->setObjectName("userAvatar");
    avatarLabel_->setFixedSize(64, 64);
    avatarLabel_->setAttribute(Qt::WA_TranslucentBackground);

    // 脸层与头发层分开放，头发层比脸层大 8px，和 PCL 的叠法一致
    faceLabel_ = new QLabel(avatarLabel_);
    faceLabel_->setGeometry(8, 8, 48, 48);
    faceLabel_->setAttribute(Qt::WA_TranslucentBackground);

    hairLabel_ = new QLabel(avatarLabel_);
    hairLabel_->setGeometry(4, 4, 56, 56);
    hairLabel_->setAttribute(Qt::WA_TranslucentBackground);

    avatarLabel_->hide();

    userNameLabel_ = new QLabel("未登录", this);
    userNameLabel_->setAlignment(Qt::AlignCenter);
    userNameLabel_->setObjectName("userName");

    nameLayout->addStretch();
    nameLayout->addWidget(avatarLabel_, 0, Qt::AlignHCenter);
    nameLayout->addWidget(userNameLabel_);
    nameLayout->addStretch();
    layout->addLayout(nameLayout, 1);

    // 3. 底部按钮区
    auto *bottomLayout = new QVBoxLayout();
    bottomLayout->setSpacing(12);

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
            background-color: @sidebarBg;
            border-right: 1px solid @borderSoft;
            border-bottom-left-radius: 8px;
        }
        QLabel#userAvatar {
            background: transparent;
            border: none;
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