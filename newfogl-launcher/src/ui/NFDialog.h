#pragma once

#include <QDialog>
#include <QLabel>
#include <QLineEdit>

class NFButton;

/**
 * NFDialog.h - 纯自绘通用弹窗
 *
 * 文档依据：UI 高度自定义规范
 *
 * 职责：
 *   · 抛弃系统原生弹窗，利用 QPainter 绘制圆角背景和标题
 *   · 支持提示信息和简单的文本输入
 *   · 提供确定和取消的回调
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFDialog : public QDialog {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param title 弹窗标题
     * @param message 弹窗正文提示
     * @param isInput 是否包含输入框
     * @param parent 父窗口
     */
    NFDialog(const QString& title, const QString& message, bool isInput = false, QWidget *parent = nullptr);

    /**
     * 获取输入框的文本
     *
     * @return 用户输入的内容；如果未开启输入框则返回空字符串
     */
    QString getInputText() const;

protected:
    void paintEvent(QPaintEvent *event) override;
    void mousePressEvent(QMouseEvent *event) override;
    void mouseMoveEvent(QMouseEvent *event) override;

private:
    QString title_;
    QString message_;
    bool isInput_;
    QLineEdit *inputField_;
    
    // 用于自绘拖拽
    bool dragging_;
    QPoint dragPosition_;
};