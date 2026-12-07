#include "MainWindow.h"
#include "Sidebar.h"
#include "LogPanel.h"
#include "VersionSelectPage.h"
#include "InstanceSettingsPage.h"
#include "SettingsPage.h"
#include "DisclaimerPanel.h"
#include "MemoryGuard.h"
#include <QPointer>
#include <QPainter>
#include <QFileInfo>
#include <QCloseEvent>
#include "LoginDialog.h"
#include "NFDialog.h"
#include "MultiVersionDialog.h"
#include "NFTheme.h"
#include <QHBoxLayout>
#include <QVBoxLayout>
#include <QThread>
#include <QTimer>
#include <QMetaObject>
#include <QApplication>
#include <QVariantAnimation>
#include <QFile>
#include <QDir>
#include <QStringList>
#include <QVector>
#include <atomic>
#include <cmath>
#include <memory>
#include "app/LaunchFlow.h"
#include "resource/GameDownloader.h"
#include "core/Config.h"
#include "core/PathResolver.h"
#include <QPainterPath>
#include <QRegion>
#include <QResizeEvent>
#include <QEvent>

namespace {

// ---------------------------------------------------------------------------
// 页面切换动画参数（全部取自 PCL 的 MyPageRight 进入/退出动画）
//
// PCL 的 ±16px 位移是加在页面内元素上的，其元素自带留白因而不会被裁剪；
// 本项目的页面子控件顶满整宽整高，同理位移会被父控件裁掉一条，
// 因此位移改由幕布承担：幕布是自由控件，不受布局裁剪
// ---------------------------------------------------------------------------
constexpr int kVeilRiseMs   = 70;   // 对应 PCL 退出动画时长（线性）
constexpr int kVeilUnveilMs = 350;  // 对应 PCL 进入动画总时长
constexpr int kVeilSlideMs  = 250;  // 对应 PCL 进入动画纵向第一段时长
constexpr int kVeilShiftY   = 16;   // 对应 PCL 纵向总位移：5 + 11
constexpr int kVeilShiftX   = 10;   // 对应 PCL 滚动条横向位移：10
constexpr double kPi = 3.14159265358979323846;

/**
 * 平滑结束缓动（对应 PCL 的 AniEaseOutFluent）
 *
 * 公式：1 - (1-t)^power，power=2 即 Qt 的 OutQuad，power=3 即 OutCubic
 *
 * @param t     时间百分比（0~1）
 * @param power 幂次（PCL 中 Weak=2、Middle=3）
 * @return 缓动后的百分比
 */
double easeOutFluent(double t, int power) {
    t = qBound(0.0, t, 1.0);
    return 1.0 - std::pow(1.0 - t, power);
}

/**
 * 回弹结束缓动（对应 PCL 的 AniEaseOutBack(Middle)）
 *
 * 公式：1 - (1-t)^1.5 * cos(1.5*pi*t)，末尾会略微越过终点再收回
 *
 * @param t 时间百分比（0~1）
 * @return 缓动后的百分比
 */
double easeOutBack(double t) {
    t = qBound(0.0, t, 1.0);
    return 1.0 - std::pow(1.0 - t, 1.5) * std::cos(1.5 * kPi * t);
}

} // namespace

/**
 * MainWindow.cpp - 启动器主窗口构造、调度与动画逻辑
 *
 * 职责：
 *   · 构建顶部渐变标题栏与左右分栏布局
 *   · 绑定标题栏按钮与侧边栏导航信号，调度页面切换
 *   · handleLaunch：未登录先引导登录，后台线程调用 LaunchFlow::run
 *   · startGameDownload：后台下载游戏文件，进度同步到状态条
 *   · animatePageSwitch：幕布合上→背后切页→按 PCL 参数斜向掀开
 *   · 读取并回写窗口大小
 *   · 运行期间定时复查内存，低于阈值时提示用户
 *
 * 不负责：
 *   · 具体启动流程（由 app/LaunchFlow 负责）
 *   · 具体下载实现（由 resource/GameDownloader 负责）
 *   · 登录协议（由 auth/MicrosoftAuth 负责）
 *
 * 依赖：
 *   · app/LaunchFlow - 核心启动流程
 *   · resource/GameDownloader - 原版游戏文件下载
 *   · Sidebar / LogPanel / VersionSelectPage / InstanceSettingsPage
 *   · SettingsPage / DisclaimerPanel / LoginDialog
 *   · NFTheme - 全局配色
 *   · MemoryGuard - 内存检查
 *
 * 被依赖：
 *   · main.cpp
 *
 * @author NewFogL
 * @since 1.0.0
 */
MainWindow::MainWindow(QWidget *parent) : FramelessWindow(parent) {
    setupUi();
    setupStyle();
    setWindowTitle("NewFogL");

    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    // 恢复上次窗口大小；首次运行为 0，回退到默认尺寸
    const int savedWidth  = cfg.ui.windowWidth  > 0 ? cfg.ui.windowWidth  : 1000;
    const int savedHeight = cfg.ui.windowHeight > 0 ? cfg.ui.windowHeight : 650;
    resize(qMax(880, savedWidth), qMax(600, savedHeight));

    // 侧边栏 260 + 设置页导航 220，再窄就会把内容压变形
    setMinimumSize(880, 600);

    // 实验性功能开启时视为已同意条款，不再每次进入时拦截
    if (cfg.advanced.experimentalFeatures) {
        disclaimerAgreed_ = true;
        sidebar_->setLaunchEnabled(true);
        rightStack_->setCurrentWidget(logPanel_);
    }

    // 背景相关设置统一由 reloadBackgroundSettings 读取，避免两处各读一半
    // 首次加载推迟到 showEvent：解码加两次平滑缩放会拖慢首帧
    updateWindowControls();

    // 启动时 main.cpp 已经问过一次；若此刻仍处于低内存，
    // 视为用户已选择继续，避免 30 秒后重复弹窗
    NewFogL::MemoryStatus startStatus;
    if (NewFogL::queryMemoryStatus(startStatus) && NewFogL::isLowMemory(startStatus)) {
        memoryWarned_ = true;
    }

    // 实时内存检查：30 秒一次，用粗粒度定时器减少唤醒次数；
    // 只在跌破阈值时提醒一次，恢复后才允许再次提示
    memoryTimer_ = new QTimer(this);
    memoryTimer_->setTimerType(Qt::VeryCoarseTimer);
    connect(memoryTimer_, &QTimer::timeout, this, [this]() { checkMemoryRealtime(); });
    memoryTimer_->start(30000);
}

