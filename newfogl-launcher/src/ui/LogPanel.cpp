#include "LogPanel.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QScrollBar>
#include <QProgressBar>
#include <QTimer>
#include <QRandomGenerator>
#include <QGraphicsOpacityEffect>
#include <QPropertyAnimation>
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

    // 提示文字单独挂淡入效果，切换时只让这一行变化，不牵动进度条
    tipEffect_ = new QGraphicsOpacityEffect(launchTip_);
    tipEffect_->setOpacity(1.0);
    launchTip_->setGraphicsEffect(tipEffect_);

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

    // 加载期间每 4 秒换一条提示，长启动过程不会一直停在同一句上
    tipTimer_ = new QTimer(this);
    tipTimer_->setInterval(4000);
    connect(tipTimer_, &QTimer::timeout, this, [this]() {
        showRandomTip(true);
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
        // 加载结束后停掉轮换，面板已隐藏，继续空转没有意义
        tipTimer_->stop();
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
    showRandomTip(false);
    tipTimer_->start();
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

    // 负值表示只刷新阶段文字（例如预计时间），进度条保持当前状态；
    // 真正的百分比由加载器阶段与 PROGRESS 行驱动
    if (percent < 0) {
        return;
    }

    launchBar_->setRange(0, 100);
    launchBar_->setValue(percent);
    launchPercent_->setText(QString("%1 %").arg(percent));
}

void LogPanel::showRandomTip(bool animate) {
    static const char* kTips[] = {
        "启动前会先做静态预检，冲突未通过不会进入游戏。",
        "首次启动需要从官方源补全文件，耗时取决于网络状况。",
        "存档建议定期备份，实验版本可能随时调整。",
        "Mod 数量较多时，扫描与预检会明显变慢。",
        "更换 Java 版本后，建议重新检查一次启动参数。",
        "启动失败时先看日志最后几行，通常已经写明原因。",
        "启动器卡住时先看任务管理器，确认是扫描阶段还是下载阶段。",
        "mods 文件夹里不要放非 jar 文件，扫描时会判定为无效内容。",
        "同一个 mod 的多个版本只留一个，预检会直接拦下多版本。",
        "Forge 和 Fabric 的 mod 不能混放，加载器归属不对会装不上。",
        "前置 mod 缺失时启动会失败，日志里会写明缺的是哪个 modId。",
        "整合包里的 jar-in-jar 依赖不需要单独解压出来。",
        "内存不是越大越好，超过物理内存一半反而容易卡顿。",
        "分配内存过大时，垃圾回收停顿会变长，帧数波动更明显。",
        "笔记本请确认游戏跑在独立显卡上，核显容易只有十几帧。",
        "显卡驱动过旧会出现渲染异常，更新后再复现一次。",
        "光影和资源包同时开高配，显存不足会直接崩到桌面。",
        "区块加载距离调低一档，通常比换 CPU 更能提升帧数。",
        "实体密集的区域卡顿属于正常现象，离开村庄就会恢复。",
        "长时间挂机后内存占用上涨，重启游戏比继续挂更稳。",
        "存档目录和游戏目录不要放在会被同步盘实时备份的位置。",
        "游戏运行时不要手动改 mods 文件夹，容易读到半个文件。",
        "移动实例目录后，实例里记录的绝对路径可能会失效。",
        "把实例放在中文或带空格的路径下，个别 mod 会读取失败。",
        "机械硬盘上启动慢是正常的，换固态能明显缩短加载时间。",
        "磁盘剩余空间不足 2 GB 时，解压运行环境会失败。",
        "运行环境第一次释放需要时间，之后启动会快很多。",
        "Java 版本不匹配时报错通常提到 UnsupportedClassVersion。",
        "游戏本体用 17，加载器用 21，两者不要互换。",
        "自定义 Java 路径时，请确认选的是 java.exe 而不是 javaw.exe。",
        "64 位系统请用 64 位 Java，32 位无法分配大内存。",
        "路径里有反斜杠时，配置里要写成双反斜杠或正斜杠。",
        "修改 Java 参数后建议重启启动器，旧进程不会自动重读配置。",
        "启动器还在托盘里运行时，覆盖 exe 会提示文件被占用。",
        "关闭启动器后如果 java.exe 还在，任务管理器里结束它。",
        "游戏异常退出后先看退出码，再决定要不要看完整日志。",
        "崩溃日志里的第一段 Caused by 通常才是真正原因。",
        "只贴最后几行往往看不出问题，附上完整日志更快定位。",
        "反馈问题请说明加载器类型、mod 数量和 Java 版本。",
        "日志里出现 Mixin 报错时，多半是某个 mod 改写了同一个类。",
        "两个 mod 改同一个方法会互相覆盖，只能二选一。",
        "报错提到 NoSuchMethodError 时，通常是版本不配套。",
        "报错提到 ClassNotFoundException，通常是前置库没装上。",
        "报错提到 DuplicateMods，说明同一个 modId 出现了两份。",
        "报错提到 InvalidCredentials，多半是登录令牌过期。",
        "正版登录失败不代表不能进游戏，部分功能会受限。",
        "离线模式下的用户名不要带空格和特殊符号。",
        "切换账号后建议重启启动器，避免沿用旧令牌。",
        "系统时间偏差过大时，正版登录会直接失败。",
        "公司或校园网限制端口时，登录和下载都会变慢。",
        "代理软件开着时，官方源下载可能出现证书错误。",
        "下载中断后重试即可，已完成的文件不会重复下载。",
        "网络不稳定时优先选择高峰之外的时间段。",
        "防火墙拦截 java.exe 时，表现为连不上验证服务器。",
        "杀毒软件误报常见于新构建的 jar，加入信任即可。",
        "被隔离的文件要恢复后重新导入，否则 mod 会一直缺失。",
        "游戏目录被设为只读时，部署阶段会写入失败。",
        "以管理员身份运行可以绕过部分目录权限问题。",
        "多个启动器同时打开时，可能互相覆盖同一个实例配置。",
        "实例名重复不影响运行，但导出时容易认错。",
        "导出整合包前先确认 mods 文件夹里没有多余文件。",
        "导出的包在别人机器上首次启动同样需要补全文件。",
        "分享实例时请一并说明需要多少内存。",
        "备份存档时连 level.dat 一起复制，只拷 region 会缺信息。",
        "手动删存档前先退出游戏，运行中删除可能损坏数据。",
        "定期备份整合包配置，更新 mod 后回退会方便很多。",
        "全屏切换用游戏内快捷键，不要直接改窗口大小。",
        "高刷新率屏幕建议在显卡面板里单独为 Java 设置。",
        "输入法在游戏内卡住时，切到英文键盘再试一次。",
        "多显示器下拖动窗口会重置分辨率，重开游戏即可。",
        "DPI 缩放设为 125% 以上时，部分界面文字会发虚。",
        "系统字体缺失会导致界面文字变成方块，换默认字体。",
        "游戏内字体渲染异常时，先关闭光影再判断。",
        "打开垂直同步会增加延迟，竞技向玩法建议关闭。",
        "帧数被锁在 60 时，检查是不是开了垂直同步或省电模式。",
        "笔记本省电模式会把帧数压得很低，插电后再试。",
        "休眠唤醒后游戏容易卡死，建议直接重开。",
        "系统更新后显卡驱动可能需要重新安装。",
        "OpenGL 版本过低时，新版光影会直接拒绝加载。",
        "Sodium 和 OptiFine 同时装会冲突，只能选一个。",
        "装光影前先确认 mod 列表里已有对应加载器的光影支持。",
        "资源包过大时，加载阶段会占用大量内存。",
        "高清材质包需要更多显存，8 GB 以下建议用原版材质。",
        "模组更新后记得看更新说明，有些会改配置格式。",
        "配置文件里的旧键名不会自动迁移，删除后重新生成更稳。",
        "改配置前先备份，写错一个括号就可能整份失效。",
        "Forge 的配置在 config 目录，Fabric 多数也在同一处。",
        "NeoForge 的 mod 不能直接放到 Forge 实例里使用。",
        "Fabric 的 mod 通常依赖 Fabric API，缺了会启动失败。",
        "加载器版本和游戏版本必须对应，跨版本安装会报错。",
        "安装器需要完整的 Java 环境，精简运行环境跑不起来。",
        "安装过程不要关闭命令行窗口，中断后要重新安装。",
        "安装完成后 versions 目录里会多出一个带加载器的版本。",
        "沙盒规划是为了让不同加载器的 mod 互不干扰。",
        "三个加载器的 mod 目前不能放进同一个实例。",
        "模组数量超过一百时，扫描阶段耗时会翻倍。",
        "启动前的预检不做实际运行测试，只按元数据判断。",
        "预检拦下的问题不会在游戏里自动修复。",
        "同一 modId 的 Forge 版和 Fabric 版不能共存。",
        "缝合怪 mod 会被预检直接拒绝，不要尝试强行放入。",
        "mods 目录里的子文件夹不会被扫描，请平铺放置。",
        "jar 文件名带空格不影响加载，但排查时容易看错。",
        "改完 mod 列表后重新启动一次，热加载不在支持范围内。",
        "启动时间过长时，先看进度条停在哪一个阶段。",
        "进度条停在部署阶段，多半是磁盘写入慢或被杀毒扫描。",
        "遇到反复失败，先删掉缓存目录再启动一次。"
    };

    const int count = static_cast<int>(sizeof(kTips) / sizeof(kTips[0]));
    if (count <= 0) {
        return;
    }

    int index = QRandomGenerator::global()->bounded(count);
    // 只有一条时只能重复；否则跳过上一条，避免连续两次显示同一句
    if (count > 1 && index == lastTipIndex_) {
        index = (index + 1) % count;
    }
    lastTipIndex_ = index;
    launchTip_->setText(QString::fromUtf8(kTips[index]));

    if (!animate || tipEffect_ == nullptr) {
        return;
    }

    // 200 毫秒淡入；轮换间隔远长于动画时长，不存在重入
    auto *fade = new QPropertyAnimation(tipEffect_, "opacity", tipEffect_);
    fade->setDuration(200);
    fade->setStartValue(0.0);
    fade->setEndValue(1.0);
    fade->start(QAbstractAnimation::DeleteWhenStopped);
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