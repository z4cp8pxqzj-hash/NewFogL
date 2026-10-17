#pragma once

#include <QWidget>

/**
 * FramelessWindow - 无边框窗口基类
 *
 * 文档依据：11 UI设计文档 三、自绘标题栏
 *
 * 职责：
 *   · 去掉系统标题栏
 *   · 提供圆角背景所需的透明属性
 *   · 实现鼠标拖拽移动窗口
 */
class FramelessWindow : public QWidget {
    Q_OBJECT

public:
    explicit FramelessWindow(QWidget *parent = nullptr);

protected:
    // 拦截鼠标事件实现拖拽
    void mousePressEvent(QMouseEvent *event) override;
    void mouseMoveEvent(QMouseEvent *event) override;
    void mouseReleaseEvent(QMouseEvent *event) override;

private:
    bool dragging_;
    QPoint dragPosition_;
};