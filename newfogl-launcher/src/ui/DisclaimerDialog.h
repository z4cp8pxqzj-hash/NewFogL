#pragma once

#include <QDialog>
#include <QPoint>
#include <QString>

class QTextBrowser;
class QTimer;
class NFButton;

/**
 * DisclaimerDialog.h - 条款弹窗
 *
 * 职责：
 *   · 展示完整的项目声明与风险条款（关键词红色加粗）
 *   · 倒计时结束后才允许点击"同意并继续"
 *   · 供设置页的「实验性功能」勾选前调用
 *
 * 不负责：
 *   · 启动时覆盖日志区的条款页（由 DisclaimerPanel 负责）
 *
 * 依赖：
 *   · NFButton / NFTheme
 *
 * 被依赖：
 *   · SettingsPage - 勾选实验性功能前弹出
 *
 * @author NewFogL
 * @since 1.0.0
 */
class DisclaimerDialog : public QDialog {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param seconds 强制停留秒数
     * @param parent  父窗口
     */
    explicit DisclaimerDialog(int seconds = 15, QWidget* parent = nullptr);

    /**
     * 生成条款富文本（关键词红色加粗）
     *
     * 启动条款页与弹窗共用这一份文本，避免两处内容不一致
     *
     * @return HTML 字符串
     */
    static QString buildHtml();

protected:
    void paintEvent(QPaintEvent* event) override;
    void mousePressEvent(QMouseEvent* event) override;
    void mouseMoveEvent(QMouseEvent* event) override;
    void closeEvent(QCloseEvent* event) override;

private:
    /**
     * 按剩余秒数刷新同意按钮的可用状态与文字
     */
    void updateAgreeButton();

    QTextBrowser* text_     = nullptr;
    NFButton*     btnAgree_ = nullptr;
    QTimer*       timer_    = nullptr;

    int    remainSeconds_ = 15;     // 强制停留剩余秒数
    bool   dragging_      = false;  // 无边框拖拽
    QPoint dragPosition_;
};