void MainWindow::showEvent(QShowEvent *event) {
    FramelessWindow::showEvent(event);

    // 背景图解码加两次平滑缩放，放在构造函数里会拖慢首帧；
    // 等窗口已经出现再做，用户至少先看到界面
    if (!backgroundLoaded_) {
        backgroundLoaded_ = true;
        reloadBackgroundSettings();
        update();
    }
}

void MainWindow::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);

    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing);

    // 窗口底图也按圆角裁剪，否则四角会被直角底色填满
    const int radius = 8;
    QPainterPath clip;
    clip.addRoundedRect(QRectF(rect()), radius, radius);
    painter.setClipPath(clip);

    painter.fillRect(rect(), QColor(NFTheme::kBgPage));

    if (backgroundPixmap_.isNull()) return;

    painter.setOpacity(backgroundOpacity_ / 100.0);

    // 六种适应方式全部落实：自动/填充按比例铺满，适应按比例装入，
    // 拉伸去比例，平铺按原图重复，居中不缩放
    const bool tiled    = backgroundFitMode_.contains("平铺");
    const bool centered = backgroundFitMode_.contains("居中");

    if (tiled) {
        painter.drawTiledPixmap(rect(), backgroundSource_);
    } else if (centered) {
        const int offsetX = (width()  - backgroundSource_.width())  / 2;
        const int offsetY = (height() - backgroundSource_.height()) / 2;
        painter.drawPixmap(QPoint(offsetX, offsetY), backgroundSource_);
    } else {
        // 尺寸或参数变化后只重建一次，paintEvent 不再缩放大图
        if (backgroundCacheDirty_ || backgroundCache_.size() != size()) {
            rebuildBackgroundCache();
        }
        const int offsetX = (width()  - backgroundCache_.width())  / 2;
        const int offsetY = (height() - backgroundCache_.height()) / 2;
        painter.drawPixmap(QPoint(offsetX, offsetY), backgroundCache_);
    }

    // 叠加彩色背景：薄薄一层主色，避免把底图压死
    if (backgroundOverlay_) {
        QColor overlay(NFTheme::kAccent);
        overlay.setAlpha(38);
        painter.setOpacity(1.0);
        painter.fillRect(rect(), overlay);
    }
}

void MainWindow::closeEvent(QCloseEvent *event) {
    // 最大化时记录还原后的尺寸，避免下次启动直接铺满
    const QSize size = isMaximized() ? normalGeometry().size() : this->size();

    NewFogL::Config::updateGlobal(NewFogL::PathResolver::getConfigPath(),
        [size](NewFogL::GlobalConfig& cfg) {
            cfg.ui.windowWidth  = size.width();
            cfg.ui.windowHeight = size.height();
        });

    FramelessWindow::closeEvent(event);
}

void MainWindow::resizeEvent(QResizeEvent *event) {
    FramelessWindow::resizeEvent(event);

    // 圆角改由抗锯齿绘制完成，清除遮罩避免像素阶梯
    if (!mask().isEmpty()) clearMask();

    // 尺寸变了，背景缓存与窗口按钮状态都要跟着更新
    backgroundCacheDirty_ = true;
    rebuildBackgroundCache();
}

void MainWindow::changeEvent(QEvent *event) {
    FramelessWindow::changeEvent(event);
    if (event->type() == QEvent::WindowStateChange) updateWindowControls();
}

void MainWindow::reloadBackgroundSettings() {
    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    backgroundPixmap_ = QPixmap();
    if (!cfg.background.imageName.empty()) {
        const QString path =
            QString::fromStdString(NewFogL::PathResolver::getBackgroundsDir())
            + "/" + QString::fromStdString(cfg.background.imageName);
        backgroundPixmap_.load(path);
    }

    backgroundOpacity_ = qBound(0, cfg.background.opacity, 100);
    backgroundBlur_    = qBound(0, cfg.background.blur, 20);
    backgroundOverlay_ = cfg.background.colorOverlay;
    backgroundFitMode_ = QString::fromStdString(cfg.background.fitMode);

    // 模糊用"缩下去再拉回来"近似：代价远低于逐像素卷积，肉眼效果接近
    backgroundSource_ = backgroundPixmap_;
    if (!backgroundSource_.isNull() && backgroundBlur_ > 0) {
        const int factor = 1 + backgroundBlur_ / 3;
        const QSize small(qMax(1, backgroundSource_.width()  / factor),
                          qMax(1, backgroundSource_.height() / factor));
        backgroundSource_ = backgroundSource_
                                .scaled(small, Qt::IgnoreAspectRatio, Qt::SmoothTransformation)
                                .scaled(backgroundPixmap_.size(),
                                        Qt::IgnoreAspectRatio, Qt::SmoothTransformation);
    }

    backgroundCacheDirty_ = true;
    rebuildBackgroundCache();
    update();
}

