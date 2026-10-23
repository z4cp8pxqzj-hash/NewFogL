#include "LoginDialog.h"
#include <thread>
#include <QApplication>

#include <QClipboard>
#include <QCloseEvent>
#include <QDesktopServices>
#include <QGuiApplication>
#include <QHBoxLayout>
#include <QLabel>
#include <QMetaObject>
#include <QPainter>
#include <QScreen>
#include <QThread>
#include <QTimer>
#include <QUrl>
#include <QVBoxLayout>

#include "NFButton.h"
#include "NFTheme.h"

/**
 * LoginDialog.cpp - 微软正版登录窗口实现
 *
 * 说明：
 *   · 设备码申请在主线程完成（一次请求，耗时可忽略）
 *   · 拿到设备码后自动复制到剪贴板并打开浏览器
 *   · 轮询与后续登录放在工作线程，取消时通过原子标志通知
 *
 * @author NewFogL
 * @since 1.0.0
 */
LoginDialog::LoginDialog(QWidget* parent) : QDialog(parent) {
    setWindowFlags(Qt::Dialog | Qt::FramelessWindowHint);
    setAttribute(Qt::WA_TranslucentBackground);
    setFixedSize(520, 340);

    setupUi();

    // 等窗口显示后再发起网络请求，避免构造期间卡住
    QTimer::singleShot(0, this, [this]() { startDeviceFlow(); });
}

LoginDialog::~LoginDialog() {
    // 只置取消标志：工作线程不访问本对象，窗口可以安全销毁
    stopPolling();
}

void LoginDialog::setupUi() {
    auto* layout = new QVBoxLayout(this);
    layout->setContentsMargins(24, 54, 24, 20);
    layout->setSpacing(10);

    auto* hint = new QLabel(
        "验证码会自动复制，浏览器打开后直接粘贴即可。", this);
    hint->setObjectName("loginHint");
    hint->setWordWrap(true);
    layout->addWidget(hint);

    codeLabel_ = new QLabel("--------", this);
    codeLabel_->setObjectName("loginCode");
    codeLabel_->setAlignment(Qt::AlignCenter);
    layout->addWidget(codeLabel_);

    auto* linkLabel = new QLabel("https://www.microsoft.com/link", this);
    linkLabel->setObjectName("loginHint");
    linkLabel->setAlignment(Qt::AlignCenter);
    layout->addWidget(linkLabel);

    statusLabel_ = new QLabel("正在申请验证码…", this);
    statusLabel_->setObjectName("loginStatus");
    statusLabel_->setWordWrap(true);
    layout->addWidget(statusLabel_);

    layout->addStretch();

    auto* btnRow = new QHBoxLayout();
    btnRow->addStretch();

    btnCopy_ = new NFButton("复制验证码", this);
    btnCopy_->setStyleType(NFButton::StyleType::Outline);
    btnCopy_->setFixedSize(110, 32);

    btnOpen_ = new NFButton("打开链接", this);
    btnOpen_->setStyleType(NFButton::StyleType::Outline);
    btnOpen_->setFixedSize(100, 32);

    btnCancel_ = new NFButton("取消", this);
    btnCancel_->setStyleType(NFButton::StyleType::Normal);
    btnCancel_->setFixedSize(80, 32);

    btnRow->addWidget(btnCopy_);
    btnRow->addSpacing(10);
    btnRow->addWidget(btnOpen_);
    btnRow->addSpacing(10);
    btnRow->addWidget(btnCancel_);
    layout->addLayout(btnRow);

    connect(btnCopy_, &NFButton::clicked, this, [this]() {
        if (!code_.userCode.empty()) {
            QGuiApplication::clipboard()->setText(
                QString::fromStdString(code_.userCode));
            setStatus("验证码已复制，请粘贴到浏览器页面。");
        }
    });

    connect(btnOpen_, &NFButton::clicked, this, [this]() {
        const QString url = code_.verificationUri.empty()
                                ? "https://www.microsoft.com/link"
                                : QString::fromStdString(code_.verificationUri);
        QDesktopServices::openUrl(QUrl(url));
    });

    connect(btnCancel_, &NFButton::clicked, this, [this]() {
        stopPolling();
        reject();
    });

    setStyleSheet(NFTheme::styleSheet(R"(
        QLabel#loginHint {
            color: @textSecondary;
            font-size: 12px;
        }
        QLabel#loginCode {
            color: @accent;
            font-size: 28px;
            font-weight: bold;
            letter-spacing: 4px;
        }
        QLabel#loginStatus {
            color: @textPrimary;
            font-size: 13px;
        }
    )"));

    if (QScreen* screen = QGuiApplication::primaryScreen()) {
        move(screen->availableGeometry().center() - rect().center());
    }
}

