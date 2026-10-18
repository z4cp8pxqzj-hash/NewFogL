#include "InstanceSettingsPage.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QScrollArea>
#include <QComboBox>
#include <QLineEdit>
#include <QTextEdit>
#include <QCheckBox>
#include <QRadioButton>
#include <QSlider>
#include <QGridLayout>
#include <QDesktopServices>
#include <QUrl>
#include <QFileInfo>
#include <QDir>
#include <QTimer>
#include <QPainter>
#include <QSettings>
#include <QMouseEvent>
#include <QStyleOptionSlider>
#include <QVariantAnimation>
#include <QtMath>
#include <filesystem>
#include <windows.h>

#include "NFButton.h"
#include "NFDialog.h"
#include "ModManagePage.h"
#include "ExportPage.h"
#include "NFTheme.h"
#include "core/PathResolver.h"
#include "core/Logger.h"
#include "instance/InstanceManager.h"
#include "resource/ResourceExtractor.h"
#include "fs/FileUtil.h"

// ---------------------------------------------------------------------------
// NavListWidget - 左侧导航列表（选中底片会滑动）
//
// 职责：
//   · 在基类绘制文字之前，先画好"选中底片"
//   · 底片位置由 pillRow_ 决定，允许小数以表示正在两行之间滑动
//
// 不负责：
//   · 页面切换（由 InstanceSettingsPage 负责）
//   · 无有效行时的表现（行号越界则不画底片）
//
// 依赖：
//   · QListWidget::visualItemRect - 取得每一行的实际位置
//   · NFTheme - 底片配色
//
// 被依赖：
//   · InstanceSettingsPage::setupUi
// ---------------------------------------------------------------------------

// 与 QSS 中 ::item 的 margin-bottom 保持一致，底片要扣掉这段间距
constexpr int kItemGap = 5;

// 底片滑动时长（毫秒）
constexpr int kNavSlideMs = 180;

class NavListWidget : public QListWidget {
public:
    explicit NavListWidget(QWidget* parent = nullptr) : QListWidget(parent) {}

    /**
     * 设置底片所在的行号，允许小数表示正在两行之间滑动
     *
     * @param row 行号（可为小数）
     */
    void setPillRow(qreal row) {
        pillRow_ = row;
        viewport()->update();
    }

    /**
     * 读取底片当前所在行号
     *
     * @return 行号（可为小数）
     */
    qreal pillRow() const { return pillRow_; }

protected:
    void paintEvent(QPaintEvent* event) override {
        // 先画底片，再交给基类把文字叠上去，避免底片盖住文字
        const QRect pill = pillRect();
        if (pill.isValid()) {
            QPainter painter(viewport());
            painter.setRenderHint(QPainter::Antialiasing);
            painter.setPen(Qt::NoPen);
            painter.setBrush(QColor(NFTheme::kNavSelBg));
            painter.drawRoundedRect(pill, 6, 6);
        }
        QListWidget::paintEvent(event);
    }

private:
    /**
     * 取得某一行的矩形
     *
     * @param row 行号
     * @return 该行矩形；行号越界返回空矩形
     */
    QRect rowRect(int row) const {
        if (row < 0 || row >= count()) return QRect();
        return visualItemRect(item(row));
    }

    /**
     * 计算底片当前应落在的矩形
     *
     * 行号取整得到相邻两行，再按小数部分在两者的 top 之间插值
     *
     * @return 底片矩形；相邻两行都无效时返回空矩形
     */
    QRect pillRect() const {
        const int lower = qFloor(pillRow_);
        const QRect lowerRect = rowRect(lower);
        const QRect upperRect = rowRect(lower + 1);

        if (!lowerRect.isValid() && !upperRect.isValid()) return QRect();
        if (!lowerRect.isValid()) return upperRect.adjusted(0, 0, 0, -kItemGap);
        if (!upperRect.isValid()) return lowerRect.adjusted(0, 0, 0, -kItemGap);

        const qreal t = pillRow_ - lower;
        QRect pill = lowerRect;
        pill.moveTop(lowerRect.top() + qRound((upperRect.top() - lowerRect.top()) * t));
        return pill.adjusted(0, 0, 0, -kItemGap);
    }

    qreal pillRow_ = 0.0;
};

