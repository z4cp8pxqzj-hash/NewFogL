#include "SettingsPage.h"
#include <QDesktopServices>
#include <QUrl>
#include <QFileInfo>

#include <QCheckBox>
#include <QComboBox>
#include <QDir>
#include <QFileDialog>
#include <QFileInfo>
#include <QLineEdit>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QMouseEvent>
#include <QPainter>
#include <QRadioButton>
#include <QScrollArea>
#include <QSignalBlocker>
#include <QSlider>
#include <QStyle>
#include <QStyleOptionSlider>
#include <QTimer>
#include <QThread>
#include <QPointer>
#include <QMetaObject>
#include <QVBoxLayout>
#include <windows.h>

#include "NFButton.h"
#include "NFDialog.h"
#include "NFTheme.h"
#include "DisclaimerDialog.h"
#include "core/Config.h"
#include "core/PathResolver.h"
#include "core/RuntimeDeployer.h"

// ---------------------------------------------------------------------------
// MemSlider - 支持"点哪跳哪"的横向滑块
//
// 职责：
//   · 按在槽上任意位置，手柄立即跳到指针处
//   · 拖动过程中手柄全程跟随指针
//
// 不负责：
//   · 数值吸附与保存（由页面自行处理）
//
// 依赖：
//   · QStyle::sliderValueFromPosition - 与样式保持同一套像素换算
//
// 被依赖：
//   · SettingsPage 的内存分配与背景图片板块
// ---------------------------------------------------------------------------
class MemSlider : public QSlider {
public:
    explicit MemSlider(QWidget* parent = nullptr)
        : QSlider(Qt::Horizontal, parent) {}

protected:
    void mousePressEvent(QMouseEvent* ev) override {
        if (ev->button() != Qt::LeftButton || !isEnabled()) {
            QSlider::mousePressEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(true);
        ev->accept();
    }

    void mouseMoveEvent(QMouseEvent* ev) override {
        if (!isSliderDown()) {
            QSlider::mouseMoveEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        ev->accept();
    }

    void mouseReleaseEvent(QMouseEvent* ev) override {
        if (ev->button() != Qt::LeftButton || !isSliderDown()) {
            QSlider::mouseReleaseEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(false);
        ev->accept();
    }

private:
    /**
     * 把鼠标横坐标换算成滑块值
     *
     * @param pos 鼠标位置
     * @return 对应的滑块值
     */
    int pixelPosToValue(const QPoint& pos) const {
        QStyleOptionSlider opt;
        initStyleOption(&opt);

        QRect groove = style()->subControlRect(
            QStyle::CC_Slider, &opt, QStyle::SC_SliderGroove, this);
        QRect handle = style()->subControlRect(
            QStyle::CC_Slider, &opt, QStyle::SC_SliderHandle, this);

        int left  = groove.x();
        int right = groove.right() - handle.width() + 1;
        int span  = right - left;
        if (span <= 0) return value();

        return QStyle::sliderValueFromPosition(
            minimum(), maximum(), pos.x() - left, span, opt.upsideDown);
    }
};

// ---------------------------------------------------------------------------
// MemBar - 一条细长的内存比例条
//
// 职责：
//   · 先画灰色底槽，再按 数值/总量 的比例叠上彩色填充
//
// 不负责：
//   · 内存数据的采集（由页面读取后传入）
//
// 依赖：
//   · NFTheme - 底槽与彩色取自全局配色
//
// 被依赖：
//   · SettingsPage::createMemoryCard
// ---------------------------------------------------------------------------
class MemBar : public QWidget {
public:
    explicit MemBar(const char* color, QWidget* parent = nullptr)
        : QWidget(parent), color_(color) {
        setFixedHeight(8);
    }

    /**
     * 设置当前数值与总量
     *
     * @param valueMB 当前值（MB）
     * @param totalMB 总量（MB）
     */
    void setValues(long long valueMB, long long totalMB) {
        valueMB_ = valueMB;
        totalMB_ = totalMB;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);
        p.setPen(Qt::NoPen);

        p.setBrush(QColor(NFTheme::kBorderSoft));
        p.drawRoundedRect(rect(), 4, 4);

        if (totalMB_ <= 0) return;

        int fillW = qBound(0,
            static_cast<int>(width() * static_cast<double>(valueMB_) / totalMB_),
            width());
        if (fillW <= 0) return;

        p.setBrush(color_);
        p.drawRoundedRect(QRect(0, 0, fillW, height()), 4, 4);
    }

private:
    QColor    color_;
    long long valueMB_ = 0;
    long long totalMB_ = 0;
};

/**
 * SettingsPage.cpp - 全局设置页各板块的实现
 *
 * 职责：
 *   · setupUi：顶部返回栏 + 可滚动卡片区，依次挂上各板块
 *   · loadGlobalSettings：打开页面时从 NewFogL-config.json 回填全部控件
 *   · saveGlobalSettings：任意一项改动后写回配置文件
 *   · 实验性功能：勾选动作先展示条款，同意后才真正打勾
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不出现字面色号
 *   · 回填期间 loading_ 为 true，控件信号不会触发写盘
 *   · 保存前先读出完整配置再改字段，避免 accounts 等其它字段被清空
 *
 * @author NewFogL
 * @since 1.0.0
 */
SettingsPage::SettingsPage(QWidget *parent) : QWidget(parent) {
    setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
    setupUi();
    setupStyle();
    loadGlobalSettings();
}

void SettingsPage::setupUi() {
    auto *mainLayout = new QVBoxLayout(this);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ---- 顶部返回栏 ----
    auto *topBar = new QWidget(this);
    topBar->setObjectName("topBar");
    topBar->setFixedHeight(50);
    auto *topLayout = new QHBoxLayout(topBar);
    topLayout->setContentsMargins(15, 0, 15, 0);

    auto *btnBack = new NFButton("← 返回", topBar);
    btnBack->setStyleType(NFButton::StyleType::Normal);
    btnBack->setFixedSize(80, 32);
    connect(btnBack, &NFButton::clicked, this, &SettingsPage::goBack);

    auto *titleLabel = new QLabel("设置", topBar);
    titleLabel->setObjectName("titleLabel");

    topLayout->addWidget(btnBack);
    topLayout->addSpacing(15);
    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    mainLayout->addWidget(topBar);

    // ---- 可滚动的卡片区 ----
    auto *scrollArea = new QScrollArea(this);
    scrollArea->setWidgetResizable(true);
    scrollArea->setObjectName("scrollArea");

    auto *content = new QWidget();
    content->setObjectName("scrollContent");
    auto *layout = new QVBoxLayout(content);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(15);

    layout->addWidget(createLaunchOptionsCard());
    layout->addWidget(createMemoryCard());
    layout->addWidget(createJavaCard());
    layout->addWidget(createAdvancedCard());
    layout->addWidget(createRuntimeCard());
    layout->addWidget(createBackgroundCard());
    layout->addWidget(createAccessibilityCard());
    layout->addStretch();

    scrollArea->setWidget(content);
    mainLayout->addWidget(scrollArea, 1);

    // 内存条无需手动刷新，交给定时器每秒重画
    auto *memTimer = new QTimer(this);
    connect(memTimer, &QTimer::timeout, this, &SettingsPage::refreshMemoryBars);
    memTimer->start(1000);

    // 任何一项改动都写回全局配置
    auto saveGlobal = [this]() { saveGlobalSettings(); };

    connect(visibilityCombo_, &QComboBox::currentIndexChanged, this, saveGlobal);
    connect(priorityCombo_, &QComboBox::currentIndexChanged, this, saveGlobal);
    connect(windowSizeCombo_, &QComboBox::currentIndexChanged, this, saveGlobal);
    connect(rbAuto_, &QRadioButton::toggled, this, saveGlobal);
    connect(rbCustom_, &QRadioButton::toggled, this, saveGlobal);
    connect(chkOptimizeBeforeRun_, &QCheckBox::toggled, this, saveGlobal);
    connect(memManagerCombo_, &QComboBox::currentIndexChanged, this, saveGlobal);
    connect(chkDisableLaunchWrapper_, &QCheckBox::toggled, this, saveGlobal);
    connect(chkDisableUnsafeAgent_, &QCheckBox::toggled, this, saveGlobal);
    connect(chkHighPerformanceGpu_, &QCheckBox::toggled, this, saveGlobal);
    connect(chkAutoChinese_, &QCheckBox::toggled, this, saveGlobal);
    connect(chkAutoRepairEnv_, &QCheckBox::toggled, this, saveGlobal);

    // 背景相关的四项改动后立即通知主窗口重绘，其余设置等下次启动生效
    auto saveBackground = [this]() {
        saveGlobalSettings();
        emit backgroundSettingsChanged();
    };
    connect(fitCombo_, &QComboBox::currentIndexChanged, this, saveBackground);
    connect(chkColorOverlay_, &QCheckBox::toggled, this, saveBackground);

    // 滑块只在松手时落盘，拖动过程不写文件
    connect(threadSlider_, &QSlider::valueChanged, this, [this](int value) {
        threadValueLabel_->setText(QString::number(value) + " 线程");
    });
    connect(threadSlider_, &QSlider::sliderReleased, this, saveGlobal);
    connect(memSlider_, &QSlider::sliderReleased, this, saveGlobal);
    connect(opacitySlider_, &QSlider::sliderReleased, this, saveBackground);
    connect(blurSlider_, &QSlider::sliderReleased, this, saveBackground);
}

QWidget* SettingsPage::createLaunchOptionsCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("全局启动选项");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setVerticalSpacing(10);
    form->setColumnMinimumWidth(0, 100);

    form->addWidget(new QLabel("启动器可见性"), 0, 0);
    visibilityCombo_ = new QComboBox();
    visibilityCombo_->addItems(QStringList()
        << "始终显示启动器"
        << "游戏启动后隐藏，游戏退出后重新打开"
        << "游戏启动后隐藏");
    form->addWidget(visibilityCombo_, 0, 1);

    form->addWidget(new QLabel("进程优先级"), 1, 0);
    priorityCombo_ = new QComboBox();
    priorityCombo_->addItems(QStringList()
        << "高（优先保证游戏运行，游戏性能更佳，但可能造成其他程序卡顿）"
        << "中（游戏与其他程序均衡）"
        << "低（优先保证其他程序运行）");
    form->addWidget(priorityCombo_, 1, 1);

    form->addWidget(new QLabel("窗口大小"), 2, 0);
    windowSizeCombo_ = new QComboBox();
    windowSizeCombo_->addItems(QStringList()
        << "全屏"
        << "最大化"
        << "默认大小");
    form->addWidget(windowSizeCombo_, 2, 1);

    layout->addLayout(form);

    // 尚未接入启动流程的项要写明白，避免用户以为调了就有变化
    auto *launchHint = new QLabel(
        "启动器可见性已经生效；进程优先级与游戏窗口大小会在启动流程接入后生效。");
    launchHint->setObjectName("hintLabel");
    launchHint->setWordWrap(true);
    layout->addWidget(launchHint);

    // 实验性功能：默认折叠，展开后才显示开关与说明
    auto *experimentalToggle = new QPushButton("实验性功能  +");
    experimentalToggle->setObjectName("sectionToggle");
    experimentalToggle->setCheckable(true);
    experimentalToggle->setCursor(Qt::PointingHandCursor);
    layout->addWidget(experimentalToggle);

    experimentalBox_ = new QWidget(card);
    auto *experimentalLayout = new QVBoxLayout(experimentalBox_);
    experimentalLayout->setContentsMargins(0, 0, 0, 0);
    experimentalLayout->setSpacing(8);

    chkExperimental_ = new QCheckBox("关闭每次启动时的日志区条款页", experimentalBox_);
    experimentalLayout->addWidget(chkExperimental_);

    auto *experimentalHint = new QLabel(
        "开启后不再在每次启动时于日志区显示条款页。"
        "首次运行的条款弹窗不受此开关影响；勾选时会先展示完整条款。",
        experimentalBox_);
    experimentalHint->setObjectName("hintLabel");
    experimentalHint->setWordWrap(true);
    experimentalLayout->addWidget(experimentalHint);

    layout->addWidget(experimentalBox_);
    experimentalBox_->hide();

    connect(experimentalToggle, &QPushButton::toggled, this,
        [this, experimentalToggle](bool expanded) {
            experimentalBox_->setVisible(expanded);
            experimentalToggle->setText(expanded ? "实验性功能  −" : "实验性功能  +");
        });
    connect(chkExperimental_, &QCheckBox::clicked, this, [this](bool checked) {
        if (loading_) return;

        // 取消勾选：直接保存，不再弹条款
        if (!checked) {
            saveGlobalSettings();
            return;
        }

        // 勾选动作先回退，条款通过后才真正打勾
        {
            QSignalBlocker blocker(chkExperimental_);
            chkExperimental_->setChecked(false);
        }

        DisclaimerDialog dlg(15, this);
        if (dlg.exec() == QDialog::Accepted) {
            QSignalBlocker blocker(chkExperimental_);
            chkExperimental_->setChecked(true);
        }
        saveGlobalSettings();
    });

    return card;
}

QWidget* SettingsPage::createMemoryCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("内存分配");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    rbAuto_ = new QRadioButton("自动配置");
    rbAuto_->setChecked(true);
    layout->addWidget(rbAuto_);