void MainWindow::rebuildBackgroundCache() {
    backgroundCache_ = QPixmap();
    backgroundCacheDirty_ = false;

    if (backgroundSource_.isNull() || size().isEmpty()) return;

    // 平铺与居中直接用原图绘制，不需要预缩放
    if (backgroundFitMode_.contains("平铺") || backgroundFitMode_.contains("居中")) return;

    Qt::TransformationMode quality = Qt::SmoothTransformation;
    Qt::AspectRatioMode ratio = Qt::KeepAspectRatioByExpanding;   // 自动 / 填充

    if (backgroundFitMode_.contains("拉伸")) {
        ratio = Qt::IgnoreAspectRatio;
    } else if (backgroundFitMode_.contains("适应")) {
        ratio = Qt::KeepAspectRatio;
    }

    backgroundCache_ = backgroundSource_.scaled(size(), ratio, quality);
}

void MainWindow::updateWindowControls() {
    if (!btnMax_) return;

    // 最大化后换成还原图形，并同步提示文字
    btnMax_->setText(isMaximized() ? "▣" : "□");
    btnMax_->setToolTip(isMaximized() ? "还原" : "最大化");
    btnMax_->setAccessibleName(btnMax_->toolTip());
}

void MainWindow::checkMemoryRealtime() {
    // 正在启动或下载时不打断用户：中途退出会把游戏进程一起带走
    if (launching_) return;

    NewFogL::MemoryStatus status;
    if (!NewFogL::queryMemoryStatus(status)) return;

    if (!NewFogL::isLowMemory(status)) {
        if (memoryWarned_) {
            memoryWarned_ = false;
            logPanel_->appendLog("内存已恢复到安全水平。");
        }
        return;
    }

    // 已经提醒过就等内存恢复，不重复弹窗
    if (memoryWarned_) return;
    memoryWarned_ = true;

    // 选择退出就关闭启动器；选择继续则继续运行，直到内存恢复后才可能再次提示
    if (!NewFogL::ensureEnoughMemory(this)) {
        logPanel_->appendLog("内存不足，按用户选择退出启动器。");
        close();
    }
}