// ---------------------------------------------------------------------------
// GBSlider - 支持"点哪跳哪"的横向滑块
//
// 职责：
//   · 按下槽上任意位置时，手柄立即定位到指针处
//   · 拖动过程中手柄全程跟随指针（绝对定位）
//   · 松手时通过 sliderReleased 通知外部做整数 GB 吸附
//
// 不负责：
//   · 数值的 GB 吸附与保存（由页面在 sliderReleased 时处理）
//
// 依赖：
//   · QStyle::sliderValueFromPosition - 与样式保持一致的像素换算
//
// 被依赖：
//   · InstanceSettingsPage::createSettingsPage
// ---------------------------------------------------------------------------
class GBSlider : public QSlider {
public:
    explicit GBSlider(QWidget* parent = nullptr)
        : QSlider(Qt::Horizontal, parent) {}

protected:
    void mousePressEvent(QMouseEvent* ev) override {
        // 只接管左键；其余交回基类，保留默认行为
        if (ev->button() != Qt::LeftButton || !isEnabled()) {
            QSlider::mousePressEvent(ev);
            return;
        }

        // 点哪跳哪：手柄直接落到指针位置，并进入拖动状态
        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(true);
        ev->accept();
    }

    void mouseMoveEvent(QMouseEvent* ev) override {
        if (!isSliderDown()) {
            QSlider::mouseMoveEvent(ev);
            return;
        }

        // 拖动中持续跟随指针
        setValue(pixelPosToValue(ev->pos()));
        ev->accept();
    }

    void mouseReleaseEvent(QMouseEvent* ev) override {
        if (ev->button() != Qt::LeftButton || !isSliderDown()) {
            QSlider::mouseReleaseEvent(ev);
            return;
        }

        // 落点定值后退出拖动状态，触发 sliderReleased 交给页面吸附
        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(false);
        ev->accept();
    }

    /**
     * 把鼠标像素横坐标换算成滑块值
     *
     * 与 QStyle 内部换算方式保持一致，手柄才能正好停在指针下方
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

        // 手柄中心可到达的左右边界
        int left  = groove.x();
        int right = groove.right() - handle.width() + 1;
        int span  = right - left;
        if (span <= 0) return value();

        return QStyle::sliderValueFromPosition(
            minimum(), maximum(), pos.x() - left, span, opt.upsideDown);
    }
};

// ---------------------------------------------------------------------------
// SystemBar - 系统已用内存条（主色，右→左填充）
// ---------------------------------------------------------------------------
class SystemBar : public QWidget {
public:
    explicit SystemBar(QWidget* parent = nullptr) : QWidget(parent) {
        setFixedHeight(18);
    }

    void setValues(long long usedMB, long long totalMB) {
        usedMB_  = usedMB;
        totalMB_ = totalMB;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);

        int w = width();
        int h = height();
        if (totalMB_ <= 0) return;

        double scale = (double)w / totalMB_;
        int blueW = qBound(0, (int)(usedMB_ * scale), w);

        p.setPen(Qt::NoPen);
        p.setBrush(QColor(NFTheme::kAccent));
        if (blueW > 0)
            p.drawRoundedRect(QRect(w - blueW, 0, blueW, h), 4, 4);

        p.setPen(QColor(NFTheme::kTextPrimary));
        QFont f = p.font();
        f.setPixelSize(10);
        p.setFont(f);
        p.drawText(rect(), Qt::AlignCenter,
            QString("已用 %1 GB / 共 %2 GB")
                .arg(usedMB_ / 1024.0, 0, 'f', 1)
                .arg(totalMB_ / 1024.0, 0, 'f', 1));
    }

private:
    long long usedMB_  = 0;
    long long totalMB_ = 0;
};

// ---------------------------------------------------------------------------
// AllocBar - MC 分配内存条（工业橙，左→右填充）
//
// 职责：
//   · 按分配值 / 可分配上限的比值绘制橙色填充
//   · 缓存可分配上限，拖动时只更新分配值即可重画
//
// 不负责：
//   · 内存数据的采集（由页面读取系统信息后传入）
//
// 被依赖：
//   · InstanceSettingsPage::createSettingsPage
// ---------------------------------------------------------------------------
class AllocBar : public QWidget {
public:
    explicit AllocBar(QWidget* parent = nullptr) : QWidget(parent) {
        setFixedHeight(22);
    }

    void setValues(long long allocMB, long long limitMB) {
        allocMB_ = allocMB;
        limitMB_ = limitMB;
        update();
    }

    /**
     * 只更新当前分配值，沿用上一次的可分配上限
     *
     * 供滑块拖动过程中高频调用，避免反复重算上限造成卡顿
     *
     * @param allocMB 当前分配内存（MB）
     */
    void setAlloc(long long allocMB) {
        allocMB_ = allocMB;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);

