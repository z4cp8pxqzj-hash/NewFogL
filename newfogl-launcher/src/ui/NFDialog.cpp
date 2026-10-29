#include "NFDialog.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QTimer>
#include <QPainter>
#include <QMouseEvent>
#include <QGraphicsDropShadowEffect>
#include <QScrollArea>
#include <QFrame>
#include <QFont>
#include <QSizePolicy>
#include "NFButton.h"
#include "NFTheme.h"
#include "NFDialogShell.h"

namespace {

// 普通弹窗固定宽度；需要滚动时再为竖向滚动条留出 20px
constexpr int kDialogWidth      = 380;
constexpr int kTextWidth        = kDialogWidth - 48;
constexpr int kScrollbarReserve = 20;

}  // namespace

/**
 * NFDialog.cpp - 纯自绘通用弹窗实现
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · 按钮文字由构造参数决定，默认"确定"/"取消"
 *   · 确定按钮可标成危险红，并可延迟若干秒才允许点击（带倒计时）
 *
 * @author NewFogL
 * @since 1.0.0
 */
NFDialog::NFDialog(const QString& title,
                   const QString& message,
                   bool isInput,
                   QWidget *parent,
                   const QString& okText,
                   const QString& cancelText,
                   bool okDanger,
                   int okDelaySeconds)
    : QDialog(parent),
      title_(title),
      message_(message),
      okText_(okText),
      cancelText_(cancelText),
      isInput_(isInput),
      dragging_(false) {

    // 1. 无边框、半透明底
    setWindowFlags(Qt::Dialog | Qt::FramelessWindowHint);
    setAttribute(Qt::WA_TranslucentBackground);

    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(24, 52, 24, 20);
    layout->setSpacing(15);

    // 2. 提示文本放进滚动区，正文再长也不会把弹窗撑出父窗口
    auto *label = new QLabel(message, this);
    label->setObjectName("dialogMessage");
    label->setWordWrap(true);

    // 先固定字号再测高，避免 QSS 延迟生效导致正文被裁掉
    QFont messageFont = label->font();
    messageFont.setPixelSize(14);
    label->setFont(messageFont);

    auto *scroll = new QScrollArea(this);
    scroll->setObjectName("dialogScroll");
    scroll->setWidgetResizable(true);
    scroll->setFrameShape(QFrame::NoFrame);
    scroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    scroll->setMinimumSize(0, 0);
    scroll->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
    scroll->viewport()->setAutoFillBackground(false);

    auto *body = new QWidget(scroll);
    body->setObjectName("dialogBody");
    body->setAutoFillBackground(false);
    auto *bodyLayout = new QVBoxLayout(body);
    bodyLayout->setContentsMargins(0, 0, 0, 0);
    bodyLayout->setSpacing(0);
    bodyLayout->addWidget(label, 0, Qt::AlignLeft | Qt::AlignTop);
    bodyLayout->addStretch();

    scroll->setWidget(body);
    layout->addWidget(scroll, 1);

    // 3. 输入框 (如果需要)
    if (isInput_) {
        inputField_ = new QLineEdit(this);
        inputField_->setObjectName("dialogInput");
        inputField_->setFixedHeight(34);
        layout->addWidget(inputField_);
        // 打开弹窗时自动聚焦到输入框
        inputField_->setFocus();
    } else {
        inputField_ = nullptr;
    }

    layout->addSpacing(10);

    // 4. 底部自绘按钮
    auto *btnLayout = new QHBoxLayout();
    btnLayout->addStretch();

    auto *btnCancel = new NFButton(cancelText_, this);
    btnCancel->setStyleType(NFButton::StyleType::Outline);
    btnCancel->setFixedSize(75, 32);
    connect(btnCancel, &NFButton::clicked, this, &QDialog::reject);

    // 延迟点击时按钮文字会多出 " (2)" 这类后缀，宽度要留够
    auto *btnOk = new NFButton(okText_, this);
    btnOk->setStyleType(okDanger ? NFButton::StyleType::Danger
                                 : NFButton::StyleType::Primary);
    btnOk->setFixedSize(okDelaySeconds > 0 ? 110 : 75, 32);
    connect(btnOk, &NFButton::clicked, this, &QDialog::accept);

    // 5. 延迟可点：先锁住确定按钮，每秒刷新倒计时，结束后自动解锁
    if (okDelaySeconds > 0) {
        btnOk->setEnabled(false);

        int remaining = okDelaySeconds;
        btnOk->setText(QString("%1 (%2)").arg(okText_).arg(remaining));

        auto *timer = new QTimer(this);
        timer->setInterval(1000);
        connect(timer, &QTimer::timeout, this,
            [this, btnOk, timer, remaining]() mutable {
                --remaining;
                if (remaining > 0) {
                    btnOk->setText(QString("%1 (%2)").arg(okText_).arg(remaining));
                    return;
                }

                timer->stop();
                btnOk->setText(okText_);
                btnOk->setEnabled(true);
            });
        timer->start();
    }

    btnLayout->addWidget(btnCancel);
    btnLayout->addSpacing(10);
    btnLayout->addWidget(btnOk);
    layout->addLayout(btnLayout);

    // 简单的 QSS 处理输入框和文本
    setStyleSheet(NFTheme::styleSheet(R"(
        QLabel#dialogMessage {
            color: @textSecondary;
            font-size: 14px;
            line-height: 1.5;
        }
        QLineEdit#dialogInput {
            background-color: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 6px;
            padding-left: 10px;
            color: @textPrimary;
            font-size: 14px;
        }
        QLineEdit#dialogInput:focus {
            border: 1px solid @accent;
            background-color: @bgPanel;
        }
        QScrollArea#dialogScroll,
        QWidget#dialogBody {
            background: transparent;
            border: none;
        }
    )"));

    // 6. 先按完整宽度测高；不出现滚动条时正文左右对称
    ensurePolished();
    label->ensurePolished();

    label->setFixedWidth(kTextWidth);
    int textHeight = label->heightForWidth(kTextWidth);
    if (textHeight <= 0) {
        textHeight = label->sizeHint().height();
    }
    label->setFixedHeight(qMax(1, textHeight));

    layout->invalidate();
    layout->activate();

    QSize preferred(kDialogWidth, layout->sizeHint().height());
    const QSize limit = NFDialogShell::maxSizeFor(this);

    // 7. 需要滚动时缩窄正文，给竖向滚动条留位置，避免遮住最后一列文字
    if (preferred.height() >= limit.height()) {
        const int narrowWidth = kTextWidth - kScrollbarReserve;
        label->setFixedWidth(narrowWidth);

        int narrowHeight = label->heightForWidth(narrowWidth);
        if (narrowHeight <= 0) {
            narrowHeight = label->sizeHint().height();
        }
        label->setFixedHeight(qMax(1, narrowHeight));

        layout->invalidate();
        layout->activate();
        preferred.setHeight(layout->sizeHint().height());
    }

    // 8. 由外壳限制总高并居中
    NFDialogShell::fit(this, preferred);
    NFDialogShell::center(this);
}

void NFDialog::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);
    QPainter painter(this);
    NFDialogShell::paint(painter, *this, title_, NFDialogShell::standardChrome());
}

QString NFDialog::getInputText() const {
    return inputField_ ? inputField_->text() : "";
}

void NFDialog::mousePressEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        dragging_ = true;
        dragPosition_ = event->globalPos() - frameGeometry().topLeft();
        event->accept();
    }
}

void NFDialog::mouseMoveEvent(QMouseEvent *event) {
    if (dragging_ && (event->buttons() & Qt::LeftButton)) {
        move(event->globalPos() - dragPosition_);
        event->accept();
    }
}