void LoginDialog::startDeviceFlow() {
    std::string error;
    if (!NewFogL::MicrosoftAuth::startDeviceCode(code_, error)) {
        setStatus(QString::fromStdString(error));
        btnCopy_->setEnabled(false);
        btnOpen_->setEnabled(false);
        return;
    }

    codeLabel_->setText(QString::fromStdString(code_.userCode));

    // 自动复制验证码并打开浏览器，用户只需粘贴
    QGuiApplication::clipboard()->setText(
        QString::fromStdString(code_.userCode));

    const QString url = code_.verificationUri.empty()
                            ? "https://www.microsoft.com/link"
                            : QString::fromStdString(code_.verificationUri);
    QDesktopServices::openUrl(QUrl(url));

    setStatus("验证码已复制，请在浏览器中粘贴并完成登录…");
    startPolling();
}

void LoginDialog::startPolling() {
    auto cancelled = std::make_shared<std::atomic<bool>>(false);
    cancelled_ = cancelled;

    const NewFogL::DeviceCodeInfo info = code_;
    QPointer<LoginDialog> guard(this);

    // 线程只捕获共享状态与弱引用，不直接持有本对象；
    // 窗口提前销毁时，回调在 GUI 线程判断 guard 为空后直接丢弃
    std::thread([guard, info, cancelled]() {
        NewFogL::LoginResult result =
            NewFogL::MicrosoftAuth::pollAndLogin(
                info, [cancelled]() { return cancelled->load(); });

        if (result.ok) {
            std::string saveError;
            NewFogL::MicrosoftAuth::saveAccount(result, saveError);
        }

        // 应用可能已退出：qApp 为空时直接丢弃结果，避免向空对象投递事件
        if (qApp) {
            QMetaObject::invokeMethod(qApp, [guard, result]() {
                if (guard) guard->onLoginFinished(result);
            }, Qt::QueuedConnection);
        }
    }).detach();
}

void LoginDialog::stopPolling() {
    if (cancelled_) cancelled_->store(true);
}

void LoginDialog::setStatus(const QString& text) {
    if (statusLabel_) statusLabel_->setText(text);
}

void LoginDialog::onLoginFinished(const NewFogL::LoginResult& result) {
    if (result.ok) {
        setStatus("登录成功：" + QString::fromStdString(result.username));
        btnCopy_->setEnabled(false);
        btnOpen_->setEnabled(false);
        btnCancel_->setText("关闭");

        emit loginSucceeded(QString::fromStdString(result.username));
        QTimer::singleShot(800, this, &QDialog::accept);
        return;
    }

    setStatus(QString::fromStdString(result.message));
    btnCancel_->setText("关闭");
}

void LoginDialog::paintEvent(QPaintEvent*) {
    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    const QRect rect = this->rect().adjusted(5, 5, -5, -5);
    painter.setPen(QPen(QColor(NFTheme::kBorderSoft), 1));
    painter.setBrush(QColor(NFTheme::kBgPanel));
    painter.drawRoundedRect(rect, 8, 8);

    painter.setPen(QColor(NFTheme::kTextStrong));
    QFont font = painter.font();
    font.setPixelSize(16);
    font.setBold(true);
    painter.setFont(font);
    painter.drawText(QRect(24, 20, width() - 48, 30),
                     Qt::AlignLeft | Qt::AlignVCenter, "正版登录");
}

void LoginDialog::closeEvent(QCloseEvent* event) {
    stopPolling();
    event->accept();
    reject();
}