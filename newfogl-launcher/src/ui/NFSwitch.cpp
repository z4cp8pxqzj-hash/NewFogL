#include "NFSwitch.h"
#include "NFTheme.h"
#include <QPainter>
#include <QMouseEvent>

/**
 * NFSwitch.cpp - 纯自绘滑动开关实现
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *
 * @author NewFogL
 * @since 1.0.0
 */
NFSwitch::NFSwitch(QWidget *parent) : QWidget(parent), isOn_(false), position_(0.0) {
    setFixedSize(44, 24);
    setCursor(Qt::PointingHandCursor);
    setAttribute(Qt::WA_Hover);

    anim_ = new QPropertyAnimation(this, "position", this);
    anim_->setDuration(200);
    anim_->setEasingCurve(QEasingCurve::InOutQuad);
}

bool NFSwitch::isOn() const {
    return isOn_;
}

void NFSwitch::setOn(bool on, bool animated) {
    if (isOn_ == on) return;
    isOn_ = on;

    if (animated) {
        anim_->stop();
        anim_->setStartValue(position_);
        anim_->setEndValue(on ? 1.0 : 0.0);
        anim_->start();
    } else {
        setPosition(on ? 1.0 : 0.0);
    }
    
    emit toggled(isOn_);
}

qreal NFSwitch::position() const {
    return position_;
}

void NFSwitch::setPosition(qreal pos) {
    position_ = pos;
    update();
}

void NFSwitch::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);
    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    // 1. 绘制胶囊背景
    QRectF bgRect(0, 0, width(), height());
    QColor bgColor = isOn_ ? QColor(NFTheme::kAccent)
                           : QColor(NFTheme::kBorderSwitchOff);
    
    // 如果鼠标悬停在上面，稍微提亮一点
    if (underMouse()) {
        bgColor = bgColor.lighter(110);
    }

    painter.setPen(Qt::NoPen);
    painter.setBrush(bgColor);
    // 圆角半径为高度的一半，形成完美的胶囊形状
    painter.drawRoundedRect(bgRect, height() / 2.0, height() / 2.0);

    // 2. 绘制滑动的白色圆块
    qreal margin = 3.0;
    qreal knobRadius = (height() - margin * 2) / 2.0;
    qreal minX = margin + knobRadius;
    qreal maxX = width() - margin - knobRadius;
    qreal currentX = minX + (maxX - minX) * position_;

    painter.setBrush(QColor(NFTheme::kBgPanel));
    painter.drawEllipse(QPointF(currentX, height() / 2.0), knobRadius, knobRadius);
}

void NFSwitch::mouseReleaseEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        setOn(!isOn_);
    }
}