    // 自定义与滑块放在同一行
    auto *customRow = new QHBoxLayout();
    customRow->setSpacing(12);
    rbCustom_ = new QRadioButton("自定义");
    memSlider_ = new MemSlider();
    memSlider_->setRange(1024, 32768);
    memSlider_->setSingleStep(1024);
    memSlider_->setPageStep(1024);
    memSlider_->setEnabled(false);   // 只有选中"自定义"才放开
    customRow->addWidget(rbCustom_);
    customRow->addWidget(memSlider_, 1);
    layout->addLayout(customRow);

    connect(rbCustom_, &QRadioButton::toggled, this, [this](bool checked) {
        memSlider_->setEnabled(checked);
        refreshMemoryBars();
    });

    connect(memSlider_, &QSlider::valueChanged, this, [this]() {
        refreshMemoryBars();
    });

    // 松手时吸附到整数 GB，拖动过程保持跟手
    connect(memSlider_, &QSlider::sliderReleased, this, [this]() {
        const int snapped = ((memSlider_->value() + 512) / 1024) * 1024;
        if (snapped != memSlider_->value()) {
            memSlider_->setValue(snapped);
        }
        refreshMemoryBars();
    });

    chkOptimizeBeforeRun_ = new QCheckBox("启动游戏前进行内存优化");
    layout->addWidget(chkOptimizeBeforeRun_);