void MainWindow::setupUi() {
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);

    mainContainer_ = new QWidget(this);
    mainContainer_->setObjectName("mainContainer");
    // 开启样式表背景绘制，QSS 的圆角才会真正画出来
    mainContainer_->setAttribute(Qt::WA_StyledBackground, true);
    rootLayout->addWidget(mainContainer_);

    auto *mainLayout = new QVBoxLayout(mainContainer_);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 1. 顶部导航栏 =====
    titleBar_ = new QWidget(mainContainer_);
    titleBar_->setObjectName("titleBar");
    // 开启样式表背景绘制，标题栏自身两个上角才会被切成圆弧
    titleBar_->setAttribute(Qt::WA_StyledBackground, true);
    titleBar_->setFixedHeight(48);
    auto *titleLayout = new QHBoxLayout(titleBar_);
    titleLayout->setContentsMargins(20, 0, 10, 0);

    // 启动器名：位于导航按钮左侧
    launcherNameLabel_ = new QLabel("NewFogL", titleBar_);
    launcherNameLabel_->setObjectName("launcherName");

    // 「启动」「设置」是启动界面与设置界面的二选一开关，用选中态表示当前在哪一边
    btnHome_ = new QPushButton("启动", titleBar_);
    btnSettings_ = new QPushButton("设置", titleBar_);
    btnHome_->setObjectName("btnNav");
    btnSettings_->setObjectName("btnNav");
    btnHome_->setCheckable(true);
    btnSettings_->setCheckable(true);
    btnHome_->setChecked(true);

    // 导航按钮给足点击面积，避免只能点中文字本身
    btnHome_->setFixedSize(64, 32);
    btnSettings_->setFixedSize(64, 32);
    btnHome_->setCursor(Qt::PointingHandCursor);
    btnSettings_->setCursor(Qt::PointingHandCursor);

    titleLayout->addWidget(launcherNameLabel_);
    titleLayout->addSpacing(24);
    titleLayout->addWidget(btnHome_);
    titleLayout->addWidget(btnSettings_);
    titleLayout->addStretch();

    btnMin_ = new QPushButton("—", titleBar_);
    btnMax_ = new QPushButton("□", titleBar_);
    btnClose_ = new QPushButton("✕", titleBar_);
    btnMin_->setFixedSize(36, 30);
    btnMax_->setFixedSize(36, 30);
    btnClose_->setFixedSize(36, 30);
    btnMin_->setObjectName("btnSys");
    btnMax_->setObjectName("btnSys");
    btnClose_->setObjectName("btnClose");

    // 图形按钮没有文字，补上提示与手型指针，避免用户靠猜
    btnMin_->setToolTip("最小化");
    btnMax_->setToolTip("最大化");
    btnClose_->setToolTip("关闭");
    btnMin_->setAccessibleName("最小化");
    btnMax_->setAccessibleName("最大化");
    btnClose_->setAccessibleName("关闭");
    btnMin_->setCursor(Qt::PointingHandCursor);
    btnMax_->setCursor(Qt::PointingHandCursor);
    btnClose_->setCursor(Qt::PointingHandCursor);

    titleLayout->addWidget(btnMin_);
    titleLayout->addWidget(btnMax_);
    titleLayout->addWidget(btnClose_);
    mainLayout->addWidget(titleBar_);

    // ===== 2. 核心内容区 =====
    contentArea_ = new QWidget(mainContainer_);
    contentArea_->setObjectName("contentArea");
    // 开启样式表背景绘制，内容区两个下角才会被切成圆弧
    contentArea_->setAttribute(Qt::WA_StyledBackground, true);
    auto *contentLayout = new QHBoxLayout(contentArea_);
    contentLayout->setContentsMargins(0, 0, 0, 0);
    contentLayout->setSpacing(0);

    sidebar_ = new Sidebar(contentArea_);
    sidebar_->setFixedWidth(260);
    sidebar_->setLaunchEnabled(false);   // 未同意条款前不允许启动

    rightStack_ = new QStackedWidget(contentArea_);
    rightStack_->setObjectName("rightStack");
    rightStack_->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);

    logPanel_ = new LogPanel(rightStack_);
    versionSelectPage_ = new VersionSelectPage(rightStack_);
    instanceSettingsPage_ = new InstanceSettingsPage(rightStack_);
    settingsPage_ = new SettingsPage(rightStack_);
    disclaimerPanel_ = new DisclaimerPanel(rightStack_);

    rightStack_->addWidget(logPanel_);
    rightStack_->addWidget(versionSelectPage_);
    rightStack_->addWidget(instanceSettingsPage_);
    rightStack_->addWidget(settingsPage_);
    rightStack_->addWidget(disclaimerPanel_);

    // 每次进入都先停在条款页
    rightStack_->setCurrentWidget(disclaimerPanel_);

    contentLayout->addWidget(sidebar_);
    contentLayout->addWidget(rightStack_, 1);
    mainLayout->addWidget(contentArea_, 1);

    // ===== 3. 信号与槽绑定 =====
    connect(btnClose_, &QPushButton::clicked, this, &QWidget::close);
    connect(btnMin_, &QPushButton::clicked, this, &QWidget::showMinimized);
    connect(btnMax_, &QPushButton::clicked, this, [this]() {
        if (isMaximized()) showNormal(); else showMaximized();
    });

    // 顶部导航：启动界面（未同意条款时回到条款页）
    connect(btnHome_, &QPushButton::clicked, this, [this]() {
        sidebar_->show();
        contentArea_->layout()->activate();
        animatePageSwitch(homePage());
        selectNav(true);
    });

    // 顶部导航：全局设置界面
    connect(btnSettings_, &QPushButton::clicked, this, [this]() {
        sidebar_->hide();
        contentArea_->layout()->activate();
        animatePageSwitch(settingsPage_);
        selectNav(false);
    });
        // 实例被彻底删除后同步侧边栏与实例列表
    connect(instanceSettingsPage_, &InstanceSettingsPage::instanceDeleted,
            this, [this](const QString& instanceName) {
                Q_UNUSED(instanceName);
                sidebar_->setCurrentInstance("");
                versionSelectPage_->reload();
            });

    // 启动请求
    connect(sidebar_, &Sidebar::launchRequested, this, &MainWindow::handleLaunch);

    // 侧边栏登录入口：无论成功失败，关闭后刷新一次登录态
    connect(sidebar_, &Sidebar::loginRequested, this, [this]() {
        LoginDialog dlg(this);
        dlg.exec();
        sidebar_->refreshLoginState();
    });

    // 实例选择 —— 属于启动这一支，导航高亮不动
    connect(sidebar_, &Sidebar::openInstanceSelect, this, [this]() {
        sidebar_->hide();
        contentArea_->layout()->activate();
        animatePageSwitch(versionSelectPage_);
        selectNav(true);
    });

    // 实例设置 —— 等同于顶部的「设置」
    connect(sidebar_, &Sidebar::openInstanceSettings, this, [this](const QString& name) {
        sidebar_->hide();
        instanceSettingsPage_->setInstanceName(name);
        contentArea_->layout()->activate();
        animatePageSwitch(instanceSettingsPage_);
        selectNav(false);
    });

    // 从实例选择返回
    connect(versionSelectPage_, &VersionSelectPage::goBack, this, [this]() {
        sidebar_->show();
        contentArea_->layout()->activate();
        animatePageSwitch(homePage());
        selectNav(true);
    });

    // 从实例设置返回
    connect(instanceSettingsPage_, &InstanceSettingsPage::goBack, this, [this]() {
        sidebar_->show();
        contentArea_->layout()->activate();
        animatePageSwitch(homePage());
        selectNav(true);
    });

    // 从全局设置返回
    connect(settingsPage_, &SettingsPage::goBack, this, [this]() {
        sidebar_->show();
        contentArea_->layout()->activate();
        animatePageSwitch(homePage());
        selectNav(true);
    });

    // 背景相关设置改动后立即应用，不必重启启动器
    connect(settingsPage_, &SettingsPage::backgroundSettingsChanged,
            this, &MainWindow::reloadBackgroundSettings);

    // 条款页：同意后切回日志并解锁启动
    connect(disclaimerPanel_, &DisclaimerPanel::agreed, this, [this]() {
        disclaimerAgreed_ = true;
        sidebar_->setLaunchEnabled(true);
        sidebar_->show();
        contentArea_->layout()->activate();
        animatePageSwitch(logPanel_);
        selectNav(true);
    });

    // 登录成功后刷新侧边栏登录态
    connect(versionSelectPage_, &VersionSelectPage::loginStateChanged,
            sidebar_, &Sidebar::refreshLoginState);

    // 同步实例选中状态
    connect(versionSelectPage_, &VersionSelectPage::instanceSelected,
            sidebar_, &Sidebar::setCurrentInstance);

    // 新建实例后下载游戏文件
    connect(versionSelectPage_, &VersionSelectPage::gameDownloadRequested,
            this, &MainWindow::startGameDownload);

    // 实例改名后同步侧边栏与实例列表，避免界面停留在旧名字上
    connect(instanceSettingsPage_, &InstanceSettingsPage::instanceNameChanged,
            this, [this](const QString& oldName, const QString& newName) {
                Q_UNUSED(oldName);
                sidebar_->setCurrentInstance(newName);
                versionSelectPage_->reload();
            });

    // 实例设置页请求补全文件：复用新建实例后的同一条下载流程
    connect(instanceSettingsPage_, &InstanceSettingsPage::gameRepairRequested,
            this, &MainWindow::startGameDownload);
}