        int w = width();
        int h = height();
        if (limitMB_ <= 0) return;

        double scale = (double)w / limitMB_;
        int orangeW = qBound(0, (int)(allocMB_ * scale), w);

        p.setPen(Qt::NoPen);
        p.setBrush(QColor(NFTheme::kIndustry));
        if (orangeW > 0)
            p.drawRoundedRect(QRect(0, 0, orangeW, h), 4, 4);

        p.setPen(QColor(NFTheme::kTextPrimary));
        QFont f = p.font();
        f.setPixelSize(11);
        p.setFont(f);
        p.drawText(rect(), Qt::AlignCenter,
            QString("分配 %1 GB / 可分配 %2 GB")
                .arg(allocMB_ / 1024.0, 0, 'f', 1)
                .arg(limitMB_ / 1024.0, 0, 'f', 1));
    }

private:
    long long allocMB_ = 0;
    long long limitMB_ = 0;
};

/**
 * InstanceSettingsPage.cpp - 实例设置页四大板块的实现
 *
 * 职责：
 *   · setupUi：顶部返回栏 + 左侧导航（选中底片可滑动）+ 右侧 QStackedWidget 四个子页面
 *   · createOverviewPage：版本名卡片 → 修改版本名 → 快捷方式 → 高级管理
 *   · createSettingsPage：Java 选择 + 内存分配 + 自动进服 + JVM 参数
 *   · loadSettings / saveSettings：按实例名持久化上次配置到 QSettings
 *   · refreshBars：刷新系统已用内存、滑块可分配范围与分配条刻度
 *
 * 说明：
 *   · 导航选中高亮由 NavListWidget 自绘，样式表不再负责画选中背景
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · Mod 管理页与导出页均为独立类，本文件只负责挂接与实例名同步
 *   · 本文件的样式表同时服务于子页面（卡片 / 输入框 / 复选框），改一处全页生效
 *
 * @author NewFogL
 * @since 1.0.0
 */
InstanceSettingsPage::InstanceSettingsPage(QWidget *parent) : QWidget(parent) {
    setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
    setupUi();
    setupStyle();
}

void InstanceSettingsPage::setInstanceName(const QString& instanceName) {
    currentInstanceName_ = instanceName;
    if (nameLabel_) {
        nameLabel_->setText(instanceName);
    }
    if (modPage_) {
        modPage_->setInstanceName(instanceName);
    }
    if (exportPage_) {
        exportPage_->setInstanceName(instanceName);
    }
    loadSettings();
}

void InstanceSettingsPage::loadSettings() {
    if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") return;

    // 恢复期间禁止回写：下面恢复单选钮时会触发 toggled → saveSettings，
    // 那会把刚从存档读到的值覆盖成滑块此刻的旧值
    loading_ = true;

    QSettings settings("NewFogL", "Launcher");
    QString key = "instance/" + currentInstanceName_;

    // 恢复 Java 版本
    int javaVer = settings.value(key + "/javaVersion", 17).toInt();
    if (javaCombo_) {
        javaCombo_->blockSignals(true);
        javaCombo_->setCurrentIndex(javaVer == 21 ? 1 : 0);
        javaCombo_->blockSignals(false);
    }

    // 恢复分配模式（0=全局, 1=自动, 2=自定义）
    int allocMode = settings.value(key + "/allocMode", 1).toInt();
    if (rbGlobal_ && rbAuto_ && rbCustom_) {
        if      (allocMode == 0) rbGlobal_->setChecked(true);
        else if (allocMode == 2) rbCustom_->setChecked(true);
        else                     rbAuto_->setChecked(true);
    }

    // 恢复分配值，先吸附到整数 GB 再写入滑块
    int allocMB = settings.value(key + "/allocMB", 4096).toInt();
    if (allocSlider_) {
        int snapped = ((allocMB + 512) / 1024) * 1024;
        allocSlider_->setValue(snapped);
    }

    refreshBars();

    loading_ = false;
}
void InstanceSettingsPage::saveSettings() {
    // 恢复配置的过程中不要回写，否则会把刚读出来的值覆盖掉
    if (loading_) return;

    if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") return;

    QSettings settings("NewFogL", "Launcher");
    QString key = "instance/" + currentInstanceName_;

    if (javaCombo_) {
        int javaVer = javaCombo_->currentIndex() == 1 ? 21 : 17;
        settings.setValue(key + "/javaVersion", javaVer);
    }

    int allocMode = 1;
    if (rbGlobal_ && rbGlobal_->isChecked())      allocMode = 0;
    else if (rbCustom_ && rbCustom_->isChecked()) allocMode = 2;
    settings.setValue(key + "/allocMode", allocMode);

    if (allocSlider_) {
        settings.setValue(key + "/allocMB", allocSlider_->value());
    }
}