    // ---- 已使用内存 / 游戏分配 两列 ----
    auto *barsRow = new QHBoxLayout();
    barsRow->setSpacing(20);

    auto *usedCol = new QVBoxLayout();
    usedCol->setSpacing(6);
    usedCol->addWidget(new QLabel("已使用内存"));
    systemBar_ = new MemBar(NFTheme::kAccent);
    usedCol->addWidget(systemBar_);
    systemValueLabel_ = new QLabel("--");
    systemValueLabel_->setObjectName("barValue");
    usedCol->addWidget(systemValueLabel_);

    auto *gameCol = new QVBoxLayout();
    gameCol->setSpacing(6);
    gameCol->addWidget(new QLabel("游戏分配"));
    gameBar_ = new MemBar(NFTheme::kIndustry);
    gameCol->addWidget(gameBar_);
    gameValueLabel_ = new QLabel("--");
    gameValueLabel_->setObjectName("barValue");
    gameCol->addWidget(gameValueLabel_);

    barsRow->addLayout(usedCol, 1);
    barsRow->addLayout(gameCol, 1);
    layout->addLayout(barsRow);

    refreshMemoryBars();
    return card;
}

/**
 * 创建"Java 运行环境"卡片
 *
 * 职责：
 *   · 配置加载器 JRE 21、游戏 JRE 17、游戏自定义 Java 路径
 *   · 配置新建实例的默认 Java 主版本
 *
 * 说明：
 *   · 路径留空时仍按 runtime\jre-17 / runtime\jre-21 兜底
 *   · 实例设置里的自定义路径与 Java 21 选择优先于这里的全局值
 */
