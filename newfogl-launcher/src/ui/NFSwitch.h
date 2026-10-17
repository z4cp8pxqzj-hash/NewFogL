#pragma once

#include <QWidget>
#include <QPropertyAnimation>

/**
 * NFSwitch.h - 纯自绘滑动开关
 *
 * 文档依据：UI 高度自定义规范
 *
 * 职责：
 *   · 完全通过 QPainter 绘制胶囊背景和圆形滑块
 *   · 提供点击切换状态，并带有平滑的滑动动画
 *   · 发射 toggled 信号供外部捕获状态变更
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFSwitch : public QWidget {
    Q_OBJECT
    Q_PROPERTY(qreal position READ position WRITE setPosition)

public:
    /**
     * 构造函数
     *
     * @param parent 父窗口指针
     */
    explicit NFSwitch(QWidget *parent = nullptr);

    /**
     * 获取当前是否开启
     *
     * @return 开启返回 true
     */
    bool isOn() const;

    /**
     * 设置开关状态
     *
     * @param on 是否开启
     * @param animated 是否使用动画过渡
     */
    void setOn(bool on, bool animated = true);

    /**
     * 读取滑块位置（供动画系统使用）
     */
    qreal position() const;

    /**
     * 设置滑块位置（供动画系统使用）
     */
    void setPosition(qreal pos);

signals:
    /**
     * 状态切换信号
     *
     * @param on 当前状态
     */
    void toggled(bool on);

protected:
    void paintEvent(QPaintEvent *event) override;
    void mouseReleaseEvent(QMouseEvent *event) override;

private:
    bool isOn_;
    qreal position_; // 0.0 表示左侧（关），1.0 表示右侧（开）
    QPropertyAnimation *anim_;
};