void InstanceSettingsPage::refreshBars() {
    if (!sysBar_ || !allocBar_ || !allocSlider_) return;

    MEMORYSTATUSEX memStatus;
    memStatus.dwLength = sizeof(memStatus);
    if (!GlobalMemoryStatusEx(&memStatus)) return;

    long long totalMB = memStatus.ullTotalPhys / (1024 * 1024);
    long long usedMB  = (memStatus.ullTotalPhys - memStatus.ullAvailPhys)
                        / (1024 * 1024);

    long long limitMB = totalMB - usedMB;
    if (limitMB < 1024) limitMB = 1024;

    // 蓝条：系统已用
    sysBar_->setValues(usedMB, totalMB);

    // 正在拖动时不改动范围，避免打断拖动造成卡顿
    if (!allocSlider_->isSliderDown()) {
        int maxGB = (int)(limitMB / 1024);
        if (maxGB < 1) maxGB = 1;
        allocSlider_->setRange(1024, maxGB * 1024);
    }

    // 橙条：跟随当前分配值与可分配上限
    long long allocMB = allocSlider_->value();
    allocBar_->setValues(allocMB, limitMB);
}

void InstanceSettingsPage::setupUi() {
    auto *mainLayout = new QVBoxLayout(this);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    auto *topBar = new QWidget(this);
    topBar->setObjectName("topBar");
    topBar->setFixedHeight(50);
    auto *topLayout = new QHBoxLayout(topBar);
    topLayout->setContentsMargins(15, 0, 15, 0);

    auto *btnBack = new NFButton("← 返回", topBar);
    btnBack->setStyleType(NFButton::StyleType::Normal);
    btnBack->setFixedSize(80, 32);
    connect(btnBack, &NFButton::clicked, this, &InstanceSettingsPage::goBack);

    auto *titleLabel = new QLabel("实例设置", topBar);
    titleLabel->setObjectName("titleLabel");

    topLayout->addWidget(btnBack);
    topLayout->addSpacing(15);
    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    mainLayout->addWidget(topBar);

    auto *contentLayout = new QHBoxLayout();
    contentLayout->setContentsMargins(0, 0, 0, 0);
    contentLayout->setSpacing(0);

    auto *navContainer = new QWidget(this);
    navContainer->setObjectName("navContainer");
    navContainer->setFixedWidth(220);
    auto *navLayout = new QVBoxLayout(navContainer);
    navLayout->setContentsMargins(15, 20, 15, 20);

    // 用自绘列表，选中高亮才能滑动
    auto *navList = new NavListWidget(navContainer);
    navList_ = navList;
    navList_->setObjectName("navList");
    navList_->addItem("概览");
    navList_->addItem("设置");
    navList_->addItem("Mod 管理");
    navList_->addItem("导出");
    navList_->setCurrentRow(0);
    navList->setPillRow(0); // 初始就位，不播动画
    navLayout->addWidget(navList_);

    pageStack_ = new QStackedWidget(this);
    pageStack_->setObjectName("pageStack");
    pageStack_->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);

    pageStack_->addWidget(createOverviewPage());
    pageStack_->addWidget(createSettingsPage());
    modPage_ = new ModManagePage(pageStack_);
    pageStack_->addWidget(modPage_);
    exportPage_ = new ExportPage(pageStack_);
    pageStack_->addWidget(exportPage_);

    contentLayout->addWidget(navContainer);
    contentLayout->addWidget(pageStack_, 1);

    mainLayout->addLayout(contentLayout, 1);

    connect(navList_, &QListWidget::currentRowChanged, pageStack_, &QStackedWidget::setCurrentIndex);

    // 选中行变化时让底片滑过去
    connect(navList_, &QListWidget::currentRowChanged, this, [this, navList](int row) {
        if (row < 0) return;

        // 停掉还在跑的旧动画，避免两个动画抢同一块底片
        const auto running = navList_->findChildren<QVariantAnimation*>();
        for (auto* animation : running) animation->stop();

        auto* slide = new QVariantAnimation(navList_);
        slide->setDuration(kNavSlideMs);
        slide->setStartValue(navList->pillRow());
        slide->setEndValue(double(row));
        slide->setEasingCurve(QEasingCurve::OutCubic);
        connect(slide, &QVariantAnimation::valueChanged, navList,
            [navList](const QVariant& value) { navList->setPillRow(value.toDouble()); });
        slide->start(QAbstractAnimation::DeleteWhenStopped);
    });
}