QWidget* SettingsPage::createJavaCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("Java 运行环境");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    auto *desc = new QLabel(
        "NewFog 加载器固定使用 Java 21；下面三条路径只影响游戏本体。"
        "留空表示使用内置 runtime\\jre-21 或 runtime\\jre-17。");
    desc->setObjectName("hintLabel");
    desc->setWordWrap(true);
    layout->addWidget(desc);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setVerticalSpacing(10);
    form->setColumnMinimumWidth(0, 110);

    // 一条路径由输入框与浏览按钮组成；按钮回调只捕获控件指针
    auto addPathRow = [&](int row, const QString& label,
                          QLineEdit*& target, const QString& placeholder) {
        form->addWidget(new QLabel(label), row, 0);

        auto *rowWidget = new QWidget(card);
        auto *rowLayout = new QHBoxLayout(rowWidget);
        rowLayout->setContentsMargins(0, 0, 0, 0);
        rowLayout->setSpacing(8);

        auto *edit = new QLineEdit(rowWidget);
        edit->setPlaceholderText(placeholder);
        target = edit;

        auto *btn = new NFButton("浏览", rowWidget);
        btn->setStyleType(NFButton::StyleType::Outline);
        btn->setFixedSize(64, 30);

        rowLayout->addWidget(edit, 1);
        rowLayout->addWidget(btn);
        form->addWidget(rowWidget, row, 1);

        connect(btn, &NFButton::clicked, this, [this, edit]() {
            const QString path = QFileDialog::getOpenFileName(
                this, "选择 Java 可执行文件", QString(),
                "Java 可执行文件 (java.exe javaw.exe);;所有文件 (*.*)");
            if (!path.isEmpty()) {
                edit->setText(path);
                saveGlobalSettings();
            }
        });
        connect(edit, &QLineEdit::editingFinished, this, [this]() {
            saveGlobalSettings();
        });
    };

    addPathRow(0, "加载器 JRE 21", jre21PathEdit_,
               "留空使用 runtime\\jre-21\\bin\\java.exe");
    addPathRow(1, "游戏 JRE 17", jre17PathEdit_,
               "留空使用 runtime\\jre-17\\bin\\java.exe");
    addPathRow(2, "游戏 Java 路径", gameJavaPathEdit_,
               "可选；优先于游戏 JRE 17");

    form->addWidget(new QLabel("新建实例默认 Java"), 3, 0);
    defaultJavaCombo_ = new QComboBox();
    defaultJavaCombo_->addItem("Java 17");
    defaultJavaCombo_->addItem("Java 21");
    form->addWidget(defaultJavaCombo_, 3, 1);

    layout->addLayout(form);

    connect(defaultJavaCombo_, &QComboBox::currentIndexChanged,
            this, [this]() { saveGlobalSettings(); });

    auto *hint = new QLabel(
        "实例设置里选择 Java 21 或自定义路径时，以实例设置为准；"
        "全局“游戏 Java 路径”只用于选择 Java 17 且未填自定义路径的实例。");
    hint->setObjectName("hintLabel");
    hint->setWordWrap(true);
    layout->addWidget(hint);

    return card;
}

