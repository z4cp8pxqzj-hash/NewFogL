#include "LogPanel.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QScrollBar>
#include <QProgressBar>
#include <QTimer>
#include <QRandomGenerator>
#include <QDesktopServices>
#include <QUrl>
#include <QDir>
#include "NFTheme.h"
#include "core/PathResolver.h"

/**
 * LogPanel.cpp - 右侧日志输出面板实现
 *
 * 职责：
 *   · 构建白底日志控制台
 *   · 增加顶部操作栏和清除按钮
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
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
    
    btnOpenFolder_ = new QPushButton("打开日志文件夹", this);
    btnOpenFolder_->setObjectName("btnOpenFolder");
    btnOpenFolder_->setFixedSize(110, 24);
    btnOpenFolder_->setCursor(Qt::PointingHandCursor);

    btnClear_ = new QPushButton("清除日志", this);
    btnClear_->setObjectName("btnClear");
    btnClear_->setFixedSize(70, 24);
    btnClear_->setCursor(Qt::PointingHandCursor);

    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    topLayout->addWidget(btnOpenFolder_);
    topLayout->addSpacing(8);
    topLayout->addWidget(btnClear_);
    mainLayout->addLayout(topLayout);

    // ===== 启动状态区（默认隐藏）=====
    launchPanel_ = new QWidget(this);
    launchPanel_->setObjectName("launchPanel");
    auto *launchLayout = new QVBoxLayout(launchPanel_);
    launchLayout->setContentsMargins(12, 10, 12, 10);
    launchLayout->setSpacing(6);

    auto *headRow = new QHBoxLayout();
    launchTitle_ = new QLabel("正在启动游戏", launchPanel_);
    launchTitle_->setObjectName("launchTitle");
    launchStage_ = new QLabel("初始化", launchPanel_);
    launchStage_->setObjectName("launchStage");
    launchPercent_ = new QLabel("", launchPanel_);
    launchPercent_->setObjectName("launchPercent");

    headRow->addWidget(launchTitle_);
    headRow->addSpacing(10);
    headRow->addWidget(launchStage_);
    headRow->addStretch();
    headRow->addWidget(launchPercent_);
    launchLayout->addLayout(headRow);

    launchBar_ = new QProgressBar(launchPanel_);
    launchBar_->setObjectName("launchBar");
    launchBar_->setTextVisible(false);
    launchBar_->setFixedHeight(6);
    launchBar_->setRange(0, 0);
    launchLayout->addWidget(launchBar_);

    launchTip_ = new QLabel(launchPanel_);
    launchTip_->setObjectName("launchTip");
    launchTip_->setWordWrap(true);
    launchLayout->addWidget(launchTip_);

    launchPanel_->hide();
    mainLayout->addWidget(launchPanel_);

    // ===== 日志文本框 =====
    logArea_ = new QPlainTextEdit(this);
    logArea_->setReadOnly(true);
    // 长时间挂机时日志会无限增长，保留最近 5000 行足够回溯，又不会占满内存
    logArea_->setMaximumBlockCount(5000);
    logArea_->appendPlainText("日志面板就绪...");
    mainLayout->addWidget(logArea_);

    // 打开日志文件夹：目录不存在时先建出来，避免资源管理器报错
    connect(btnOpenFolder_, &QPushButton::clicked, this, []() {
        const QString logsDir =
            QString::fromStdString(NewFogL::PathResolver::getLogsDir());
        QDir().mkpath(logsDir);
        QDesktopServices::openUrl(QUrl::fromLocalFile(logsDir));
    });

    // 绑定清除事件：清空后重新跟随最新日志
    connect(btnClear_, &QPushButton::clicked, this, [this]() {
        logArea_->clear();
        stickToBottom_ = true;
    });

    // 用户手动滚动时记录是否还贴着底部；回到底部附近就恢复跟随
    connect(logArea_->verticalScrollBar(), &QScrollBar::valueChanged,
            this, [this](int value) {
                QScrollBar *bar = logArea_->verticalScrollBar();
                stickToBottom_ = value >= bar->maximum() - 4;
            });

    // 内容或视口变化导致滚动范围更新时，跟随状态下重新贴到底部；
    // 这一步解决"追加时最大值还是旧值，导致停在半中间"的问题
    connect(logArea_->verticalScrollBar(), &QScrollBar::rangeChanged,
            this, [this](int, int max) {
                if (stickToBottom_) {
                    logArea_->verticalScrollBar()->setValue(max);
                }
            });
}

void LogPanel::appendLog(const QString& text) {
    logArea_->appendPlainText(text);

    if (stickToBottom_) {
        scrollToBottom();
    }
}

void LogPanel::scrollToBottom() {
    QScrollBar *bar = logArea_->verticalScrollBar();
    bar->setValue(bar->maximum());

    // 刚追加文本时 QPlainTextEdit 的布局可能还没完成，下一轮事件循环再贴一次；
    // 高频日志只排一次，避免堆积大量 0ms 定时器
    if (pendingScroll_) return;
    pendingScroll_ = true;

    QTimer::singleShot(0, this, [this]() {
        pendingScroll_ = false;
        if (!stickToBottom_) return;
        QScrollBar *inner = logArea_->verticalScrollBar();
        inner->setValue(inner->maximum());
    });
}

void LogPanel::setLaunching(bool running, const QString& instanceName) {
    if (!launchPanel_) return;

    launchPanel_->setVisible(running);
    if (!running) {
        launchBar_->setRange(0, 100);
        launchBar_->setValue(0);
        launchPercent_->clear();
        return;
    }

    launchTitle_->setText(instanceName.isEmpty()
                              ? "正在启动游戏"
                              : "正在启动 " + instanceName);
    launchStage_->setText("初始化");
    launchStage_->setToolTip(QString());
    launchPercent_->clear();

    // 没有真实进度时用忙碌动画，避免伪造百分比
    launchBar_->setRange(0, 0);
    launchTip_->setText(randomTip());
}

void LogPanel::setLaunchProgress(int percent, const QString& stage) {
    if (!launchPanel_) return;

    if (!stage.isEmpty()) {
        // 阶段文字可能带长路径，超宽会把标题挤走，超出部分省略并放进提示
        const int avail = qMax(80, launchPanel_->width() / 2);
        launchStage_->setText(
            launchStage_->fontMetrics().elidedText(stage, Qt::ElideRight, avail));
        launchStage_->setToolTip(stage);
    }

    if (percent < 0) {
        launchBar_->setRange(0, 0);
        launchPercent_->clear();
        return;
    }

    launchBar_->setRange(0, 100);
    launchBar_->setValue(percent);
    launchPercent_->setText(QString("%1 %").arg(percent));
}

QString LogPanel::randomTip() {
    static const char* kTips[] = {
        "启动前会先做静态预检，冲突未通过不会进入游戏。",
        "首次启动需要从官方源补全文件，耗时取决于网络状况。",
        "存档建议定期备份，实验版本可能随时调整。",
        "Mod 数量较多时，扫描与预检会明显变慢。",
        "更换 Java 版本后，建议重新检查一次启动参数。",
        "启动失败时先看日志最后几行，通常已经写明原因。"
    };

    const int count = static_cast<int>(sizeof(kTips) / sizeof(kTips[0]));
    const int index = QRandomGenerator::global()->bounded(count);
    return QString::fromUtf8(kTips[index]);
}

void LogPanel::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        LogPanel {
            background-color: @logBg;
            border-bottom-right-radius: 8px;
        }
        
        /* 标题样式 */
        QLabel#logTitle {
            color: @textPrimary;
            font-size: 14px;
            font-weight: bold;
        }

        /* 启动状态区 */
        QWidget#launchPanel {
            background-color: @launchPanelBg;
            border: 1px solid @borderSoft;
            border-radius: 6px;
        }
        QLabel#launchTitle {
            color: @textPrimary;
            font-size: 13px;
            font-weight: bold;
        }
        QLabel#launchStage   { color: @textSecondary; font-size: 12px; }
        QLabel#launchPercent { color: @accent; font-size: 12px; font-weight: bold; }
        QLabel#launchTip     { color: @textMuted; font-size: 11px; }
        QProgressBar#launchBar {
            background-color: @bgControl;
            border: none;
            border-radius: 3px;
        }
        QProgressBar#launchBar::chunk {
            background-color: @accent;
            border-radius: 3px;
        }
        
        /* 日志操作按钮：极简扁平风 */
        QPushButton#btnClear, QPushButton#btnOpenFolder {
            background-color: transparent;
            color: @textMuted;
            border: 1px solid @borderSoft;
            border-radius: 4px;
            font-size: 12px;
        }
        QPushButton#btnClear:hover {
            background-color: @bgControl;
            color: @closeHover;           /* 悬停时文字变闷红，提示有清空破坏性 */
            border: 1px solid @borderDangerSoft;
        }
        QPushButton#btnOpenFolder:hover {
            background-color: @bgControl;
            color: @textPrimary;
            border: 1px solid @borderInput;
        }
        QPushButton#btnClear:pressed {
            background-color: @bgDangerSoftPress;
        }
        QPushButton#btnOpenFolder:pressed {
            background-color: @bgControl;
            border: 1px solid @borderInput;
        }
        
        /* 文本框 */
        QPlainTextEdit {
            background-color: @logAreaBg;
            color: @textPrimary;
            border: 1px solid @borderSoft;
            border-radius: 6px;
            font-family: 'Cascadia Code', 'Cascadia Mono', Consolas, monospace;
            font-size: 13px;
            padding: 12px;
            selection-background-color: @accent;
            selection-color: @textOnAccent;
        }
    )"));
}