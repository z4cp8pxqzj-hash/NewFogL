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
 *   · 统一为"浅灰底 + 1px 深灰细边"的朴素风格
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
        Normal,   // 普通（浅灰底，边框略浅）
        Outline,  // 描边（浅灰底，深灰细边）
        Danger    // 危险（浅灰底，红框红字）
    };

    explicit NFButton(const QString& text, QWidget *parent = nullptr);

    /**
     * 修改按钮显示的文字
     *
     * @param text 新文字
     */
    void setText(const QString& text);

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