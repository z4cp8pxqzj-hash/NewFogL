#include "NFButton.h"
#include "NFTheme.h"

/**
 * NFButton.cpp - 纯自绘按钮实现
 *
 * 职责：
 *   · paintEvent 按样式枚举选出一组配色（底色 / 边框 / 文字）后绘制
 *   · 统一风格：浅灰底 + 1px 细边 + 小圆角 + 深色文字
 *   · 悬停加深底色，按下再深一档
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · 禁用态整体降饱和，避免"看着可用实际点不动"
 *
 * @author NewFogL
 * @since 1.0.0
 */
NFButton::NFButton(const QString& text, QWidget *parent) 
    : QWidget(parent), text_(text) {
    setCursor(Qt::PointingHandCursor);
    setAttribute(Qt::WA_Hover);
    // 默认不固定大小，由布局控制
    setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
}

void NFButton::setText(const QString& text) {
    text_ = text;
    update();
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

void NFButton::setStyleType(StyleType type) {
    styleType_ = type;
    update();
}

void NFButton::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);
    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    QRect rect = this->rect();
    
    QColor bgColor     = QColor(NFTheme::kBgControl);
    QColor textColor   = QColor(NFTheme::kTextStrong);
    QColor borderColor = QColor(NFTheme::kBorderOutline);

    if (!isEnabled()) {
        // 禁用态：底色更浅、边框更淡、文字发灰
        bgColor     = QColor(NFTheme::kBgDisabled);
        textColor   = QColor(NFTheme::kTextDisabled);
        borderColor = QColor(NFTheme::kBorderDisabled);
    } else {
        switch (styleType_) {
            case StyleType::Primary:
                // 主色三态：按下最深、悬停居中、常态最亮
                bgColor = isPressed_ ? QColor(NFTheme::kAccentPress)
                                     : (isHovered_ ? QColor(NFTheme::kAccentHover)
                                                   : QColor(NFTheme::kAccent));
                textColor   = QColor(NFTheme::kTextOnAccent);
                borderColor = bgColor;
                break;
            case StyleType::Outline:
                // 描边样式：边框较深
                bgColor = isPressed_ ? QColor(NFTheme::kBgControlPress)
                                     : (isHovered_ ? QColor(NFTheme::kBgControlHover)
                                                   : QColor(NFTheme::kBgControl));
                textColor   = QColor(NFTheme::kTextStrong);
                borderColor = isHovered_ ? QColor(NFTheme::kBorderOutlineHover)
                                         : QColor(NFTheme::kBorderOutline);
                break;
            case StyleType::Danger:
                // 危险：底色同款，边框与文字用压抑的红
                bgColor = isPressed_ ? QColor(NFTheme::kBgDangerPress)
                                     : (isHovered_ ? QColor(NFTheme::kBgDangerHover)
                                                   : QColor(NFTheme::kBgControl));
                textColor   = QColor(NFTheme::kDanger);
                borderColor = QColor(NFTheme::kDanger);
                break;
            case StyleType::Normal:
            default:
                // 普通样式：同款底色，边框略浅
                bgColor = isPressed_ ? QColor(NFTheme::kBgControlPress)
                                     : (isHovered_ ? QColor(NFTheme::kBgControlHover)
                                                   : QColor(NFTheme::kBgControl));
                textColor   = QColor(NFTheme::kTextStrong);
                borderColor = isHovered_ ? QColor(NFTheme::kBorderControlHover)
                                         : QColor(NFTheme::kBorderControl);
                break;
        }
    }

    painter.setPen(QPen(borderColor, 1));
    painter.setBrush(bgColor);
    painter.drawRoundedRect(rect.adjusted(0, 0, -1, -1), borderRadius_, borderRadius_);

    painter.setPen(textColor);
    QFont font = painter.font();
    font.setPixelSize(fontSize_);
    font.setBold(styleType_ == StyleType::Primary || styleType_ == StyleType::Danger);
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