QWidget* SettingsPage::createAdvancedCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("高级选项");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setVerticalSpacing(10);
    form->setColumnMinimumWidth(0, 100);

    form->addWidget(new QLabel("内存管理"), 0, 0);
    memManagerCombo_ = new QComboBox();
    memManagerCombo_->addItems(QStringList()
        << "尽量使用分代 ZGC"
        << "尽量使用 G1GC"
        << "自动选择");
    form->addWidget(memManagerCombo_, 0, 1);

    form->addWidget(new QLabel("下载线程数"), 1, 0);

    auto *threadRow = new QHBoxLayout();
    threadSlider_ = new MemSlider();
    threadSlider_->setRange(1, 128);
    threadSlider_->setSingleStep(1);
    threadSlider_->setPageStep(8);
    threadValueLabel_ = new QLabel("64 线程");
    threadValueLabel_->setMinimumWidth(64);
    threadRow->addWidget(threadSlider_, 1);
    threadRow->addWidget(threadValueLabel_);
    form->addLayout(threadRow, 1, 1);

    layout->addLayout(form);

    chkDisableLaunchWrapper_ = new QCheckBox("禁用 Java Launch Wrapper");
    chkDisableLaunchWrapper_->setChecked(true);
    layout->addWidget(chkDisableLaunchWrapper_);

    chkDisableUnsafeAgent_ = new QCheckBox("禁用 LWJGL Unsafe Agent");
    chkDisableUnsafeAgent_->setChecked(true);
    layout->addWidget(chkDisableUnsafeAgent_);

    chkHighPerformanceGpu_ = new QCheckBox("使用高性能显卡");
    chkHighPerformanceGpu_->setChecked(true);
    layout->addWidget(chkHighPerformanceGpu_);

    auto *advancedHint = new QLabel(
        "内存管理（GC 模式）已接入启动参数；其余三项需要加载器支持，接入后生效。");
    advancedHint->setObjectName("hintLabel");
    advancedHint->setWordWrap(true);
    layout->addWidget(advancedHint);

    return card;
}

QWidget* SettingsPage::createBackgroundCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    // 背景图片数量在构造时统计一次，按钮可手动刷新
    bgTitle_ = new QLabel("背景图片（0 张）");
    bgTitle_->setObjectName("cardTitle");
    layout->addWidget(bgTitle_);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setVerticalSpacing(10);
    form->setColumnMinimumWidth(0, 100);

    form->addWidget(new QLabel("自适应方式"), 0, 0);
    fitCombo_ = new QComboBox();
    fitCombo_->addItems(QStringList()
        << "自动"
        << "填充"
        << "适应"
        << "拉伸"
        << "平铺"
        << "居中");
    form->addWidget(fitCombo_, 0, 1);

    form->addWidget(new QLabel("不透明度"), 1, 0);
    opacitySlider_ = new MemSlider();
    opacitySlider_->setRange(0, 100);
    opacitySlider_->setValue(100);
    form->addWidget(opacitySlider_, 1, 1);

    form->addWidget(new QLabel("背景模糊"), 2, 0);
    blurSlider_ = new MemSlider();
    blurSlider_->setRange(0, 20);
    blurSlider_->setValue(0);
    form->addWidget(blurSlider_, 2, 1);

    layout->addLayout(form);

    chkColorOverlay_ = new QCheckBox("叠加彩色背景");
    layout->addWidget(chkColorOverlay_);

    // 无图片时的说明：启动器本身保持正常背景
    auto *hint = new QLabel("未设置背景图片，启动器使用默认背景。");
    hint->setObjectName("hintLabel");
    hint->setWordWrap(true);
    layout->addWidget(hint);

    auto *btnRow = new QHBoxLayout();
    btnRow->setSpacing(15);

    auto *btnOpen = new NFButton("打开文件夹");
    btnOpen->setStyleType(NFButton::StyleType::Outline);
    btnOpen->setFixedHeight(32);

    auto *btnRefresh = new NFButton("刷新背景图片");
    btnRefresh->setStyleType(NFButton::StyleType::Outline);
    btnRefresh->setFixedHeight(32);

    auto *btnClear = new NFButton("清空背景图片");
    btnClear->setStyleType(NFButton::StyleType::Danger);
    btnClear->setFixedHeight(32);

    btnRow->addWidget(btnOpen);
    btnRow->addWidget(btnRefresh);
    btnRow->addWidget(btnClear);
    btnRow->addStretch();
    layout->addLayout(btnRow);

    connect(btnOpen, &NFButton::clicked, this, &SettingsPage::openBackgroundFolder);
    connect(btnRefresh, &NFButton::clicked, this, &SettingsPage::refreshBackgroundImages);
    connect(btnClear, &NFButton::clicked, this, &SettingsPage::clearBackgroundImages);

    // 首次构建时同步一次目录内容，只统计数量，不改变当前背景
    const QString bgDir = QString::fromStdString(
        NewFogL::PathResolver::getBackgroundsDir());
    const QFileInfoList bgFiles = QDir(bgDir).entryInfoList(
        QStringList() << "*.png" << "*.jpg" << "*.jpeg" << "*.bmp" << "*.webp",
        QDir::Files, QDir::Name);
    if (bgTitle_) {
        bgTitle_->setText(QString("背景图片（%1 张）").arg(bgFiles.size()));
    }

    return card;
}

