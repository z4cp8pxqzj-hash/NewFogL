#pragma once

#include <QWidget>
#include <QPlainTextEdit>
#include <QPushButton>
#include <QLabel>

class QProgressBar;
class QTimer;
class QGraphicsOpacityEffect;

/**
 * LogPanel.h - 右侧日志输出面板
 *
 * 职责：
 *   · 展示加载器和游戏运行日志
 *   · 启动期间在顶部展示进度条、当前阶段与随机提示
 *   · 提供自动滚动功能
 *   · 提供右上角的一键清除日志功能
 *   · 提供打开日志文件夹的入口，方便用户直接查看落盘日志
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
     * 显示一条随机启动提示
     *
     * 说明：
     *   · 加载期间由定时器反复调用，每次都换一条，尽量不与上一条重复
     *   · 淡入只作用于提示文字，不影响进度条与阶段文字
     *
     * @param animate 是否播放淡入动画
     */
    void showRandomTip(bool animate);

    /**
     * 滚动到日志底部
     *
     * 说明：
     *   · 追加文本时文档布局可能还没完成，滚动条最大值是旧值，
     *     因此立即滚一次，并在下一轮事件循环再补一次
     */
    void scrollToBottom();

    QPlainTextEdit *logArea_;     // 核心日志展示控件
    QPushButton *btnOpenFolder_;  // 打开日志文件夹按钮
    QPushButton *btnClear_;       // 清除日志按钮

    // 是否跟随最新日志：用户往上翻看历史时置 false，回到底部后恢复
    bool stickToBottom_ = true;

    // 是否已排入一次延迟贴底，避免高频日志堆积大量 0ms 定时器
    bool pendingScroll_ = false;

    QWidget      *launchPanel_;   // 启动状态区
    QLabel       *launchTitle_;   // "正在启动游戏"
    QLabel       *launchStage_;   // 当前阶段
    QLabel       *launchPercent_; // 百分比
    QLabel       *launchTip_;     // 随机提示
    QProgressBar *launchBar_;     // 进度条

    QTimer *tipTimer_ = nullptr;                  // 提示轮换定时器
    QGraphicsOpacityEffect *tipEffect_ = nullptr; // 提示文字淡入效果
    int lastTipIndex_ = -1;                       // 上一条提示下标，用于避免连续重复
};