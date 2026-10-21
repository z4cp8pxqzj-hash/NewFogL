#pragma once

#include <QWidget>

class QTextBrowser;

/**
 * DisclaimerPanel.h - 启动时的条款页
 *
 * 职责：
 *   · 每次启动占据右侧日志区，展示完整条款
 *   · 点击"同意并继续"后发出 agreed()，由主窗口切回日志并解锁启动
 *
 * 不负责：
 *   · 设置页里勾选实验性功能时的弹窗（由 DisclaimerDialog 负责）
 *   · 条款文本本身的维护（统一取自 DisclaimerDialog::buildHtml）
 *
 * 依赖：
 *   · NFButton / NFTheme / DisclaimerDialog
 *
 * 被依赖：
 *   · MainWindow - 作为启动时的默认页面
 *
 * @author NewFogL
 * @since 1.0.0
 */
class DisclaimerPanel : public QWidget {
    Q_OBJECT

public:
    explicit DisclaimerPanel(QWidget* parent = nullptr);

signals:
    /**
     * 用户点击"同意并继续"时发射
     */
    void agreed();
};