/**
 * 创建"自带运行环境"卡片
 *
 * 职责：
 *   · 开关：启动时自动校验并补全
 *   · 按钮：立即校验并补全（后台线程执行，避免卡界面）
 *   · 结果：校验/补全结论显示在按钮右侧
 */
QWidget* SettingsPage::createRuntimeCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("自带运行环境");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    auto *desc = new QLabel(
        "内置 JRE 17 / JRE 21 与加载器 jar。校验包含关键文件检查、"
        "java -version 可执行性检查与加载器 jar 的 SHA-1 比对。");
    desc->setObjectName("hintLabel");
    desc->setWordWrap(true);
    layout->addWidget(desc);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setColumnMinimumWidth(0, 100);

    form->addWidget(new QLabel("启动时"), 0, 0);
    chkAutoRepairEnv_ = new QCheckBox("自动校验并补全自带环境");
    chkAutoRepairEnv_->setChecked(true);
    form->addWidget(chkAutoRepairEnv_, 0, 1);

    layout->addLayout(form);

    auto *actionRow = new QHBoxLayout();
    actionRow->setSpacing(12);

    btnRepairEnv_ = new NFButton("立即校验并补全", card);
    btnRepairEnv_->setStyleType(NFButton::StyleType::Outline);
    btnRepairEnv_->setFixedSize(130, 32);

    envStatusLabel_ = new QLabel("尚未校验", card);
    envStatusLabel_->setObjectName("hintLabel");
    envStatusLabel_->setWordWrap(true);

    actionRow->addWidget(btnRepairEnv_);
    actionRow->addWidget(envStatusLabel_, 1);
    layout->addLayout(actionRow);

    connect(btnRepairEnv_, &NFButton::clicked, this, [this]() {
        if (envRepairing_) return;

        envRepairing_ = true;
        btnRepairEnv_->setEnabled(false);
        envStatusLabel_->setText("正在校验自带环境...");

        QPointer<SettingsPage> self(this);
        QThread *thread = QThread::create([self]() {
            std::string error;
            NewFogL::EnvironmentStatus status = NewFogL::RuntimeDeployer::verify();
            bool ok = status.allOk();
            bool repaired = false;

            if (!ok) {
                repaired = true;
                ok = NewFogL::RuntimeDeployer::repairAll(error);
                if (ok) {
                    status = NewFogL::RuntimeDeployer::verify();
                    ok = status.allOk();
                }
            }

            QString detail;
            if (ok) {
                detail = repaired ? "校验发现缺失，已补全并通过复检。"
                                  : "校验通过，自带环境完整。";
            } else {
                const std::string reason = error.empty() ? status.summary() : error;
                detail = "校验/补全失败：" + QString::fromStdString(reason);
            }

            QMetaObject::invokeMethod(self, [self, ok, detail]() {
                if (!self) return;

                self->envRepairing_ = false;
                if (self->btnRepairEnv_) self->btnRepairEnv_->setEnabled(true);
                if (self->envStatusLabel_) self->envStatusLabel_->setText(detail);

                NFDialog dlg(ok ? "自带环境正常" : "自带环境异常",
                             detail, false, self);
                dlg.exec();
            }, Qt::QueuedConnection);
        });

        connect(thread, &QThread::finished, thread, &QObject::deleteLater);
        thread->start();
    });

    return card;
}

QWidget* SettingsPage::createAccessibilityCard() {
    auto *card = new QWidget();
    card->setObjectName("settingCard");
    auto *layout = new QVBoxLayout(card);
    layout->setContentsMargins(15, 15, 15, 15);
    layout->setSpacing(10);

    auto *title = new QLabel("辅助功能");
    title->setObjectName("cardTitle");
    layout->addWidget(title);

    auto *form = new QGridLayout();
    form->setHorizontalSpacing(15);
    form->setColumnMinimumWidth(0, 100);

    form->addWidget(new QLabel("游戏语言"), 0, 0);
    chkAutoChinese_ = new QCheckBox("自动设置为中文");
    chkAutoChinese_->setChecked(true);
    form->addWidget(chkAutoChinese_, 0, 1);

    layout->addLayout(form);
    return card;
}

