#pragma once

#include <QWidget>
#include <QPlainTextEdit>
#include <QPushButton>
#include <QLabel> // 补充 QLabel 头文件

/**
 * LogPanel.h - 右侧日志输出面板
 *
 * 文档依据：11 UI设计文档 五、右栏
 *
 * 职责：
 *   · 展示加载器和游戏运行日志
 *   · 提供自动滚动功能
 *   · 提供右上角的一键清除日志功能
 *
 * 不负责：
 *   · 解析日志内容（由 LogForwarder 负责）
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
    
    QPlainTextEdit *logArea_;     // 核心日志展示控件
    QPushButton *btnClear_;       // 清除日志按钮
};