QWidget* InstanceSettingsPage::createOverviewPage() {
    auto *scrollArea = new QScrollArea();
    scrollArea->setWidgetResizable(true);
    scrollArea->setObjectName("scrollArea");

    auto *content = new QWidget();
    content->setObjectName("scrollContent");
    auto *layout = new QVBoxLayout(content);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(15);

    auto *card1 = new QWidget();
    card1->setObjectName("settingCard");
    auto *c1Layout = new QVBoxLayout(card1);
    nameLabel_ = new QLabel(currentInstanceName_);
    nameLabel_->setObjectName("boldText");
    c1Layout->addWidget(nameLabel_);
    layout->addWidget(card1);

    auto *card2 = new QWidget();
    card2->setObjectName("settingCard");
    auto *c2Layout = new QVBoxLayout(card2);
    auto *title2 = new QLabel("个性化");
    title2->setObjectName("cardTitle");
    c2Layout->addWidget(title2);

    auto *btnLayout = new QHBoxLayout();
    auto *btnRename = new NFButton("修改版本名");
    btnRename->setStyleType(NFButton::StyleType::Outline);
    btnRename->setFixedHeight(32);
    btnLayout->addWidget(btnRename);
    btnLayout->addStretch();
    c2Layout->addLayout(btnLayout);
    layout->addWidget(card2);

    connect(btnRename, &NFButton::clicked, this, [this]() {
        NFDialog dlg("修改版本名", "请输入新的实例名称：", true, this);
        if (dlg.exec() == QDialog::Accepted) {
            QString newName = dlg.getInputText().trimmed();
            if (newName.isEmpty() || newName == currentInstanceName_) return;

            if (NewFogL::InstanceManager::exists(newName.toStdString())) {
                NFDialog errDlg("错误", "该实例名已存在！", false, this);
                errDlg.exec();
                return;
            }

            QString oldName = currentInstanceName_;
            std::string oldStr = oldName.toStdString();
            std::string newStr = newName.toStdString();

            try {
                std::filesystem::rename(NewFogL::PathResolver::getInstanceDir(oldStr), NewFogL::PathResolver::getInstanceDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getInstanceCacheDir(oldStr), NewFogL::PathResolver::getInstanceCacheDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getModsDir() + "\\" + oldStr, NewFogL::PathResolver::getModsDir() + "\\" + newStr);
                std::filesystem::rename(NewFogL::PathResolver::getInstanceLogDir(oldStr), NewFogL::PathResolver::getInstanceLogDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getInstancesDir() + "\\" + oldStr + ".json", NewFogL::PathResolver::getInstancesDir() + "\\" + newStr + ".json");

                NewFogL::InstanceConfig cfg = NewFogL::InstanceManager::load(newStr);
                cfg.instanceName = newStr;
                NewFogL::InstanceManager::save(cfg);

                currentInstanceName_ = newName;
                nameLabel_->setText(newName);
                emit instanceNameChanged(oldName, newName);

                NFDialog okDlg("成功", "实例名称已修改。", false, this);
                okDlg.exec();
            } catch (const std::exception&) {
                NFDialog errDlg("错误", "重命名文件夹失败，请检查文件是否被占用。", false, this);
                errDlg.exec();
            }
        }
    });

    auto *card3 = new QWidget();
    card3->setObjectName("settingCard");
    auto *c3Layout = new QVBoxLayout(card3);
    auto *title3 = new QLabel("快捷方式");
    title3->setObjectName("cardTitle");
    c3Layout->addWidget(title3);

    auto *btnLayout3 = new QHBoxLayout();
    btnLayout3->setSpacing(15);

    auto *btnVer = new NFButton("版本文件夹");
    btnVer->setStyleType(NFButton::StyleType::Outline);
    btnVer->setFixedHeight(32);

    auto *btnSave = new NFButton("存档文件夹");
    btnSave->setStyleType(NFButton::StyleType::Outline);
    btnSave->setFixedHeight(32);

    auto *btnScreen = new NFButton("截图文件夹");
    btnScreen->setStyleType(NFButton::StyleType::Outline);
    btnScreen->setFixedHeight(32);

    btnLayout3->addWidget(btnVer);
    btnLayout3->addWidget(btnSave);
    btnLayout3->addWidget(btnScreen);
    c3Layout->addLayout(btnLayout3);
    layout->addWidget(card3);

    auto openFolder = [this](const std::string& path) {
        QString qpath = QString::fromStdString(path);
        if (!NewFogL::FileUtil::exists(path)) {
            NewFogL::FileUtil::createDirectories(path);
        }
        QDesktopServices::openUrl(QUrl::fromLocalFile(qpath));
    };

    connect(btnVer, &NFButton::clicked, this, [this, openFolder]() {
        openFolder(NewFogL::PathResolver::getInstanceDir(currentInstanceName_.toStdString()));
    });
    connect(btnSave, &NFButton::clicked, this, [this, openFolder]() {
        openFolder(NewFogL::PathResolver::getInstanceCacheDir(currentInstanceName_.toStdString()) + "\\saves");
    });
    connect(btnScreen, &NFButton::clicked, this, [this, openFolder]() {
        openFolder(NewFogL::PathResolver::getInstanceCacheDir(currentInstanceName_.toStdString()) + "\\screenshots");
    });

    auto *card4 = new QWidget();
    card4->setObjectName("settingCard");
    auto *c4Layout = new QVBoxLayout(card4);
    auto *title4 = new QLabel("高级管理");
    title4->setObjectName("cardTitle");
    c4Layout->addWidget(title4);

    auto *btnLayout4 = new QHBoxLayout();
    btnLayout4->setSpacing(15);

    auto *btnExport = new NFButton("导出启动脚本");
    btnExport->setStyleType(NFButton::StyleType::Outline);
    btnExport->setFixedHeight(32);

    auto *btnFix = new NFButton("补全文件");
    btnFix->setStyleType(NFButton::StyleType::Outline);
    btnFix->setFixedHeight(32);

    auto *btnDelete = new NFButton("删除版本");
    btnDelete->setStyleType(NFButton::StyleType::Danger);
    btnDelete->setFixedHeight(32);

    btnLayout4->addWidget(btnExport);
    btnLayout4->addWidget(btnFix);
    btnLayout4->addWidget(btnDelete);
    c4Layout->addLayout(btnLayout4);
    layout->addWidget(card4);

    connect(btnExport, &NFButton::clicked, this, [this]() {
        QString scriptPath = QString::fromStdString(NewFogL::PathResolver::getScriptsDir()) + "\\" + currentInstanceName_ + ".bat";
        if (NewFogL::FileUtil::exists(scriptPath.toStdString())) {
            QDesktopServices::openUrl(QUrl::fromLocalFile(QFileInfo(scriptPath).absolutePath()));
        } else {
            NFDialog dlg("提示", "尚未生成启动脚本，请先启动一次游戏。", false, this);
            dlg.exec();
        }
    });

    connect(btnFix, &NFButton::clicked, this, [this]() {
        NFDialog dlg("提示", "开始补全文件...（依赖资源释放逻辑）", false, this);
        dlg.exec();
    });

    connect(btnDelete, &NFButton::clicked, this, [this]() {
        NFDialog dlg("确认删除", "确定要彻底删除实例 [" + currentInstanceName_ + "] 吗？\n该操作不可恢复。", false, this);
        if (dlg.exec() == QDialog::Accepted) {
            NewFogL::InstanceManager::remove(currentInstanceName_.toStdString());
            emit goBack();
        }
    });

    layout->addStretch();
    scrollArea->setWidget(content);
    return scrollArea;
}