void SettingsPage::loadGlobalSettings() {
    loading_ = true;

    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    // 下拉框按文本回填，找不到就退回第一项
    auto selectByText = [](QComboBox* combo, const std::string& text) {
        int idx = combo->findText(QString::fromStdString(text));
        combo->setCurrentIndex(idx >= 0 ? idx : 0);
    };

    selectByText(visibilityCombo_, cfg.launch.launcherVisibility);
    selectByText(priorityCombo_, cfg.launch.processPriority);
    selectByText(windowSizeCombo_, cfg.launch.windowSize);

    rbAuto_->setChecked(cfg.memory.autoMode);
    rbCustom_->setChecked(!cfg.memory.autoMode);
    memSlider_->setEnabled(!cfg.memory.autoMode);
    memSlider_->setValue(qBound(memSlider_->minimum(),
        cfg.memory.allocMB, memSlider_->maximum()));
    chkOptimizeBeforeRun_->setChecked(cfg.memory.optimizeBeforeLaunch);

    jre21PathEdit_->setText(QString::fromStdString(cfg.java.jre21Path));
    jre17PathEdit_->setText(QString::fromStdString(cfg.java.jre17Path));
    gameJavaPathEdit_->setText(QString::fromStdString(cfg.java.gameJavaPath));
    defaultJavaCombo_->setCurrentIndex(cfg.java.defaultVersion == 21 ? 1 : 0);

    selectByText(memManagerCombo_, cfg.advanced.gcMode);
    chkDisableLaunchWrapper_->setChecked(cfg.advanced.disableLaunchWrapper);
    chkDisableUnsafeAgent_->setChecked(cfg.advanced.disableUnsafeAgent);
    chkHighPerformanceGpu_->setChecked(cfg.advanced.highPerformanceGpu);
    threadSlider_->setValue(qBound(threadSlider_->minimum(),
        cfg.download.maxThreads, threadSlider_->maximum()));
    threadValueLabel_->setText(
        QString::number(threadSlider_->value()) + " 线程");
    chkExperimental_->setChecked(cfg.advanced.experimentalFeatures);

    selectByText(fitCombo_, cfg.background.fitMode);
    opacitySlider_->setValue(qBound(0, cfg.background.opacity, 100));
    blurSlider_->setValue(qBound(0, cfg.background.blur, 20));
    chkColorOverlay_->setChecked(cfg.background.colorOverlay);

    chkAutoChinese_->setChecked(cfg.accessibility.autoChinese);
    chkAutoRepairEnv_->setChecked(cfg.runtime.autoRepairOnStartup);

    loading_ = false;
    refreshMemoryBars();
}

void SettingsPage::saveGlobalSettings() {
    if (loading_) return;

    // 配置文件目录可能还没建，先确保父目录存在
    QString path = QString::fromStdString(NewFogL::PathResolver::getConfigPath());
    QDir().mkpath(QFileInfo(path).absolutePath());

    // 先读到完整配置再改，避免把 accounts 等其他字段覆盖掉
    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(path.toStdString());

    cfg.launch.launcherVisibility = visibilityCombo_->currentText().toStdString();
    cfg.launch.processPriority    = priorityCombo_->currentText().toStdString();
    cfg.launch.windowSize         = windowSizeCombo_->currentText().toStdString();

    cfg.memory.autoMode             = rbAuto_->isChecked();
    cfg.memory.allocMB              = memSlider_->value();
    cfg.memory.optimizeBeforeLaunch = chkOptimizeBeforeRun_->isChecked();

    cfg.java.jre21Path     = jre21PathEdit_->text().trimmed().toStdString();
    cfg.java.jre17Path     = jre17PathEdit_->text().trimmed().toStdString();
    cfg.java.gameJavaPath  = gameJavaPathEdit_->text().trimmed().toStdString();
    cfg.java.defaultVersion = defaultJavaCombo_->currentIndex() == 1 ? 21 : 17;

    cfg.advanced.gcMode               = memManagerCombo_->currentText().toStdString();
    cfg.advanced.disableLaunchWrapper = chkDisableLaunchWrapper_->isChecked();
    cfg.advanced.disableUnsafeAgent   = chkDisableUnsafeAgent_->isChecked();
    cfg.advanced.highPerformanceGpu   = chkHighPerformanceGpu_->isChecked();
    cfg.advanced.experimentalFeatures = chkExperimental_->isChecked();

    cfg.download.maxThreads = threadSlider_->value();

    cfg.background.fitMode      = fitCombo_->currentText().toStdString();
    cfg.background.opacity      = opacitySlider_->value();
    cfg.background.blur         = blurSlider_->value();
    cfg.background.colorOverlay = chkColorOverlay_->isChecked();

    cfg.accessibility.autoChinese = chkAutoChinese_->isChecked();
    cfg.runtime.autoRepairOnStartup = chkAutoRepairEnv_->isChecked();

    NewFogL::Config::saveGlobal(path.toStdString(), cfg);
}

