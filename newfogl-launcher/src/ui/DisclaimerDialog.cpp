#include "DisclaimerDialog.h"

#include <QCloseEvent>
#include <QGuiApplication>
#include <QHBoxLayout>
#include <QLabel>
#include <QMouseEvent>
#include <QPainter>
#include <QScreen>
#include <QTextBrowser>
#include <QTimer>
#include <QVBoxLayout>

#include "NFButton.h"
#include "NFTheme.h"

namespace {

// 仓库地址：目前留空，等仓库公开后把这里换成真实链接即可
constexpr const char* kRepoUrl = "https://github.com/";

} // namespace

/**
 * DisclaimerDialog.cpp - 条款弹窗实现
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不出现字面色号
 *   · 声明区统一使用警示底（@warnBg）与警示红描边（@warnBorder）
 *   · 关键词统一走 key() 包一层红色加粗
 *   · 倒计时期间同意按钮禁用，归零后才可点击
 *
 * @author NewFogL
 * @since 1.0.0
 */
DisclaimerDialog::DisclaimerDialog(int seconds, QWidget* parent)
    : QDialog(parent), remainSeconds_(seconds) {
    setWindowFlags(Qt::Dialog | Qt::FramelessWindowHint);
    setAttribute(Qt::WA_TranslucentBackground);
    setFixedSize(640, 560);

    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(24, 54, 24, 20);
    layout->setSpacing(12);

    text_ = new QTextBrowser(this);
    text_->setObjectName("disclaimerText");
    text_->setFrameShape(QFrame::NoFrame);
    text_->setOpenExternalLinks(true);
    text_->setHtml(buildHtml());
    layout->addWidget(text_, 1);

    auto *hint = new QLabel("请阅读以上声明，倒计时结束后方可继续。", this);
    hint->setObjectName("disclaimerHint");
    layout->addWidget(hint);

    auto *btnLayout = new QHBoxLayout();
    btnLayout->addStretch();

    auto *btnReject = new NFButton("不同意并退出", this);
    btnReject->setStyleType(NFButton::StyleType::Outline);
    btnReject->setFixedSize(130, 34);
    connect(btnReject, &NFButton::clicked, this, &QDialog::reject);

    btnAgree_ = new NFButton(QString("同意并继续（%1）").arg(remainSeconds_), this);
    btnAgree_->setStyleType(NFButton::StyleType::Primary);
    btnAgree_->setFixedSize(140, 34);
    btnAgree_->setEnabled(false);
    connect(btnAgree_, &NFButton::clicked, this, &QDialog::accept);

    btnLayout->addWidget(btnReject);
    btnLayout->addSpacing(12);
    btnLayout->addWidget(btnAgree_);
    layout->addLayout(btnLayout);

    // 倒计时：每过一秒刷新按钮文字，归零后放开
    timer_ = new QTimer(this);
    timer_->setInterval(1000);
    connect(timer_, &QTimer::timeout, this, [this]() {
        --remainSeconds_;
        updateAgreeButton();
    });
    timer_->start();
    updateAgreeButton();

    setStyleSheet(NFTheme::styleSheet(R"(
        QTextBrowser#disclaimerText {
            background: transparent;
            border: none;
            color: @textPrimary;
            font-size: 13px;
        }
        QLabel#disclaimerHint {
            color: @warnText;
            font-size: 12px;
            font-weight: bold;
        }
    )"));

    // 无父窗口时默认位置不固定，这里主动居中
    if (QScreen* screen = QGuiApplication::primaryScreen()) {
        move(screen->availableGeometry().center() - rect().center());
    }
}

QString DisclaimerDialog::buildHtml() {
    const QString red = QString::fromLatin1(NFTheme::kDanger);

    // 关键词统一红色加粗
    auto key = [&red](const QString& text) {
        return QString("<b><font color=\"%1\">%2</font></b>").arg(red, text);
    };

    QString html;
    html += "<p>NewFogL 是面向 JVM / Mod 底层技术爱好者的"
            + key("类加载沙盒共存实验项目") + "，"
            + key("并非通用一站式 Minecraft 安装启动器") + "。</p>";

    html += "<p>本项目" + key("不属于 Mojang / Microsoft 官方产品") + "，也"
            + key("未获得 Fabric、Forge、NeoForge 的官方授权")
            + "。加载器相关代码的开源协议各自独立，请以对应仓库为准。</p>";

    html += "<p>本软件" + key("不内置、不镜像、不分发")
            + " Minecraft 客户端本体、资源库与依赖库；游戏核心由启动器在"
            "创建实例或首次启动时，从 Mojang 官方源（piston-meta.mojang.com）获取，"
            + key("使用者需自行确保所持游戏副本具备合法授权") + "。</p>";

    html += "<p>" + key("整合包导入与新建实例仅对已完成微软正版账号登录的用户开放")
            + "；未登录时仅可启动已有实例（离线模式，默认玩家名 newfogl）。"
            + key("本项目不引导、不协助获取未授权游戏文件") + "。</p>";

    html += "<p>exe 内置的 Mod 加载器按 AGPL-3.0 开源，仓库地址："
            "<a href=\"" + QString::fromLatin1(kRepoUrl) + "\">仓库地址（待填写）</a>。</p>";

    html += "<p>" + key("类加载沙盒属于实验特性")
            + "，三加载器共存当前版本尚未实现，可能存在"
            + key("模组冲突、存档损坏")
            + "等问题，请" + key("提前备份存档")
            + "。本项目纯志愿开源（AGPL-3.0），无商业收益，"
            + key("使用本软件所产生的全部后果由使用者自行承担")
            + "。继续使用即代表您已阅读并同意本声明。</p>";

    return html;
}

void DisclaimerDialog::updateAgreeButton() {
    if (remainSeconds_ > 0) {
        btnAgree_->setEnabled(false);
        btnAgree_->setText(QString("同意并继续（%1）").arg(remainSeconds_));
        return;
    }

    timer_->stop();
    btnAgree_->setEnabled(true);
    btnAgree_->setText("同意并继续");
}

void DisclaimerDialog::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event);

    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    // 警示底 + 2px 警示红描边，与普通弹窗明显区分
    const QRect rect = this->rect().adjusted(5, 5, -5, -5);
    painter.setPen(QPen(QColor(NFTheme::kWarnBorder), 2));
    painter.setBrush(QColor(NFTheme::kWarnBg));
    painter.drawRoundedRect(rect, 8, 8);

    // 顶部标题
    painter.setPen(QColor(NFTheme::kWarnText));
    QFont font = painter.font();
    font.setPixelSize(16);
    font.setBold(true);
    painter.setFont(font);
    painter.drawText(QRect(24, 20, width() - 48, 30),
                     Qt::AlignLeft | Qt::AlignVCenter, "重要声明");
}

void DisclaimerDialog::mousePressEvent(QMouseEvent* event) {
    if (event->button() == Qt::LeftButton) {
        dragging_ = true;
        dragPosition_ = event->globalPos() - frameGeometry().topLeft();
        event->accept();
    }
}

void DisclaimerDialog::mouseMoveEvent(QMouseEvent* event) {
    if (dragging_ && (event->buttons() & Qt::LeftButton)) {
        move(event->globalPos() - dragPosition_);
        event->accept();
    }
}

void DisclaimerDialog::closeEvent(QCloseEvent* event) {
    // 直接关窗等同于不同意
    event->accept();
    reject();
}