#pragma once

#include <QWidget>
#include <QPoint>

/**
 * FramelessWindow - 无边框窗口基类
 *
 * 职责：
 *   · 去掉系统标题栏
 *   · 提供圆角背景所需的透明属性
 *   · 实现鼠标拖拽移动窗口
 *   · 通过 WM_NCHITTEST 实现四边与四角的拖拽缩放
 *   · 双击标题栏区域切换最大化
 *
 * 不负责：
 *   · 圆角遮罩（由子类 MainWindow 负责）
 *   · 标题栏内部布局（由子类负责）
 *
 * 说明：
 *   · 无边框窗口默认拿不到系统的缩放边框，只能自己回 WM_NCHITTEST
 *   · 标题栏高度按 48px 判定，与 MainWindow 的标题栏保持一致
 *
 * @author NewFogL
 * @since 1.0.0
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

    /**
     * 双击标题栏区域切换最大化
     *
     * @param event 鼠标双击事件
     */
    void mouseDoubleClickEvent(QMouseEvent *event) override;

    /**
     * 处理 WM_NCHITTEST，让窗口四边与四角可以拖拽缩放
     *
     * @param eventType 事件类型
     * @param message   原生消息
     * @param result    返回给系统的命中结果
     * @return 已处理返回 true
     */
    bool nativeEvent(const QByteArray &eventType, void *message, qintptr *result) override;

private:
    bool dragging_ = false;   // 是否正在拖拽移动
    QPoint dragOffset_;       // 鼠标按下点相对于窗口左上角的偏移

    static constexpr int kTitleBarHeight = 48;  // 标题栏高度，用于双击与最大化拖拽判定
    static constexpr int kResizeBorder   = 6;   // 可触发缩放的边缘厚度
};