QWidget* MainWindow::homePage() const {
    return disclaimerAgreed_ ? static_cast<QWidget*>(logPanel_)
                             : static_cast<QWidget*>(disclaimerPanel_);
}

void MainWindow::selectNav(bool home) {
    if (btnHome_ != nullptr) btnHome_->setChecked(home);
    if (btnSettings_ != nullptr) btnSettings_->setChecked(!home);
}

void MainWindow::handleLaunch(const QString& instanceName) {
    // 未同意启动条款时不允许启动
    if (!disclaimerAgreed_) return;

    // 未登录先引导登录：取消则中止本次启动
    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());
    if (!NewFogL::Config::hasLoggedInAccount(cfg)) {
        LoginDialog login(this);
        if (login.exec() != QDialog::Accepted) return;
        sidebar_->refreshLoginState();
    }

    // 防止连点：上一个流程未结束时不重复拉起进程
    if (launching_) {
        logPanel_->appendLog("已有启动流程在进行中，请等待当前流程结束。");
        return;
    }
    launching_ = true;
    sidebar_->setLaunching(true);

    // 按全局设置处理启动器可见性：方案一隐藏、方案二最小化，
    // 流程结束后统一恢复到前台，避免窗口一去不回
    const QString visibility = QString::fromStdString(cfg.launch.launcherVisibility);
    const bool hideOnLaunch     = visibility.contains("退出后重新打开");
    const bool minimizeOnLaunch = visibility == "游戏启动后隐藏";

    // 切到日志页
    animatePageSwitch(logPanel_);
    logPanel_->setLaunching(true, instanceName);

    if (hideOnLaunch) hide();
    else if (minimizeOnLaunch) showMinimized();

    logPanel_->appendLog("准备启动实例: " + instanceName);

    // 线程持弱引用：窗口提前销毁时不再访问已释放对象
    QPointer<MainWindow> self(this);

    QThread *thread = QThread::create([self, instanceName, hideOnLaunch, minimizeOnLaunch]() {
        // 加载器写出的多版本报告路径；保存到线程结束再交给 UI 线程
        std::string multiVersionReport;

        // 超时弹窗选择"强制关闭"时置 true，LaunchFlow 的守护线程负责终止进程树
        auto abortFlag = std::make_shared<std::atomic<bool>>(false);

        try {
            NewFogL::LaunchFlow::run(instanceName.toStdString(), [self](const std::string& msg) {
                if (!self) return;
                const QString qmsg = QString::fromStdString(msg);
                QMetaObject::invokeMethod(self, [self, qmsg]() {
                    if (!self) return;
                    self->logPanel_->appendLog(qmsg);
                }, Qt::QueuedConnection);
            }, [self, instanceName](const std::string& reason) {
                // 运行环境缺失：切回 UI 线程弹窗，并直达实例的 Java 设置
                // 文档依据：04 号文档 13.8 节
                if (!self) return;

                const QString detail = QString::fromStdString(reason).trimmed();
                QMetaObject::invokeMethod(self, [self, instanceName, detail]() {
                    if (!self) return;

                    QString shown = detail.isEmpty()
                        ? QStringLiteral("未找到模块完整的 Java 17 / 21。")
                        : detail;

                    // 完整路径可能很长，弹窗只显示前 300 个字符，
                    // 完整原因已经写进 launcher.log
                    if (shown.size() > 300) {
                        shown = shown.left(300)
                              + QStringLiteral("\n（完整内容见 launcher.log）");
                    }

                    self->logPanel_->appendLog(
                        QStringLiteral("[环境] 运行环境缺失：") + shown);

                    QString message = QStringLiteral(
                        "当前 Java 环境没有通过模块体检，游戏无法启动。\n\n"
                        "原因：\n");
                    message += shown;
                    message += QStringLiteral(
                        "\n\n可以这样处理：\n"
                        "1. 打开“实例设置 → Java”，为当前实例选择 Java 17 "
                        "或填入可用的 java.exe；\n"
                        "2. 或打开“设置 → Java 运行环境”，检查内置 "
                        "JRE 17 / 21 是否完整；\n"
                        "3. 也可以安装完整 JDK 17（Temurin）后重新选择。");

                    NFDialog dialog(
                        "运行环境缺失", message,
                        false, self, "实例设置", "知道了");
                    if (dialog.exec() == QDialog::Accepted) {
                        self->sidebar_->hide();
                        self->instanceSettingsPage_->setInstanceName(instanceName);
                        self->contentArea_->layout()->activate();
                        self->animatePageSwitch(self->instanceSettingsPage_);
                        self->selectNav(false);
                    }
                }, Qt::QueuedConnection);
            }, [&multiVersionReport](const std::string& path) {
                // 报告解析与弹窗都放到 UI 线程，这里只记录路径
                multiVersionReport = path;
            }, [self](int percent, const std::string& stage) {
                // 加载器阶段与 PROGRESS 行驱动进度条；回调来自读取线程，
                // 必须切回 UI 线程再碰控件
                if (!self) return;
                const QString qstage = QString::fromStdString(stage);
                QMetaObject::invokeMethod(self, [self, percent, qstage]() {
                    if (!self) return;
                    self->logPanel_->setLaunchProgress(percent, qstage);
                }, Qt::QueuedConnection);
            }, [self, abortFlag]() {
                // 超时弹窗：继续等待不打断流程，强制关闭交给守护线程处理
                if (!self) return;
                QMetaObject::invokeMethod(self, [self, abortFlag]() {
                    if (!self) return;
                    NFDialog dialog(
                        "启动时间异常",
                        "当前启动时间异常过长，可能发生死锁。\n\n"
                        "建议先检查日志，或直接强制关闭游戏。\n\n"
                        "是否继续等待？",
                        false, self, "强制关闭", "继续等待");
                    if (dialog.exec() == QDialog::Accepted) {
                        abortFlag->store(true);
                        self->logPanel_->appendLog(
                            "[警告] 已请求强制关闭，等待进程退出...");
                    }
                }, Qt::QueuedConnection);
            }, abortFlag);
        } catch (...) {
            QMetaObject::invokeMethod(self, [self]() {
                if (self) {
                    self->logPanel_->appendLog("[严重错误] 启动线程发生未知异常，已被拦截。");
                }
            }, Qt::QueuedConnection);
        }

        QMetaObject::invokeMethod(self, [self, instanceName, multiVersionReport,
                                          hideOnLaunch, minimizeOnLaunch]() {
            if (!self) return;
            self->launching_ = false;
            self->sidebar_->setLaunching(false);
            self->logPanel_->setLaunching(false);
            self->logPanel_->appendLog("流程结束。");

            // 启动期间隐藏或最小化的窗口在这里恢复
            if (hideOnLaunch || minimizeOnLaunch) {
                self->showNormal();
                self->raise();
                self->activateWindow();
            }

            // 预检发现重复版本：进程已经退出，这里再弹选择框
            if (!multiVersionReport.empty()) {
                self->showMultiVersionDialog(
                    instanceName,
                    QString::fromStdString(multiVersionReport));
            }
        }, Qt::QueuedConnection);
    });

    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void MainWindow::startGameDownload(const QString& instanceName) {
    if (launching_) {
        logPanel_->appendLog("已有流程在进行中，请等待当前流程结束。");
        return;
    }

    launching_ = true;
    sidebar_->setLaunching(true);

    animatePageSwitch(logPanel_);
    logPanel_->setLaunching(true, instanceName);
    logPanel_->setLaunchProgress(0, "准备下载游戏文件");
    logPanel_->appendLog("开始下载实例 [" + instanceName + "] 的游戏文件");

    QPointer<MainWindow> self(this);

    QThread *thread = QThread::create([self, instanceName]() {
        auto onProgress = [self](const NewFogL::GameDownloadProgress& p) {
            if (!self) return;

            // 字节优先，未知总量时退回文件数
            int percent = 0;
            if (p.bytesTotal > 0) {
                percent = static_cast<int>(p.bytesDone * 100 / p.bytesTotal);
            } else if (p.filesTotal > 0) {
                percent = p.filesDone * 100 / p.filesTotal;
            }
            percent = qBound(0, percent, 100);

            const QString stage =
                QString("下载 %1/%2").arg(p.filesDone).arg(p.filesTotal);

            QMetaObject::invokeMethod(self, [self, percent, stage]() {
                if (self) self->logPanel_->setLaunchProgress(percent, stage);
            }, Qt::QueuedConnection);
        };

        std::string error;
        const bool ok = NewFogL::GameDownloader::downloadVanilla(
            instanceName.toStdString(), onProgress, error);

        QMetaObject::invokeMethod(self, [self, ok, error]() {
            if (!self) return;

            self->launching_ = false;
            self->sidebar_->setLaunching(false);

            if (ok) {
                self->logPanel_->setLaunchProgress(100, "下载完成");
                self->logPanel_->appendLog("游戏文件下载完成。");
            } else {
                self->logPanel_->appendLog(
                    "[下载失败] " + QString::fromStdString(error));
            }

            self->logPanel_->setLaunching(false);
            self->sidebar_->refreshLoginState();
        }, Qt::QueuedConnection);
    });

    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void MainWindow::animatePageSwitch(QWidget* targetWidget) {
    QWidget* currentWidget = rightStack_->currentWidget();

    // 同一页面不切换
    if (currentWidget == targetWidget) return;

    // 上一次切换还没播完就收掉旧幕布，连续点击不会叠出多层
    if (veil_) {
        veil_->deleteLater();
        veil_ = nullptr;
    }

    // 幕布：手动定位的子控件，不属于任何布局，因此可以自由移动与淡出
    auto* veil = new QWidget(rightStack_);
    veil_ = veil;
    veil->setStyleSheet(NFTheme::styleSheet("background-color: @bgPage;"));
    const QRect veilRect = rightStack_->rect();
    veil->setGeometry(veilRect);
    veil->raise();
    veil->show();

    auto* veilEffect = new QGraphicsOpacityEffect(veil);
    veil->setGraphicsEffect(veilEffect);
    veilEffect->setOpacity(0.0);

    // ---- 第一拍：幕布合上，70ms 线性（对应 PCL 退出动画的参数）----
    auto* rise = new QPropertyAnimation(veilEffect, "opacity", this);
    rise->setDuration(kVeilRiseMs);
    rise->setStartValue(0.0);
    rise->setEndValue(1.0);
    rise->setEasingCurve(QEasingCurve::Linear);

    connect(rise, &QPropertyAnimation::finished, this, [=]() {
        // ---- 第二拍：幕布已完全遮住内容区，在背后切页 ----
        rightStack_->setCurrentWidget(targetWidget);

        // ---- 第三拍：幕布按 PCL 的进入参数掀开 ----
        // 纵向 16px（前段 5px / 250ms OutFluent，后段 11px / 350ms OutBack）
        // 横向 10px（对应 PCL 滚动条的横向位移，350ms OutFluent）
        // 透明度 350ms OutQuad（对应 PCL 的 AniEaseOutFluent Weak）
        auto* unveil = new QPropertyAnimation(veilEffect, "opacity", this);
        unveil->setDuration(kVeilUnveilMs);
        unveil->setStartValue(1.0);
        unveil->setEndValue(0.0);
        unveil->setEasingCurve(QEasingCurve::OutQuad);

        auto* drift = new QVariantAnimation(this);
        drift->setDuration(kVeilUnveilMs);
        drift->setStartValue(0.0);
        drift->setEndValue(1.0);
        drift->setEasingCurve(QEasingCurve::Linear); // 曲线由下面自行计算
        connect(drift, &QVariantAnimation::valueChanged, veil,
            [veil, veilRect](const QVariant& value) {
                const double t  = value.toDouble();
                const double t1 = qMin(t * kVeilUnveilMs / kVeilSlideMs, 1.0);

                const int shiftY = qRound(5.0 * easeOutFluent(t1, 3)
                                          + 11.0 * easeOutBack(t));
                const int shiftX = qRound(kVeilShiftX * easeOutFluent(t, 3));

                veil->setGeometry(veilRect.translated(-shiftX, -shiftY));
            });

        connect(unveil, &QPropertyAnimation::finished, this, [this, veil]() {
            if (veil_ == veil) veil_ = nullptr;
        });
        connect(unveil, &QPropertyAnimation::finished, veil, &QWidget::deleteLater);
        unveil->start(QAbstractAnimation::DeleteWhenStopped);
        drift->start(QAbstractAnimation::DeleteWhenStopped);
    });

    rise->start(QAbstractAnimation::DeleteWhenStopped);
}

void MainWindow::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        #mainContainer {
            background-color: @bgPanel;
            border-radius: 8px;
            border: 1px solid @borderInput;
        }
        #titleBar {
            background-color: qlineargradient(x1:0, y1:0, x2:1, y2:0,
                stop:0 @titleFrom,
                stop:0.5 @titleMid,
                stop:1 @titleTo);
            border-top-left-radius: 8px;
            border-top-right-radius: 8px;
        }

        QLabel#launcherName {
            color: @textOnAccent;
            font-size: 16px;
            font-weight: bold;
            letter-spacing: 1px;
            background: transparent;
        }

        QPushButton#btnNav {
            background: transparent;
            color: @textOnAccent;
            border: none;
            font-size: 14px;
            padding: 0 12px;
            text-align: center;
        }
        QPushButton#btnNav:hover {
            background: @overlayWhite;
            border-radius: 4px;
        }
        /* 当前所在的那一边：底色加高亮，并用加粗与悬停态区分开 */
        QPushButton#btnNav:checked {
            background: @overlayWhite;
            border-radius: 4px;
            font-weight: bold;
        }

        QPushButton#btnSys {
            background: transparent;
            color: @textOnAccent;
            border: none;
            font-size: 14px;
        }
        QPushButton#btnSys:hover { background: @overlayWhite; }

        QPushButton#btnClose {
            background: transparent;
            color: @textOnAccent;
            border: none;
            font-size: 14px;
        }
        QPushButton#btnClose:hover {
            background: @closeHover;
            border-top-right-radius: 8px;
        }

        #contentArea {
            background-color: @bgPage;
            border-bottom-left-radius: 8px;
            border-bottom-right-radius: 8px;
        }

        #rightStack { background-color: transparent; }
    )"));
}

