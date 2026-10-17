#pragma once

#include <QWidget>
#include <QPushButton>
#include <QPainter>
#include <QMouseEvent>

/**
 * NFButton.h - 纯自绘按钮
 *
 * 文档依据：UI 高度自定义规范
 *
 * 职责：
 *   · 抛弃系统 QSS，完全通过 QPainter 绘制背景、边框与文字
 *   · 支持普通、主色、危险、描边等样式
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFButton : public QWidget {
    Q_OBJECT

public:
    /**
     * 按钮样式枚举
     */
    enum class StyleType {
        Primary,  // 主色（蓝底白字）
        Normal,   // 普通（透明背景）
        Outline,  // 描边（白底黑框黑字）
        Danger    // 危险（白底红框红字）
    };

    explicit NFButton(const QString& text, QWidget *parent = nullptr);

    void setFontSize(int size);
    void setFixedHeight(int h);
    void setBorderRadius(int radius);
    void setStyleType(StyleType type);

signals:
    void clicked();

protected:
    void paintEvent(QPaintEvent *event) override;
    void mousePressEvent(QMouseEvent *event) override;
    void mouseReleaseEvent(QMouseEvent *event) override;
    void enterEvent(QEnterEvent *event) override;
    void leaveEvent(QEvent *event) override;

private:
    QString text_;
    int fontSize_ = 13;
    int borderRadius_ = 4;
    StyleType styleType_ = StyleType::Normal;
    
    bool isHovered_ = false;
    bool isPressed_ = false;
};