#include "NFDialog.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QPainter>
#include <QMouseEvent>
#include <QGraphicsDropShadowEffect>
#include "NFButton.h"
#include "NFTheme.h"

/**
 * NFDialog.cpp - 纯自绘通用弹窗实现
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · 按钮文字由构造参数决定，默认"确定"/"取消"
 *
 * @author NewFogL
 * @since 1.0.0
 */
NFDialog::NFDialog(const QString& title,
                   const QString& message,
                   bool isInput,
                   QWidget *parent,
                   const QString& okText,
                   const QString& cancelText)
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
    setFixedWidth(380);

    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(24, 52, 24, 20);
    layout->setSpacing(15);

    // 2. 提示文本 (QLabel)
    auto *label = new QLabel(message, this);
    label->setObjectName("dialogMessage");
    label->setWordWrap(true);
    layout->addWidget(label);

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

    auto *btnOk = new NFButton(okText_, this);
    btnOk->setStyleType(NFButton::StyleType::Primary);
    btnOk->setFixedSize(75, 32);
    connect(btnOk, &NFButton::clicked, this, &QDialog::accept);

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
    )"));
}

void NFDialog::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);
    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    // 绘制白色圆角背景
    QRect rect = this->rect().adjusted(5, 5, -5, -5);
    painter.setPen(QPen(QColor(NFTheme::kBorderSoft), 1));
    painter.setBrush(QColor(NFTheme::kBgPanel));
    painter.drawRoundedRect(rect, 8, 8);

    // 绘制顶部标题
    painter.setPen(QColor(NFTheme::kTextStrong));
    QFont font = painter.font();
    font.setPixelSize(16);
    font.setBold(true);
    painter.setFont(font);

    painter.drawText(QRect(24, 20, width() - 48, 30),
                     Qt::AlignLeft | Qt::AlignVCenter, title_);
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