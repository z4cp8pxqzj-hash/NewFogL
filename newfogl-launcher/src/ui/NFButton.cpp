#include "NFButton.h"

/**
 * NFButton.cpp - 纯自绘按钮实现
 *
 * @author NewFogL
 * @since 1.0.0
 */
NFButton::NFButton(const QString& text, QWidget *parent) 
    : QWidget(parent), text_(text) {
    setCursor(Qt::PointingHandCursor);
    setAttribute(Qt::WA_Hover);
}

void NFButton::setFontSize(int size) {
    fontSize_ = size;
    update();
}

void NFButton::setFixedHeight(int h) {
    QWidget::setFixedHeight(h);
}

void NFButton::setBorderRadius(int radius) {
    borderRadius_ = radius;
    update();
}

void NFButton::setPrimary(bool isPrimary) {
    isPrimary_ = isPrimary;
    update();
}

void NFButton::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);
    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    QRect rect = this->rect();
    
    // 颜色配置
    QColor bgColor, textColor, borderColor;

    if (!isEnabled()) {
        bgColor = QColor("#F0F0F0");
        textColor = QColor("#A0A0A0");
        borderColor = QColor("#E0E0E0");
    } else if (isPrimary_) {
        bgColor = isPressed_ ? QColor("#1D5EC4") : (isHovered_ ? QColor("#3B82F6") : QColor("#2C74F1"));
        textColor = QColor("#FFFFFF");
        borderColor = bgColor;
    } else {
        bgColor = isPressed_ ? QColor("#E5E5E5") : (isHovered_ ? QColor("#F5F5F5") : QColor("#FFFFFF"));
        textColor = isPressed_ ? QColor("#1D5EC4") : QColor("#333333");
        borderColor = isHovered_ ? QColor("#2C74F1") : QColor("#D0D0D0");
    }

    // 绘制背景与边框
    painter.setPen(QPen(borderColor, 1));
    painter.setBrush(bgColor);
    painter.drawRoundedRect(rect.adjusted(0, 0, -1, -1), borderRadius_, borderRadius_);

    // 绘制文字
    painter.setPen(textColor);
    QFont font = painter.font();
    font.setPixelSize(fontSize_);
    font.setBold(isPrimary_);
    painter.setFont(font);
    painter.drawText(rect, Qt::AlignCenter, text_);
}

void NFButton::mousePressEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        isPressed_ = true;
        update();
    }
}

void NFButton::mouseReleaseEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        isPressed_ = false;
        update();
        if (rect().contains(event->pos())) {
            emit clicked();
        }
    }
}

void NFButton::enterEvent(QEnterEvent *event) {
    Q_UNUSED(event);
    isHovered_ = true;
    update();
}

void NFButton::leaveEvent(QEvent *event) {
    Q_UNUSED(event);
    isHovered_ = false;
    update();
}