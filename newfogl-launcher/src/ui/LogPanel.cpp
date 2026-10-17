#include "LogPanel.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QScrollBar>

/**
 * LogPanel.cpp - 右侧日志输出面板实现
 *
 * 文档依据：11 UI设计文档 五、右栏
 *
 * 职责：
 *   · 构建白底日志控制台
 *   · 增加顶部操作栏和清除按钮
 *
 * @author NewFogL
 * @since 1.0.0
 */
LogPanel::LogPanel(QWidget *parent) : QWidget(parent) {
    setAttribute(Qt::WA_StyledBackground, true);
    setupUi();
    setupStyle();
}

void LogPanel::setupUi() {
    auto *mainLayout = new QVBoxLayout(this);
    mainLayout->setContentsMargins(20, 15, 20, 20);
    mainLayout->setSpacing(10);

    // ===== 顶部操作栏 =====
    auto *topLayout = new QHBoxLayout();
    
    auto *titleLabel = new QLabel("运行日志", this);
    titleLabel->setObjectName("logTitle");
    
    btnClear_ = new QPushButton("清除日志", this);
    btnClear_->setObjectName("btnClear");
    btnClear_->setFixedSize(70, 24);
    btnClear_->setCursor(Qt::PointingHandCursor);

    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    topLayout->addWidget(btnClear_);
    mainLayout->addLayout(topLayout);

    // ===== 日志文本框 =====
    logArea_ = new QPlainTextEdit(this);
    logArea_->setReadOnly(true);
    logArea_->appendPlainText("日志面板就绪...");
    mainLayout->addWidget(logArea_);

    // 绑定清除事件
    connect(btnClear_, &QPushButton::clicked, logArea_, &QPlainTextEdit::clear);
}

void LogPanel::appendLog(const QString& text) {
    logArea_->appendPlainText(text);
    // 自动滚动到底部
    logArea_->verticalScrollBar()->setValue(logArea_->verticalScrollBar()->maximum());
}

void LogPanel::setupStyle() {
    this->setStyleSheet(R"(
        LogPanel {
            background-color: #FFFFFF;
            border-bottom-right-radius: 8px;
        }
        
        /* 标题样式 */
        QLabel#logTitle {
            color: #333333;
            font-size: 14px;
            font-weight: bold;
        }
        
        /* 清除按钮：极简扁平风 */
        QPushButton#btnClear {
            background-color: transparent;
            color: #999999;
            border: 1px solid #EAEAEA;
            border-radius: 4px;
            font-size: 12px;
        }
        QPushButton#btnClear:hover {
            background-color: #F5F5F5;
            color: #E81123; /* 悬停时文字变红，提示有清空破坏性 */
            border: 1px solid #FFC0C0;
        }
        QPushButton#btnClear:pressed {
            background-color: #FFEBEB;
        }
        
        /* 文本框 */
        QPlainTextEdit {
            background-color: #F8F9FA; 
            color: #333333;
            border: 1px solid #EAEAEA;
            border-radius: 6px;
            font-family: 'Cascadia Code', 'Cascadia Mono', Consolas, monospace;
            font-size: 13px;
            padding: 12px;
            selection-background-color: #2C74F1;
            selection-color: #FFFFFF;
        }
    )");
}