void SettingsPage::refreshMemoryBars() {
    if (!systemBar_ || !gameBar_ || !memSlider_) return;

    MEMORYSTATUSEX status;
    status.dwLength = sizeof(status);
    if (!GlobalMemoryStatusEx(&status)) return;

    const long long totalMB = status.ullTotalPhys / (1024 * 1024);
    const long long usedMB  = (status.ullTotalPhys - status.ullAvailPhys) / (1024 * 1024);

    long long freeMB = totalMB - usedMB;
    if (freeMB < 1024) freeMB = 1024;

    long long allocMB = 0;
    if (rbCustom_ && rbCustom_->isChecked()) {
        allocMB = memSlider_->value();
    } else {
        // 自动配置：取可分配内存的一半，限制在 1~12 GB
        allocMB = (freeMB / 2 / 1024) * 1024;
        if (allocMB < 1024)  allocMB = 1024;
        if (allocMB > 12288) allocMB = 12288;

        // 回写滑块，切到"自定义"时不会突然跳一个旧值
        if (!memSlider_->isSliderDown() && memSlider_->value() != static_cast<int>(allocMB)) {
            QSignalBlocker blocker(memSlider_);
            memSlider_->setValue(static_cast<int>(allocMB));
        }
    }

    systemBar_->setValues(usedMB, totalMB);
    gameBar_->setValues(allocMB, totalMB);

    systemValueLabel_->setText(
        QString("%1 GB / %2 GB")
            .arg(usedMB / 1024.0, 0, 'f', 1)
            .arg(totalMB / 1024.0, 0, 'f', 1));
    gameValueLabel_->setText(
        QString("%1 GB").arg(allocMB / 1024.0, 0, 'f', 1));
}

void SettingsPage::openBackgroundFolder() {
    const QString dir = QString::fromStdString(
        NewFogL::PathResolver::getBackgroundsDir());
    QDir().mkpath(dir);
    QDesktopServices::openUrl(QUrl::fromLocalFile(dir));
}

void SettingsPage::refreshBackgroundImages() {
    const QString dir = QString::fromStdString(
        NewFogL::PathResolver::getBackgroundsDir());
    QDir().mkpath(dir);

    const QFileInfoList files = QDir(dir).entryInfoList(
        QStringList() << "*.png" << "*.jpg" << "*.jpeg" << "*.bmp" << "*.webp",
        QDir::Files, QDir::Name);

    if (bgTitle_) {
        bgTitle_->setText(QString("背景图片（%1 张）").arg(files.size()));
    }

    // 目录按文件名排序，取第一张作为当前背景
    const QString selected = files.isEmpty() ? QString() : files.first().fileName();

    NewFogL::Config::updateGlobal(NewFogL::PathResolver::getConfigPath(),
        [selected](NewFogL::GlobalConfig& cfg) {
            cfg.background.imageName = selected.toStdString();
        });

    emit backgroundSettingsChanged();
}

void SettingsPage::clearBackgroundImages() {
    // 只清空配置中的引用，不删除用户文件，避免误删
    NewFogL::Config::updateGlobal(NewFogL::PathResolver::getConfigPath(),
        [](NewFogL::GlobalConfig& cfg) {
            cfg.background.imageName.clear();
        });

    if (bgTitle_) bgTitle_->setText("背景图片（0 张）");

    emit backgroundSettingsChanged();
}

void SettingsPage::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        SettingsPage { background-color: @bgPage; }

        #topBar {
            background-color: @bgPanel;
            border-bottom: 1px solid @borderSoft;
        }
        QPushButton#sectionToggle {
            background: transparent;
            border: none;
            color: @textPrimary;
            font-size: 14px;
            font-weight: bold;
            text-align: left;
            padding: 6px 0;
        }
        QPushButton#sectionToggle:hover {
            color: @accent;
        }
        QLabel#titleLabel {
            color: @textPrimary;
            font-size: 16px;
            font-weight: bold;
        }

        QScrollArea { border: none; background: transparent; }

        QWidget#settingCard {
            background-color: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 8px;
        }

        QLabel#cardTitle {
            font-size: 14px;
            font-weight: bold;
            color: @textPrimary;
        }
        QLabel { font-size: 13px; color: @textPrimary; }
        QLabel#hintLabel { font-size: 12px; color: @textMuted; }
        QLabel#barValue  { font-size: 12px; color: @textSecondary; }

        QComboBox {
            background-color: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 4px;
            padding: 6px;
            padding-right: 20px;
            font-size: 13px;
        }
        QComboBox:focus {
            border: 1px solid @accent;
            background-color: @bgPanel;
        }

        QCheckBox, QRadioButton {
            font-size: 13px;
            color: @textPrimary;
            spacing: 8px;
        }

        QSlider::groove:horizontal {
            height: 4px;
            background: @borderSoft;
            border-radius: 2px;
        }
        QSlider::sub-page:horizontal {
            background: @accent;
            border-radius: 2px;
        }
        QSlider::add-page:horizontal {
            background: @borderSoft;
            border-radius: 2px;
        }
        QSlider::handle:horizontal {
            width: 12px;
            height: 12px;
            margin: -5px 0;
            border-radius: 6px;
            background: @accent;
        }
        QSlider::handle:horizontal:disabled { background: @borderInput; }
        QSlider::sub-page:horizontal:disabled { background: @borderInput; }
    )"));
}