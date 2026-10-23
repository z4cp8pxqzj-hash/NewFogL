#pragma once

#include <QWidget>
#include <QPlainTextEdit>
#include <QPushButton>
#include <QLabel>

class QProgressBar;

/**
 * LogPanel.h - 右侧日志输出面板
 *
 * 职责：
 *   · 展示加载器和游戏运行日志
 *   · 启动期间在顶部展示进度条、当前阶段与随机提示
 *   · 提供自动滚动功能
 *   · 提供右上角的一键清除日志功能
 *
 * 不负责：
 *   · 解析日志内容（由 LogForwarder 负责）
 *   · 启动流程本身（由 LaunchFlow 负责）
 *
 * @author NewFogL
 * @since 1.0.0
 */
class LogPanel : public QWidget {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父窗口指针
     */
    explicit LogPanel(QWidget *parent = nullptr);

    /**
     * 切换启动状态区
     *
     * @param running        是否处于启动中
     * @param instanceName   要启动的实例名
     */
    void setLaunching(bool running, const QString& instanceName = QString());

    /**
     * 更新启动进度
     *
     * @param percent 百分比；小于 0 表示不确定进度
     * @param stage   当前阶段文字
     */
    void setLaunchProgress(int percent, const QString& stage);

public slots:
    /**
     * 追加日志到面板
     *
     * @param text 要追加的日志文本
     */
    void appendLog(const QString& text);

private:
    /**
     * 初始化界面布局
     */
    void setupUi();

    /**
     * 加载 QSS 样式表
     */
    void setupStyle();

    /**
     * 随机取一条启动提示
     *
     * @return 提示文本
     */
    static QString randomTip();

    QPlainTextEdit *logArea_;     // 核心日志展示控件
    QPushButton *btnClear_;       // 清除日志按钮

    QWidget      *launchPanel_;   // 启动状态区
    QLabel       *launchTitle_;   // "正在启动游戏"
    QLabel       *launchStage_;   // 当前阶段
    QLabel       *launchPercent_; // 百分比
    QLabel       *launchTip_;     // 随机提示
    QProgressBar *launchBar_;     // 进度条
};