QWidget* InstanceSettingsPage::createSettingsPage() {
    auto *scrollArea = new QScrollArea();
    scrollArea->setWidgetResizable(true);

    auto *content = new QWidget();
    content->setObjectName("scrollContent");
    auto *layout = new QVBoxLayout(content);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(15);

    // ---- 启动选项 ----
    auto *card1 = new QWidget();
    card1->setObjectName("settingCard");
    auto *c1 = new QVBoxLayout(card1);
    c1->addWidget(new QLabel("启动选项"));
    auto *form1 = new QGridLayout();

    form1->addWidget(new QLabel("Java"), 0, 0);
    javaCombo_ = new QComboBox();
    javaCombo_->addItem("Java 17");
    javaCombo_->addItem("Java 21");
    form1->addWidget(javaCombo_, 0, 1);

    auto *warn21 = new QLabel(
        "Java 21 仅影响加载器运行，游戏仍使用 Java 17。\n"
        "如启动后崩溃，通常是部分 Mod 的 jar 要求 Java 17，\n"
        "与加载器本身无关。");
    warn21->setWordWrap(true);
    warn21->setStyleSheet(NFTheme::styleSheet(
        "color: @industry;"
        "font-size: 12px;"
        "background-color: @tipBg;"
        "border: 1px solid @tipBorder;"
        "border-radius: 4px;"
        "padding: 8px;"));
    warn21->hide();
    c1->addWidget(warn21);

    connect(javaCombo_, &QComboBox::currentTextChanged, this,
        [this, warn21](const QString& text) {
            warn21->setVisible(text.contains("21"));
            saveSettings();
        });

    c1->addLayout(form1);
    layout->addWidget(card1);

    // ---- 内存分配 ----
    auto *card2 = new QWidget();
    card2->setObjectName("settingCard");
    auto *c2 = new QVBoxLayout(card2);
    c2->addWidget(new QLabel("内存分配"));

    sysBar_   = new SystemBar();
    allocBar_ = new AllocBar();

    allocSlider_ = new GBSlider();
    allocSlider_->setRange(1024, 32768);
    allocSlider_->setSingleStep(1024);
    allocSlider_->setPageStep(1024);
    allocSlider_->setEnabled(false);

    // 把任意 MB 值吸附到最近的整数 GB
    auto snapToGB = [](int mb) -> int {
        return ((mb + 512) / 1024) * 1024;
    };

    // 拖动中不吸附、不刷新范围，只重画橙条，保证跟手；
    // 点击定位等非拖动赋值只刷新显示，吸附统一留到松手时处理
    connect(allocSlider_, &QSlider::valueChanged, this,
        [this]() {
            if (allocSlider_->isSliderDown()) {
                allocBar_->setAlloc(allocSlider_->value());
                return;
            }
            refreshBars();
        });

    // 松手时才吸附到整数 GB 并写入配置
    connect(allocSlider_, &QSlider::sliderReleased, this,
        [this, snapToGB]() {
            int snapped = snapToGB(allocSlider_->value());
            if (allocSlider_->value() != snapped)
                allocSlider_->setValue(snapped);
            refreshBars();
            saveSettings();
        });

    // 定时器只负责系统已用内存（蓝条）与滑块可分配范围
    auto *memTimer = new QTimer(card2);
    connect(memTimer, &QTimer::timeout, this, [this]() { refreshBars(); });
    memTimer->start(1000);

    c2->addWidget(sysBar_);
    c2->addWidget(allocBar_);

    rbGlobal_ = new QRadioButton("跟随全局设置");
    rbAuto_   = new QRadioButton("自动配置");
    rbAuto_->setChecked(true);
    rbCustom_ = new QRadioButton("自定义");

    // 自动分配逻辑（必须先于 connect 定义，否则编译器找不到标识符）
    auto applyAutoMemory = [this]() {
        int modCount = 0;
        QString modsPath = QString::fromStdString(
            NewFogL::PathResolver::getModsDir()) + "\\" +
            currentInstanceName_ + "\\mods";
        QDir modsDir(modsPath);
        if (modsDir.exists()) {
            auto jars = modsDir.entryInfoList(QStringList() << "*.jar",
                QDir::Files | QDir::NoDotAndDotDot);
            modCount = jars.size();
        }

        // 基础 1GB + 每个 Mod 80MB，向上取整到整数 GB
        long long autoMB = ((1024 + modCount * 80 + 512) / 1024) * 1024;

        MEMORYSTATUSEX memStatus;
        memStatus.dwLength = sizeof(memStatus);
        if (GlobalMemoryStatusEx(&memStatus)) {
            long long totalMB = memStatus.ullTotalPhys / (1024 * 1024);
            long long usedMB  = (memStatus.ullTotalPhys - memStatus.ullAvailPhys)
                                / (1024 * 1024);
            long long limitMB = totalMB - usedMB;

            long long maxMB;
            if      (totalMB >= 16384) maxMB = 12288;
            else if (totalMB >= 8192)  maxMB = 6144;
            else                        maxMB = 3072;

            if (maxMB > limitMB) maxMB = limitMB;
            if (autoMB  > maxMB) autoMB  = maxMB;
        }

        if (autoMB < 1024) autoMB = 1024;

        allocSlider_->setValue((int)autoMB);
        refreshBars();
    };

    connect(rbGlobal_, &QRadioButton::toggled, this,
        [this](bool checked) {
            if (checked) {
                allocSlider_->setEnabled(false);
                sysBar_->setValues(0, 1);
                allocBar_->setValues(0, 1);
                saveSettings();
            }
        });

    connect(rbAuto_, &QRadioButton::toggled, this,
        [this, applyAutoMemory](bool checked) {
            if (checked) {
                allocSlider_->setEnabled(false);
                applyAutoMemory();
                saveSettings();
            }
        });

    connect(rbCustom_, &QRadioButton::toggled, this,
        [this](bool checked) {
            if (checked) allocSlider_->setEnabled(true);
            if (checked) saveSettings();
        });

    c2->addWidget(rbGlobal_);
    c2->addWidget(rbAuto_);
    c2->addWidget(rbCustom_);
    c2->addWidget(allocSlider_);

    applyAutoMemory();
    refreshBars();

    layout->addWidget(card2);

    // ---- 服务器 ----
    auto *card3 = new QWidget();
    card3->setObjectName("settingCard");
    auto *c3 = new QVBoxLayout(card3);
    c3->addWidget(new QLabel("服务器"));
    auto *form3 = new QGridLayout();

    form3->addWidget(new QLabel("自动进入服务器"), 0, 0);
    form3->addWidget(new QLineEdit(), 0, 1);

    c3->addLayout(form3);
    layout->addWidget(card3);

    // ---- 高级选项 ----
    auto *card4 = new QWidget();
    card4->setObjectName("settingCard");
    auto *c4 = new QVBoxLayout(card4);
    c4->addWidget(new QLabel("高级选项"));
    auto *form4 = new QGridLayout();
    form4->addWidget(new QLabel("Java 虚拟机参数"), 0, 0, Qt::AlignTop);
    auto *txtJvm = new QTextEdit();
    txtJvm->setPlaceholderText("跟随全局设置");
    txtJvm->setFixedHeight(60);
    form4->addWidget(txtJvm, 0, 1);
    form4->addWidget(new QLabel("游戏参数"), 1, 0);
    form4->addWidget(new QLineEdit(), 1, 1);
    c4->addLayout(form4);
    layout->addWidget(card4);

    layout->addStretch();
    scrollArea->setWidget(content);
    return scrollArea;
}

