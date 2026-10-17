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
 *   · 手写处理 Hover 和 Pressed 状态
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFButton : public QWidget {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param text 按钮文字
     * @param parent 父窗口指针
     */
    explicit NFButton(const QString& text, QWidget *parent = nullptr);

    /**
     * 设置按钮字体大小
     *
     * @param size 像素大小
     */
    void setFontSize(int size);

    /**
     * 设置按钮固定高度
     *
     * @param h 高度
     */
    void setFixedHeight(int h);

    /**
     * 设置按钮是否为圆角样式
     *
     * @param radius 圆角半径
     */
    void setBorderRadius(int radius);

    /**
     * 设置是否为主要按钮（影响默认配色）
     *
     * @param isPrimary 是否主要按钮
     */
    void setPrimary(bool isPrimary);

signals:
    /**
     * 点击信号
     */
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
    bool isPrimary_ = false;
    
    bool isHovered_ = false;
    bool isPressed_ = false;
};