void MainWindow::showMultiVersionDialog(const QString& instanceName,
                                        const QString& reportPath) {
    NewFogL::MultiVersionReport report;
    std::string parseError;

    if (!NewFogL::LaunchFlow::loadMultiVersionReport(reportPath.toStdString(),
                                                     report, parseError)) {
        const QString detail = QString::fromStdString(parseError);
        logPanel_->appendLog("[多版本] 报告解析失败：" + detail);

        NFDialog dialog(
            "重复版本处理失败",
            QStringLiteral(
                "加载器检测到了重复版本，但启动器无法读取处理报告。\n\n"
                "报告路径：\n%1\n\n"
                "原因：\n%2\n\n"
                "请打开实例的 mods 目录，手动只保留一个版本后重试。")
                .arg(reportPath, detail),
            false, this);
        dialog.exec();
        return;
    }

    logPanel_->appendLog(
        QStringLiteral("[多版本] 检测到 %1 组重复版本，等待选择保留版本。")
            .arg(static_cast<int>(report.conflicts.size())));

    MultiVersionDialog dialog(report, instanceName, this);
    if (dialog.exec() != QDialog::Accepted) {
        logPanel_->appendLog("[多版本] 已取消处理，本次启动中止。");
        return;
    }

    const QString modsDir = QString::fromStdString(
        NewFogL::PathResolver::getInstanceModsDir(instanceName.toStdString()));

    QStringList kept;
    QStringList disabled;
    QStringList failed;

    for (int i = 0; i < static_cast<int>(report.conflicts.size()); ++i) {
        const NewFogL::MultiVersionConflict& conflict = report.conflicts[i];

        const QString displayName = QString::fromStdString(conflict.displayName);
        const QString modId = QString::fromStdString(conflict.modId);
        const QString label = displayName.isEmpty()
            ? modId
            : QStringLiteral("%1（%2）").arg(displayName, modId);

        const QString selected = dialog.selectedJarPath(i);
        if (selected.isEmpty()) {
            failed << QStringLiteral("%1：没有选中要保留的版本").arg(label);
            continue;
        }

        // 先算清每个候选的真实路径，确认选中的文件确实存在
        QStringList candidatePaths;
        candidatePaths.reserve(static_cast<int>(conflict.candidates.size()));
        for (const auto& candidate : conflict.candidates) {
            QString jarPath = QString::fromStdString(candidate.jarPath);
            if (jarPath.isEmpty() || QFileInfo(jarPath).isRelative()) {
                jarPath = QDir(modsDir).filePath(
                    QString::fromStdString(candidate.jarFile));
            }
            candidatePaths.append(QFileInfo(jarPath).absoluteFilePath());
        }

        const QString selectedPath = QFileInfo(
            QFileInfo(selected).isRelative()
                ? QDir(modsDir).filePath(selected)
                : selected).absoluteFilePath();
        const int selectedIndex = candidatePaths.indexOf(selectedPath);
        if (selectedIndex < 0) {
            failed << QStringLiteral("%1：选中的文件不在候选列表中").arg(label);
            continue;
        }
        if (!QFileInfo::exists(selectedPath)) {
            failed << QStringLiteral("%1：选中的文件已不存在，本组未做改动").arg(label);
            continue;
        }

        // 先检查目标文件，避免改名到一半才发现冲突
        QVector<int> pending;
        bool blocked = false;
        for (int j = 0; j < candidatePaths.size(); ++j) {
            if (j == selectedIndex) {
                continue;
            }

            const QString jarPath = candidatePaths.at(j);
            if (!QFileInfo::exists(jarPath)) {
                continue;
            }
            if (jarPath.endsWith(QStringLiteral(".disabled"),
                                 Qt::CaseInsensitive)) {
                continue;
            }

            const QString targetPath = jarPath + QStringLiteral(".disabled");
            if (QFileInfo::exists(targetPath)) {
                failed << QStringLiteral("%1：已存在 %2，未覆盖")
                    .arg(QFileInfo(jarPath).fileName(),
                         QFileInfo(targetPath).fileName());
                blocked = true;
                continue;
            }
            pending.append(j);
        }

        // 目标冲突时整组跳过，保证不会只停用一半
        if (blocked) {
            continue;
        }

        struct RenameRecord {
            QString from;
            QString to;
        };
        QVector<RenameRecord> renamed;
        QString renameError;

        for (int j : pending) {
            const QString jarPath = candidatePaths.at(j);
            const QString targetPath = jarPath + QStringLiteral(".disabled");
            if (!QFile::rename(jarPath, targetPath)) {
                renameError = QStringLiteral("%1：改名失败")
                    .arg(QFileInfo(jarPath).fileName());
                break;
            }
            renamed.append(RenameRecord{jarPath, targetPath});
        }

        // 改名失败时回滚本组已改名的文件，保持 mods 目录原状
        if (!renameError.isEmpty()) {
            failed << renameError;
            for (int k = renamed.size() - 1; k >= 0; --k) {
                const RenameRecord& record = renamed.at(k);
                if (QFile::rename(record.to, record.from)) {
                    logPanel_->appendLog(
                        "[多版本] 已回滚 " + QFileInfo(record.from).fileName());
                } else {
                    failed << QStringLiteral(
                        "%1：回滚失败，请手动改回原名")
                        .arg(QFileInfo(record.from).fileName());
                }
            }
            continue;
        }

        kept << QStringLiteral("%1  %2")
            .arg(label,
                 QString::fromStdString(
                     conflict.candidates[selectedIndex].version));

        for (const RenameRecord& record : renamed) {
            disabled << QStringLiteral("%1 → %2")
                .arg(QFileInfo(record.from).fileName(),
                     QFileInfo(record.to).fileName());
            logPanel_->appendLog(
                "[多版本] 已停用 " + QFileInfo(record.from).fileName());
        }
    }

    QString message;
    if (!kept.isEmpty()) {
        message += QStringLiteral("已保留：\n")
            + kept.join(QStringLiteral("\n")) + QStringLiteral("\n\n");
    }
    if (!disabled.isEmpty()) {
        message += QStringLiteral("已停用：\n")
            + disabled.join(QStringLiteral("\n")) + QStringLiteral("\n\n");
    }
    if (!failed.isEmpty()) {
        message += QStringLiteral("未能处理：\n")
            + failed.join(QStringLiteral("\n")) + QStringLiteral("\n\n");
    }
    message += QStringLiteral(
        "说明：停用只是把文件名改为 .jar.disabled，文件仍然留在 mods 目录，"
        "随时可以改回来。\n\n");

    const bool canRetry = failed.isEmpty();
    message += canRetry
        ? QStringLiteral("现在可以重新启动实例。")
        : QStringLiteral("请先按上面的提示手动处理后，再重新启动。");

    NFDialog resultDialog(
        "重复版本处理结果", message, false, this,
        canRetry ? QStringLiteral("重新启动") : QStringLiteral("知道了"),
        canRetry ? QStringLiteral("稍后") : QStringLiteral("关闭"));
    if (resultDialog.exec() == QDialog::Accepted && canRetry) {
        logPanel_->appendLog("[多版本] 已按选择调整版本，准备重新启动。");
        handleLaunch(instanceName);
    }
}