void InstanceSettingsPage::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        InstanceSettingsPage { background-color: @bgPage; }
        #topBar { background-color: @bgPanel; border-bottom: 1px solid @borderSoft; }
        QLabel#titleLabel { color: @textPrimary; font-size: 16px; font-weight: bold; }

        #navContainer { background-color: @bgPanel; border-right: 1px solid @borderSoft; }
        QListWidget#navList {
            background: transparent; border: none; outline: none; font-size: 14px;
        }
        QListWidget#navList::item {
            padding: 12px 15px; border-radius: 6px; margin-bottom: 5px; color: @textPrimary;
        }
        /* 选中背景由 NavListWidget 自绘（样式表画不了动画，只能瞬间跳变） */
        QListWidget#navList::item:selected {
            color: @accent; font-weight: bold;
        }

        #pageStack { background: transparent; }
        QScrollArea { border: none; background: transparent; }

        QWidget#settingCard {
            background-color: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 8px;
            padding: 15px;
        }

        QLabel#cardTitle {
            font-size: 14px;
            font-weight: bold;
            color: @textPrimary;
        }
        QLabel { font-size: 13px; color: @textPrimary; }
        QLabel#boldText { font-size: 15px; font-weight: bold; }

        QComboBox, QLineEdit, QTextEdit {
            background-color: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 4px;
            padding: 6px;
            font-size: 13px;
        }
        QComboBox:focus, QLineEdit:focus, QTextEdit:focus {
            border: 1px solid @accent;
            background-color: @bgPanel;
        }
        QComboBox { padding-right: 20px; }

        QCheckBox, QRadioButton { font-size: 13px; color: @textPrimary; spacing: 8px; }
    )"));
}