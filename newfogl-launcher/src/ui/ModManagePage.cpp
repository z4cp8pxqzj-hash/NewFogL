#include "ModManagePage.h"

#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QListWidgetItem>
#include <QPixmap>
#include <QIcon>
#include <QMouseEvent>
#include <QItemSelectionModel>
#include <QDesktopServices>
#include <QUrl>
#include <QMimeData>
#include <QDragEnterEvent>
#include <QDragMoveEvent>
#include <QDragLeaveEvent>
#include <QDropEvent>
#include <QProcess>
#include <QFileDialog>
#include <QShortcut>
#include <QKeySequence>
#include <QFontMetrics>
#include <QGraphicsDropShadowEffect>

#include "NFListWidget.h"
#include "NFButton.h"
#include "NFDialog.h"
#include "NFTheme.h"
#include "resource/ModJarReader.h"
#include "core/PathResolver.h"
#include "fs/FileUtil.h"
#include "pack/PendingMod.h"

namespace {

// 禁用态的扩展名，启用与禁用之间的切换就是加上/去掉它
const QLatin1String kDisabledSuffix(".disabled");

// 列表项存放的数据角色
constexpr int kRoleFilePath    = Qt::UserRole;      // 完整文件路径
constexpr int kRoleModId       = Qt::UserRole + 2;  // modid
constexpr int kRoleVersion     = Qt::UserRole + 3;  // 版本号
constexpr int kRoleLoader      = Qt::UserRole + 4;  // 加载器归属
constexpr int kRolePending     = Qt::UserRole + 5;  // 是否为待下载占位项
constexpr int kRolePendingUrl  = Qt::UserRole + 6;  // 占位项的下载 / 项目页地址
constexpr int kRolePendingDesc = Qt::UserRole + 7;  // 占位项的详细说明
// 禁用态角色与列表绘制代理共用同一定义
constexpr int kRoleDisabled    = NFListWidget::kRoleDisabled;

constexpr int kListIconSize = 24;  // 列表图标尺寸，与 NFListWidget 绘制代理一致
constexpr int kIconPixSize  = 48;  // 图标按 2 倍像素生成，高分屏缩放后更清晰

// 浮动操作条几何
constexpr int kBarHeight    = 48;   // 操作条高度
constexpr int kBarBottomGap = 10;   // 操作条底边距页面底边
constexpr int kBarReserve   = 76;   // 操作条可见时页面主布局保留的底部边距

// 按下后位移超过该值（曼哈顿距离）才算跨行滑动
constexpr int kSwipeSlop = 4;

/**
 * 把文件名规整为可读的显示名
 *
 * 去掉 .disabled 与 .jar 后缀
 *
 * @param fileName 原始文件名
 * @return 回退用的显示名
 */
QString baseFileName(const QString& fileName) {
    QString name = fileName;
    if (name.endsWith(kDisabledSuffix, Qt::CaseInsensitive))
        name.chop(kDisabledSuffix.size());
    if (name.endsWith(".jar", Qt::CaseInsensitive))
        name.chop(4);
    return name;
}

/**
 * 把图标字节转为列表用的图标
 *
 * @param data 图标字节
 * @return 图标；数据无效时返回空图标
 */
QIcon makeIcon(const QByteArray& data) {
    if (data.isEmpty()) return QIcon();

    QPixmap pix;
    if (!pix.loadFromData(data)) return QIcon();

    return QIcon(pix.scaled(kIconPixSize, kIconPixSize,
                            Qt::KeepAspectRatio, Qt::SmoothTransformation));
}

/**
 * 判断拖拽内容里是否含有可导入的本地 jar
 *
 * 只看扩展名，不读文件内容，避免拖拽期间做磁盘操作
 *
 * @param mime 拖拽携带的数据
 * @return 含有至少一个 jar 返回 true
 */
bool hasLocalJar(const QMimeData *mime) {
    if (!mime || !mime->hasUrls()) return false;

    const QList<QUrl> urls = mime->urls();
    for (const QUrl& url : urls) {
        if (!url.isLocalFile()) continue;
        if (QFileInfo(url.toLocalFile()).fileName().endsWith(".jar", Qt::CaseInsensitive))
            return true;
    }
    return false;
}

} // namespace

/**
 * ModManagePage.cpp - Mod 管理页面实现
 *
 * 职责：
 *   · setupUi：工具条（搜索 + 打开文件夹 / 从文件安装 / 刷新 / 全选）
 *     + 状态过滤标签 + 列表 + 空状态提示 + 底部浮动操作条
 *   · reloadMods：用 QDir 扫描 mods 目录，逐个读取元数据后重建列表，
 *     普通 Mod 行两行呈现（显示名 + "modid · 版本 · 加载器 · 体积"）
 *   · 选中：单击切换选中（PCL 式，再点取消），Ctrl 加选，Shift 范围选，
 *     按住左键跨行滑动批量选，Ctrl+A 全选可见项，Esc 清空选择
 *   · 选中非空时底部浮出操作条：计数 + 启用 / 禁用 / 删除 / 取消选择，
 *     按钮可用性按选中集合内容实时计算
 *   · 每行悬停右侧浮出操作按钮：打开 / 启用|禁用|下载 / 删除
 *   · dropEvent：把拖入的 jar 复制进当前实例的 mods 目录
 *
 * 说明：
 *   · 启用与禁用通过重命名实现，数据层逻辑与旧版一致
 *   · 删除是永久删除，比 PCL 的"默认进回收站"更保守，因此保留二次确认
 *   · 搜索与过滤标签可叠加；没有对应项的标签自动收起
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *
 * @author NewFogL
 * @since 1.0.0
 */
ModManagePage::ModManagePage(QWidget *parent) : QWidget(parent) {
    setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
    // 打开本页后即可直接接收从资源管理器拖来的 jar
    setAcceptDrops(true);
    setupUi();
    setupStyle();

    // 列表的鼠标事件由本页接管：点选切换、滑动选、悬停按钮命中都自己实现
    modList_->viewport()->installEventFilter(this);

    // 快捷键只在列表持有焦点时生效，避免与搜索框的 Ctrl+A / Esc 冲突
    auto *selectAllShortcut = new QShortcut(QKeySequence(Qt::CTRL | Qt::Key_A), this);
    connect(selectAllShortcut, &QShortcut::activated, this, [this]() {
        if (modList_->hasFocus()) selectAllVisible(true);
    });

    auto *clearShortcut = new QShortcut(QKeySequence(Qt::Key_Escape), this);
    connect(clearShortcut, &QShortcut::activated, this, [this]() {
        if (modList_->hasFocus()) {
            modList_->clearSelection();
            modList_->setCurrentRow(-1);
        }
    });

    reloadMods();
}

void ModManagePage::setInstanceName(const QString& instanceName) {
    instanceName_ = instanceName;
    // 每次进入都重新扫描，避免外部新增或删除 Mod 后显示过期
    reloadMods();
}

QString ModManagePage::modsDirPath() const {
    if (instanceName_.isEmpty() || instanceName_ == "未选择实例") return QString();
    return QString::fromStdString(
        NewFogL::PathResolver::getInstanceModsDir(instanceName_.toStdString()));
}

void ModManagePage::setupUi() {
    pageLayout_ = new QVBoxLayout(this);
    pageLayout_->setContentsMargins(20, 20, 20, 20);
    pageLayout_->setSpacing(12);

    // ===== 1. 工具条 =====
    auto *toolbar = new QWidget(this);
    toolbar->setObjectName("modToolbar");
    auto *toolLayout = new QVBoxLayout(toolbar);
    toolLayout->setContentsMargins(15, 12, 15, 12);
    toolLayout->setSpacing(10);

    searchEdit_ = new QLineEdit(toolbar);
    searchEdit_->setPlaceholderText("搜索 Mod…（支持 modid 与显示名）");
    searchEdit_->setClearButtonEnabled(true);
    toolLayout->addWidget(searchEdit_);

    // 按钮行：左端操作按钮，右端全选
    auto *buttonRow = new QHBoxLayout();
    buttonRow->setSpacing(12);

    // NFButton 没有 sizeHint 覆盖，宽度必须显式给定，否则会被布局撑满
    btnOpenFolder_ = new NFButton("打开文件夹", toolbar);
    btnOpenFolder_->setStyleType(NFButton::StyleType::Outline);
    btnOpenFolder_->setFixedHeight(30);
    btnOpenFolder_->setFixedWidth(96);

    btnInstall_ = new NFButton("从文件安装", toolbar);
    btnInstall_->setStyleType(NFButton::StyleType::Outline);
    btnInstall_->setFixedHeight(30);
    btnInstall_->setFixedWidth(96);

    btnBrowse_ = new NFButton("浏览下载", toolbar);
    btnBrowse_->setStyleType(NFButton::StyleType::Outline);
    btnBrowse_->setFixedHeight(30);
    btnBrowse_->setFixedWidth(96);
    connect(btnBrowse_, &NFButton::clicked, this, [this]() {
        if (instanceName_.isEmpty() || instanceName_ == "未选择实例") {
            NFDialog dlg("提示", "请先选择一个实例。", false, this);
            dlg.exec();
            return;
        }
        // 下载页是 InstanceSettingsPage 页面栈里的一个页面，这里只发请求
        emit browseRequested();
    });

    btnRefresh_ = new NFButton("刷新", toolbar);
    btnRefresh_->setStyleType(NFButton::StyleType::Outline);
    btnRefresh_->setFixedHeight(30);
    btnRefresh_->setFixedWidth(64);

    btnSelectAll_ = new NFButton("全选", toolbar);
    btnSelectAll_->setStyleType(NFButton::StyleType::Outline);
    btnSelectAll_->setFixedHeight(30);
    btnSelectAll_->setFixedWidth(64);

    buttonRow->addWidget(btnOpenFolder_);
    buttonRow->addWidget(btnInstall_);
    buttonRow->addWidget(btnBrowse_);
    buttonRow->addWidget(btnRefresh_);
    buttonRow->addStretch();
    buttonRow->addWidget(btnSelectAll_);
    toolLayout->addLayout(buttonRow);
    pageLayout_->addWidget(toolbar);

    // ===== 2. 加载器分类子页 =====
    // 四个分类常驻，用主色表示当前所在子页；计数不受搜索与状态过滤影响
    auto *categoryRow = new QHBoxLayout();
    categoryRow->setSpacing(8);

    auto makeCategoryChip = [this](const QString& text) {
        auto *chip = new NFButton(text, this);
        chip->setStyleType(NFButton::StyleType::Outline);
        chip->setFixedHeight(28);
        chip->setFontSize(12);
        chip->setFixedWidth(96); // 初值，updateCategoryChips() 会按文字收紧
        return chip;
    };

    catAll_      = makeCategoryChip("所有 Mod");
    catForge_    = makeCategoryChip("Forge Mod");
    catFabric_   = makeCategoryChip("Fabric Mod");
    catNeoForge_ = makeCategoryChip("NeoForge Mod");

    categoryRow->addWidget(catAll_);
    categoryRow->addWidget(catForge_);
    categoryRow->addWidget(catFabric_);
    categoryRow->addWidget(catNeoForge_);
    categoryRow->addStretch();
    pageLayout_->addLayout(categoryRow);

    // ===== 3. 状态过滤标签行 =====
    auto *chipRow = new QHBoxLayout();
    chipRow->setSpacing(8);

    auto makeChip = [this](const QString& text) {
        auto *chip = new NFButton(text, this);
        chip->setStyleType(NFButton::StyleType::Outline);
        chip->setFixedHeight(26);
        chip->setFontSize(12);
        chip->setFixedWidth(60); // 初值，setChip() 会按文字收紧
        chip->hide();            // 初值，updateFilterChips() 决定显隐
        return chip;
    };

    chipAll_      = makeChip("全部");
    chipEnabled_  = makeChip("启用");
    chipDisabled_ = makeChip("禁用");
    chipPending_  = makeChip("待下载");

    chipRow->addWidget(chipAll_);
    chipRow->addWidget(chipEnabled_);
    chipRow->addWidget(chipDisabled_);
    chipRow->addWidget(chipPending_);
    chipRow->addStretch();
    pageLayout_->addLayout(chipRow);

    // ===== 4. Mod 列表 =====
    modList_ = new NFListWidget(this);
    modList_->setObjectName("modList");
    modList_->setIconSize(QSize(kListIconSize, kListIconSize));
    // 放开多选；单击切换 / Ctrl / Shift / 滑动具体语义由本页 eventFilter 实现
    modList_->setSelectionMode(QAbstractItemView::ExtendedSelection);
    // 行内悬停按钮只对本页打开，版本选择等其它列表页保持默认关闭
    modList_->setRowActionsEnabled(true);
    pageLayout_->addWidget(modList_, 1);

    // 空状态提示：铺在列表中央，不拦截鼠标
    emptyLabel_ = new QLabel(this);
    emptyLabel_->setObjectName("emptyLabel");
    emptyLabel_->setAlignment(Qt::AlignCenter);
    emptyLabel_->setWordWrap(true);
    emptyLabel_->setAttribute(Qt::WA_TransparentForMouseEvents, true);
    emptyLabel_->hide();

    // ===== 5. 底部浮动操作条（不进布局，手动定位） =====
    selectBar_ = new QWidget(this);
    selectBar_->setObjectName("selectBar");
    selectBar_->setFixedHeight(kBarHeight);
    auto *barLayout = new QHBoxLayout(selectBar_);
    barLayout->setContentsMargins(16, 0, 16, 0);
    barLayout->setSpacing(8);

    barLabel_ = new QLabel(selectBar_);
    barLabel_->setObjectName("barLabel");
    barLabel_->setFixedWidth(110); // 留出"已选择 999 个"的宽度

    barEnable_ = new NFButton("启用", selectBar_);
    barEnable_->setStyleType(NFButton::StyleType::Normal);
    barEnable_->setFixedHeight(30);
    barEnable_->setFixedWidth(64);

    barDisable_ = new NFButton("禁用", selectBar_);
    barDisable_->setStyleType(NFButton::StyleType::Normal);
    barDisable_->setFixedHeight(30);
    barDisable_->setFixedWidth(64);

    barDelete_ = new NFButton("删除", selectBar_);
    barDelete_->setStyleType(NFButton::StyleType::Danger);
    barDelete_->setFixedHeight(30);
    barDelete_->setFixedWidth(64);

    barClear_ = new NFButton("取消选择", selectBar_);
    barClear_->setStyleType(NFButton::StyleType::Outline);
    barClear_->setFixedHeight(30);
    barClear_->setFixedWidth(96);

    barLayout->addWidget(barLabel_);
    barLayout->addStretch();
    barLayout->addWidget(barEnable_);
    barLayout->addWidget(barDisable_);
    barLayout->addWidget(barDelete_);
    barLayout->addWidget(barClear_);

    // 阴影把操作条从列表上"托"起来
    auto *barShadow = new QGraphicsDropShadowEffect(this);
    barShadow->setBlurRadius(18);
    barShadow->setOffset(0, 3);
    barShadow->setColor(QColor(31, 31, 31, 64));
    selectBar_->setGraphicsEffect(barShadow);
    selectBar_->hide();

    // ===== 6. 拖拽提示层 =====
    dragOverlay_ = new QLabel("松开鼠标即可导入到当前实例", this);
    dragOverlay_->setObjectName("dragOverlay");
    dragOverlay_->setAlignment(Qt::AlignCenter);
    // 让拖拽事件落到下层的列表与页面，提示层本身不接事件
    dragOverlay_->setAttribute(Qt::WA_TransparentForMouseEvents, true);
    dragOverlay_->setGeometry(rect());
    dragOverlay_->hide();

    // ===== 7. 信号与槽 =====
    connect(searchEdit_, &QLineEdit::textChanged, this, [this](const QString&) {
        applyFilter();
    });

    connect(btnOpenFolder_, &NFButton::clicked, this, [this]() {
        const QString dirPath = modsDirPath();
        if (dirPath.isEmpty()) {
            NFDialog dlg("提示", "请先选择一个实例。", false, this);
            dlg.exec();
            return;
        }
        // 目录不存在时先建出来，避免打开一个不存在的路径
        if (!NewFogL::FileUtil::exists(dirPath.toStdString())) {
            NewFogL::FileUtil::createDirectories(dirPath.toStdString());
        }
        QDesktopServices::openUrl(QUrl::fromLocalFile(dirPath));
    });

    connect(btnInstall_, &NFButton::clicked, this, [this]() {
        const QString dirPath = modsDirPath();
        if (dirPath.isEmpty()) {
            NFDialog dlg("提示", "请先选择一个实例。", false, this);
            dlg.exec();
            return;
        }

        const QStringList files = QFileDialog::getOpenFileNames(
            this, "从文件安装 Mod", QString(), "Mod 压缩包 (*.jar)");
        if (files.isEmpty()) return;

        // 用户真选了文件才建目录，避免取消选择也留下空目录
        if (!NewFogL::FileUtil::exists(dirPath.toStdString())) {
            NewFogL::FileUtil::createDirectories(dirPath.toStdString());
        }

        QStringList imported, skipped, failed;
        importJars(files, imported, skipped, failed);
        reloadMods();
        reportImport(imported, skipped, failed);
    });

    connect(btnRefresh_, &NFButton::clicked, this, [this]() { reloadMods(); });
    connect(btnSelectAll_, &NFButton::clicked, this, [this]() { toggleSelectAll(); });

    connect(catAll_, &NFButton::clicked, this, [this]() {
        switchCategory(Category::All);
    });
    connect(catForge_, &NFButton::clicked, this, [this]() {
        switchCategory(Category::Forge);
    });
    connect(catFabric_, &NFButton::clicked, this, [this]() {
        switchCategory(Category::Fabric);
    });
    connect(catNeoForge_, &NFButton::clicked, this, [this]() {
        switchCategory(Category::NeoForge);
    });

    connect(chipAll_, &NFButton::clicked, this, [this]() {
        activeFilter_ = Filter::All;
        applyFilter();
    });
    connect(chipEnabled_, &NFButton::clicked, this, [this]() {
        activeFilter_ = Filter::Enabled;
        applyFilter();
    });
    connect(chipDisabled_, &NFButton::clicked, this, [this]() {
        activeFilter_ = Filter::Disabled;
        applyFilter();
    });
    connect(chipPending_, &NFButton::clicked, this, [this]() {
        activeFilter_ = Filter::Pending;
        applyFilter();
    });

    connect(modList_, &QListWidget::itemSelectionChanged, this, [this]() {
        refreshSelectionUi();
    });

    connect(barEnable_, &NFButton::clicked, this, [this]() {
        applyEnable(targetItems(), true);
    });
    connect(barDisable_, &NFButton::clicked, this, [this]() {
        applyEnable(targetItems(), false);
    });
    connect(barDelete_, &NFButton::clicked, this, [this]() {
        doDelete(targetItems());
    });
    connect(barClear_, &NFButton::clicked, this, [this]() {
        modList_->clearSelection();
        modList_->setCurrentRow(-1);
    });
}

void ModManagePage::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        ModManagePage { background-color: @bgPage; }

        QWidget#modToolbar {
            background-color: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 8px;
        }

        QLineEdit {
            background-color: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 4px;
            padding: 6px;
            font-size: 13px;
        }
        QLineEdit:focus {
            border: 1px solid @accent;
            background-color: @bgPanel;
        }

        QLabel { font-size: 13px; color: @textPrimary; }
        QLabel#emptyLabel { color: @textMuted; font-size: 14px; }
        QLabel#barLabel { color: @textMuted; font-size: 13px; }

        QWidget#selectBar {
            background-color: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 10px;
        }

        QLabel#dragOverlay {
            background-color: @overlayBlue;
            border: 2px dashed @accent;
            border-radius: 8px;
            color: @accent;
            font-size: 15px;
            font-weight: bold;
        }
    )"));
}

void ModManagePage::reloadFromDisk() {
    reloadMods();
}

void ModManagePage::reloadMods() {
    modList_->clear();

    const QString dirPath = modsDirPath();
    if (!dirPath.isEmpty()) {
        QDir dir(dirPath);
        const QFileInfoList entries = dir.entryInfoList(
            QStringList() << "*.jar" << "*.jar.disabled",
            QDir::Files | QDir::NoDotAndDotDot, QDir::Name);

        // 先读全部元数据，再按整个包的加载器倾向决定双清单包的展示归属
        struct LoadedMod {
            QFileInfo file;
            NewFogL::ModJarReader::ModInfo meta;
            bool disabled = false;
        };
        QList<LoadedMod> loaded;
        int fabricOnly = 0;
        int forgeOnly = 0;
        int neoOnly = 0;

        for (const QFileInfo& fileInfo : entries) {
            LoadedMod one;
            one.file = fileInfo;
            one.disabled = fileInfo.fileName().endsWith(
                kDisabledSuffix, Qt::CaseInsensitive);
            one.meta = NewFogL::ModJarReader::read(fileInfo.absoluteFilePath());
            loaded.append(one);

            const bool fabric = one.meta.hasFabricManifest;
            const bool forge  = one.meta.hasForgeManifest;
            const bool neo    = one.meta.hasNeoManifest;
            if (fabric && !forge && !neo) ++fabricOnly;
            else if (forge && !fabric && !neo) ++forgeOnly;
            else if (neo && !fabric && !forge) ++neoOnly;
        }

        // 与加载器 MetadataScanner 的规则一致：包以 Forge / NeoForge 为主时，
        // 同时带 Fabric 清单的通用 jar 也按主加载器展示
        QString preferred;
        const int forgeSide = forgeOnly + neoOnly;
        if (forgeSide >= 5 && forgeSide >= fabricOnly * 2) {
            preferred = neoOnly > forgeOnly ? "NeoForge" : "Forge";
        }

        for (const LoadedMod& one : loaded) {
            const QFileInfo& fileInfo = one.file;
            const QString fileName = fileInfo.fileName();
            const NewFogL::ModJarReader::ModInfo& meta = one.meta;

            QString loaderName = meta.loaderName;
            if (preferred == "Forge" && meta.hasForgeManifest
                    && loaderName.compare("Fabric", Qt::CaseInsensitive) == 0) {
                loaderName = "Forge";
            } else if (preferred == "NeoForge" && meta.hasNeoManifest
                    && loaderName.compare("Fabric", Qt::CaseInsensitive) == 0) {
                loaderName = "NeoForge";
            }

            // 禁用态交给绘制代理表达（删除线 + 图标角标），名字不再拼后缀
            QString displayName = meta.ok ? meta.name : baseFileName(fileName);
            if (displayName.isEmpty()) displayName = baseFileName(fileName);

            auto* item = new QListWidgetItem(displayName, modList_);
            item->setData(kRoleFilePath, fileInfo.absoluteFilePath());
            item->setData(kRoleDisabled, one.disabled);
            item->setData(kRoleModId, meta.modId);
            item->setData(kRoleVersion, meta.version);
            item->setData(kRoleLoader, loaderName);
            item->setIcon(makeIcon(meta.iconData));

            // 第二行：modid · 版本 · 加载器 · 体积，缺哪个省哪个
            QStringList parts;
            if (!meta.modId.isEmpty()) parts << meta.modId;
            if (!meta.version.isEmpty()) parts << meta.version;
            if (!loaderName.isEmpty()) parts << loaderName;
            parts << QString::number(fileInfo.size() / 1048576.0, 'f', 1) + " MB";
            item->setData(NFListWidget::kRoleSubText, parts.join(QStringLiteral(" · ")));

            item->setToolTip(QString("%1\nmodid：%2\n版本：%3\n加载器：%4\n体积：%5 MB")
                                 .arg(fileName)
                                 .arg(meta.modId.isEmpty() ? "未知" : meta.modId)
                                 .arg(meta.version.isEmpty() ? "未知" : meta.version)
                                 .arg(loaderName.isEmpty() ? "未知" : loaderName)
                                 .arg(fileInfo.size() / 1048576.0, 0, 'f', 1));
        }

        // 待下载占位项：来自整合包导入，红色显示，不参与加载
        const QFileInfoList pendingFiles = dir.entryInfoList(
            QStringList() << "*.pending",
            QDir::Files | QDir::NoDotAndDotDot, QDir::Name);

        for (const QFileInfo& pendingFile : pendingFiles) {
            NewFogL::PendingMod::Info info;
            if (!NewFogL::PendingMod::read(pendingFile.absoluteFilePath().toStdString(), info))
                continue;

            // 真文件已就位时不再展示（不改磁盘，避免扫描过程产生副作用）
            const QString realPath =
                pendingFile.absolutePath() + "/" + QString::fromStdString(info.fileName);
            if (QFileInfo::exists(realPath)) continue;

            QString title = QString::fromStdString(info.displayName);
            if (title.isEmpty()) title = QString::fromStdString(info.fileName);
            title = "【待下载】" + title;

            // 第二行直接写清去哪下、怎么下
            QStringList lines;
            if (!info.url.empty())
                lines << QString("直链：%1").arg(QString::fromStdString(info.url));
            if (!info.pageUrl.empty() && info.pageUrl != info.url)
                lines << QString("页面：%1").arg(QString::fromStdString(info.pageUrl));
            if (lines.isEmpty())
                lines << "获取方式：请向整合包作者索取该文件";
            if (!info.note.empty())
                lines << QString("说明：%1").arg(QString::fromStdString(info.note));
            const QString subText = lines.join("\n");

            auto* item = new QListWidgetItem(title, modList_);
            item->setData(kRoleFilePath, pendingFile.absoluteFilePath());
            item->setData(kRoleDisabled, false);
            item->setData(kRolePending, true);
            item->setData(kRolePendingUrl,
                QString::fromStdString(info.pageUrl.empty() ? info.url : info.pageUrl));
            item->setData(kRolePendingDesc, subText);
            item->setData(NFListWidget::kRoleSubText, subText);
            item->setData(NFListWidget::kRoleWarn, true);
            item->setToolTip(QString("%1\n待下载文件：%2")
                                 .arg(subText)
                                 .arg(QString::fromStdString(info.fileName)));
        }
    }

    // 重建后选中自然清空；不再自动选中任何一行
    modList_->setCurrentRow(-1);
    lastClickRow_ = -1;
    applyFilter();
    refreshSelectionUi();
}

void ModManagePage::applyFilter() {
    updateCategoryChips();

    const QString key = searchEdit_->text().trimmed();
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);
        const bool visible = matchesCategory(item)
            && matchesSearch(item, key) && matchesFilter(item);
        item->setHidden(!visible);
    }
    updateFilterChips();
}

bool ModManagePage::matchesCategory(const QListWidgetItem* item) const {
    if (activeCategory_ == Category::All) return true;

    // 分类只看元数据给出的加载器归属；待下载占位项没有归属，只出现在"所有"
    const QString loader = item->data(kRoleLoader).toString();
    switch (activeCategory_) {
    case Category::Forge:
        return loader.compare("Forge", Qt::CaseInsensitive) == 0;
    case Category::Fabric:
        return loader.compare("Fabric", Qt::CaseInsensitive) == 0;
    case Category::NeoForge:
        return loader.compare("NeoForge", Qt::CaseInsensitive) == 0;
    case Category::All:
        return true;
    }
    return true;
}

void ModManagePage::switchCategory(Category category) {
    if (activeCategory_ == category) return;

    activeCategory_ = category;
    // 切换子页时清空上一页的选择，避免在不可见项上执行批量操作
    modList_->clearSelection();
    modList_->setCurrentRow(-1);
    lastClickRow_ = -1;
    applyFilter();
}

void ModManagePage::updateCategoryChips() {
    int total = 0, forge = 0, fabric = 0, neoForge = 0;
    for (int i = 0; i < modList_->count(); ++i) {
        const QString loader = modList_->item(i)->data(kRoleLoader).toString();
        ++total;
        if (loader.compare("Forge", Qt::CaseInsensitive) == 0) ++forge;
        else if (loader.compare("Fabric", Qt::CaseInsensitive) == 0) ++fabric;
        else if (loader.compare("NeoForge", Qt::CaseInsensitive) == 0) ++neoForge;
    }

    // 四个分类常驻，当前子页用主色标出
    setChip(catAll_, QString("所有 Mod (%1)").arg(total));
    setChip(catForge_, QString("Forge Mod (%1)").arg(forge));
    setChip(catFabric_, QString("Fabric Mod (%1)").arg(fabric));
    setChip(catNeoForge_, QString("NeoForge Mod (%1)").arg(neoForge));

    catAll_->setStyleType(activeCategory_ == Category::All
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    catForge_->setStyleType(activeCategory_ == Category::Forge
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    catFabric_->setStyleType(activeCategory_ == Category::Fabric
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    catNeoForge_->setStyleType(activeCategory_ == Category::NeoForge
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
}

bool ModManagePage::matchesSearch(const QListWidgetItem* item, const QString& key) const {
    if (key.isEmpty()) return true;
    // 显示名与 modid 都参与匹配
    return item->text().contains(key, Qt::CaseInsensitive)
        || item->data(kRoleModId).toString().contains(key, Qt::CaseInsensitive);
}

bool ModManagePage::matchesFilter(const QListWidgetItem* item) const {
    const bool pending = item->data(kRolePending).toBool();
    const bool disabled = item->data(kRoleDisabled).toBool();
    switch (activeFilter_) {
    case Filter::Enabled:  return !pending && !disabled;
    case Filter::Disabled: return !pending && disabled;
    case Filter::Pending:  return pending;
    case Filter::All:      return true;
    }
    return true;
}

void ModManagePage::updateFilterChips() {
    int total = 0, enabled = 0, disabled = 0, pending = 0;
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);
        // 状态计数只统计当前分类子页里的项，与看到的列表保持一致
        if (!matchesCategory(item)) continue;
        ++total;
        if (item->data(kRolePending).toBool()) {
            ++pending;
            continue;
        }
        if (item->data(kRoleDisabled).toBool()) ++disabled;
        else ++enabled;
    }

    // "全部"常驻；其余标签没有对应项时收起，保持这一行干净
    setChip(chipAll_, QString("全部 (%1)").arg(total));
    chipAll_->show();
    setChip(chipEnabled_, QString("启用 (%1)").arg(enabled));
    chipEnabled_->setVisible(enabled > 0);
    setChip(chipDisabled_, QString("禁用 (%1)").arg(disabled));
    chipDisabled_->setVisible(disabled > 0);
    setChip(chipPending_, QString("待下载 (%1)").arg(pending));
    chipPending_->setVisible(pending > 0);

    // 当前状态用主色标出，和分类子页保持同一套选中表达
    chipAll_->setStyleType(activeFilter_ == Filter::All
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    chipEnabled_->setStyleType(activeFilter_ == Filter::Enabled
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    chipDisabled_->setStyleType(activeFilter_ == Filter::Disabled
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);
    chipPending_->setStyleType(activeFilter_ == Filter::Pending
        ? NFButton::StyleType::Primary : NFButton::StyleType::Outline);

    // 当前激活的标签被收起时回落"全部"，并重新过一遍显隐
    bool fellBack = false;
    if (activeFilter_ == Filter::Enabled && enabled == 0) {
        activeFilter_ = Filter::All;
        fellBack = true;
    } else if (activeFilter_ == Filter::Disabled && disabled == 0) {
        activeFilter_ = Filter::All;
        fellBack = true;
    } else if (activeFilter_ == Filter::Pending && pending == 0) {
        activeFilter_ = Filter::All;
        fellBack = true;
    }

    // 空状态提示
    int visibleCount = 0;
    for (int i = 0; i < modList_->count(); ++i) {
        if (!modList_->item(i)->isHidden()) ++visibleCount;
    }
    if (visibleCount == 0) {
        if (modList_->count() == 0) {
            emptyLabel_->setText("该实例还没有 Mod\n把 jar 拖进来，或点「从文件安装」");
        } else if (total == 0) {
            // 有 Mod，只是都不在当前分类里
            emptyLabel_->setText("这个分类下还没有 Mod\n换一个分类，或把对应加载器的 jar 拖进来");
        } else {
            emptyLabel_->setText("没有匹配的 Mod");
        }
        emptyLabel_->show();
        positionEmptyLabel();
    } else {
        emptyLabel_->hide();
    }

    if (fellBack) applyFilter();
}

void ModManagePage::setChip(NFButton* chip, const QString& text) {
    chip->setText(text);
    // 按文字宽度收紧按钮（标签字体 12px），最小 60 保证点得到
    QFont f = chip->font();
    f.setPixelSize(12);
    const QFontMetrics fm(f);
    chip->setFixedWidth(qMax(60, fm.horizontalAdvance(text) + 24));
}

void ModManagePage::refreshSelectionUi() {
    if (!selectBar_) return;

    // 取全部选中项，排除被搜索 / 过滤隐藏的
    QList<QListWidgetItem*> items;
    for (QListWidgetItem* item : modList_->selectedItems()) {
        if (!item->isHidden()) items.append(item);
    }

    if (items.isEmpty()) {
        selectBar_->hide();
        pageLayout_->setContentsMargins(20, 20, 20, 20);
        return;
    }

    // 选中非空：露出操作条，并给页面底部让位
    selectBar_->show();
    pageLayout_->setContentsMargins(20, 20, 20, kBarReserve);

    barLabel_->setText(QString("已选择 %1 个").arg(items.size()));

    // 按钮可用性按选中集合内容实时计算（占位项没有启用/禁用概念，跳过）
    int enabledCount = 0, disabledCount = 0;
    for (QListWidgetItem* item : items) {
        if (item->data(kRolePending).toBool()) continue;
        if (item->data(kRoleDisabled).toBool()) ++disabledCount;
        else ++enabledCount;
    }
    barEnable_->setEnabled(disabledCount > 0);
    barDisable_->setEnabled(enabledCount > 0);
    barDelete_->setEnabled(true);

    // 最后定位：宽度会随按钮显隐变化，必须在内容定型后量
    positionSelectBar();
}

void ModManagePage::positionSelectBar() {
    if (!selectBar_ || !selectBar_->isVisible()) return;
    const int w = selectBar_->sizeHint().width();
    // 窗口比操作条还窄时贴左留 8px，保证整条都能点到
    const int x = qMax(8, (width() - w) / 2);
    selectBar_->setGeometry(x, height() - kBarHeight - kBarBottomGap, w, kBarHeight);
    selectBar_->raise();
}

void ModManagePage::positionEmptyLabel() {
    if (!emptyLabel_ || !emptyLabel_->isVisible()) return;
    const QRect g = modList_->geometry();
    emptyLabel_->setGeometry(g.adjusted(16, 16, -16, -16));
}

void ModManagePage::selectAllVisible(bool on) {
    // 批量设置期间屏蔽信号，避免每设一项都触发一次操作条刷新
    modList_->blockSignals(true);
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);
        if (!item->isHidden()) item->setSelected(on);
    }
    modList_->blockSignals(false);
    if (!on) {
        modList_->setCurrentRow(-1);
        lastClickRow_ = -1;
    }
    refreshSelectionUi();
}

void ModManagePage::toggleSelectAll() {
    // 可见项已全部选中则清空，否则全选
    int visible = 0, selected = 0;
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);
        if (item->isHidden()) continue;
        ++visible;
        if (item->isSelected()) ++selected;
    }
    if (visible == 0) return;
    selectAllVisible(selected < visible);
}

QList<QListWidgetItem*> ModManagePage::targetItems() const {
    // 以"实际选中"为准
    QList<QListWidgetItem*> candidates = modList_->selectedItems();

    // 没有任何选中时退回当前项，保证单行流程照旧可用
    if (candidates.isEmpty() && modList_->currentItem())
        candidates.append(modList_->currentItem());

    // 被过滤隐藏的项不该参与批量操作
    QList<QListWidgetItem*> result;
    for (QListWidgetItem* item : candidates) {
        if (!item->isHidden()) result.append(item);
    }
    return result;
}

void ModManagePage::applyEnable(const QList<QListWidgetItem*>& items, bool on) {
    int failed = 0, changed = 0;
    for (QListWidgetItem* item : items) {
        // 占位文件不是 jar，不能被改名成启用状态
        if (item->data(kRolePending).toBool()) continue;

        const QString oldPath = item->data(kRoleFilePath).toString();
        const bool isDisabled = oldPath.endsWith(kDisabledSuffix, Qt::CaseInsensitive);

        // 已经是目标状态就跳过。
        // 不能无条件改名：对正常 jar 取掉 .disabled 的长度会截断文件名，
        // 对已禁用项再加后缀会变成 .jar.disabled.disabled
        if (on == !isDisabled) continue;

        const QString newPath = on
            ? oldPath.left(oldPath.size() - kDisabledSuffix.size())
            : oldPath + kDisabledSuffix;

        if (QFile::rename(oldPath, newPath)) ++changed;
        else ++failed;
    }

    // 一项都不需要改：磁盘没有变化，什么都不做
    if (changed == 0 && failed == 0) return;

    reloadMods();

    if (failed > 0) {
        NFDialog dlg("部分操作失败",
                     QString("%1 个文件重命名失败，请确认未被游戏占用。").arg(failed),
                     false, this);
        dlg.exec();
    }
}

void ModManagePage::doDelete(const QList<QListWidgetItem*>& items) {
    if (items.isEmpty()) return;

    const QString message = (items.size() == 1)
        ? "确定要删除 ["
              + QFileInfo(items.first()->data(kRoleFilePath).toString()).fileName()
              + "] 吗？\n删除后无法恢复。"
        : QString("确定要删除选中的 %1 个文件吗？\n删除后无法恢复。").arg(items.size());

    NFDialog dlg("确认删除", message, false, this, "删除", "取消", true);
    if (dlg.exec() != QDialog::Accepted) return;

    int failed = 0;
    for (QListWidgetItem* item : items) {
        if (!QFile::remove(item->data(kRoleFilePath).toString())) ++failed;
    }

    reloadMods();

    if (failed > 0) {
        NFDialog err("部分删除失败",
                     QString("%1 个文件删除失败，请关闭游戏后重试。").arg(failed),
                     false, this);
        err.exec();
    }
}

void ModManagePage::openPendingUrl(const QListWidgetItem* item) {
    if (!item) return;
    const QString url = item->data(kRolePendingUrl).toString();
    if (url.isEmpty()) {
        NFDialog dlg("提示",
                     "这个占位文件没有附带下载地址，请向整合包作者索取。",
                     false, this);
        dlg.exec();
        return;
    }
    // M09-027 修复：占位文件的 url 来自导入包内文本，属于不可信输入。
    // 只允许 http/https 交给桌面服务，其余方案（file://、ms-settings:、
    // 自定义协议处理器）一律拒绝，防止恶意包借用户点击唤起本地程序
    const QUrl parsed(url);
    const QString scheme = parsed.scheme().toLower();
    if (scheme != "http" && scheme != "https") {
        NFDialog dlg("已拦截",
                     "这个占位文件附带的地址不是网页链接，已按安全策略拒绝打开。",
                     false, this);
        dlg.exec();
        return;
    }
    QDesktopServices::openUrl(parsed);
}

void ModManagePage::openLocation(const QListWidgetItem* item) {
    if (!item) return;
    const QString path = item->data(kRoleFilePath).toString();
    if (!QFileInfo::exists(path)) return;
    // "打开所在位置"应打开该 mod 所在目录，而不是 /select 定位单个文件：
    // 文件被禁用/重命名时 /select 定位会失败并回退打开随机目录。
    const QFileInfo info(path);
    const QString dirPath = info.absolutePath();
    if (!QDir(dirPath).exists()) return;
    QDesktopServices::openUrl(QUrl::fromLocalFile(dirPath));
}

void ModManagePage::handleRowAction(const QString& action, QListWidgetItem* item) {
    if (!item) return;

    QList<QListWidgetItem*> single;
    single << item;

    if (action == NFListWidget::kActionOpen) {
        openLocation(item);
    } else if (action == NFListWidget::kActionEnable) {
        applyEnable(single, true);
    } else if (action == NFListWidget::kActionDisable) {
        applyEnable(single, false);
    } else if (action == NFListWidget::kActionDownload) {
        openPendingUrl(item);
    } else if (action == NFListWidget::kActionDelete) {
        doDelete(single);
    }
}

void ModManagePage::importJars(const QStringList& sources,
                               QStringList& imported,
                               QStringList& skipped,
                               QStringList& failed) {
    const QString dirPath = modsDirPath();
    if (dirPath.isEmpty()) return;

    QDir dir(dirPath);
    for (const QString& source : sources) {
        const QFileInfo sourceInfo(source);
        if (!sourceInfo.isFile()) {
            failed << sourceInfo.fileName();
            continue;
        }

        // 只收 jar，其它类型一律跳过
        if (!sourceInfo.fileName().endsWith(".jar", Qt::CaseInsensitive)) {
            skipped << sourceInfo.fileName();
            continue;
        }

        // 重名时不覆盖，追加 (2)、(3) 之类的序号直到找到空位
        QString targetName = sourceInfo.fileName();
        int index = 2;
        while (dir.exists(targetName)) {
            targetName = QString("%1 (%2).jar").arg(sourceInfo.completeBaseName()).arg(index);
            ++index;
        }

        const QString targetPath = dir.absoluteFilePath(targetName);
        if (QFile::copy(sourceInfo.absoluteFilePath(), targetPath)) {
            imported << targetName;

            // 真文件到位后，同名占位项已无意义
            const QString pendingPath = targetPath + ".pending";
            if (QFileInfo::exists(pendingPath)) QFile::remove(pendingPath);
        } else {
            failed << sourceInfo.fileName();
        }
    }
}

void ModManagePage::reportImport(const QStringList& imported,
                                 const QStringList& skipped,
                                 const QStringList& failed) {
    if (imported.isEmpty() && skipped.isEmpty() && failed.isEmpty()) return;

    QString message;
    if (!imported.isEmpty()) {
        message += QString("已导入 %1 个 Mod：\n%2\n")
                       .arg(imported.size()).arg(imported.join("\n"));
    }
    if (!skipped.isEmpty()) {
        message += QString("\n已跳过 %1 个非 jar 文件。").arg(skipped.size());
    }
    if (!failed.isEmpty()) {
        message += QString("\n%1 个文件复制失败，请确认源文件未被占用。")
                       .arg(failed.size());
    }

    NFDialog dlg(failed.isEmpty() ? "导入完成" : "部分导入失败",
                 message.trimmed(), false, this);
    dlg.exec();
}

void ModManagePage::dragEnterEvent(QDragEnterEvent *event) {
    if (!hasLocalJar(event->mimeData())) {
        event->ignore();
        return;
    }

    dragOverlay_->setGeometry(rect());
    dragOverlay_->show();
    dragOverlay_->raise();
    event->acceptProposedAction();
}

void ModManagePage::dragMoveEvent(QDragMoveEvent *event) {
    // 移动过程中持续接受，否则拖进页面后会再次被判定为"不接受"
    if (hasLocalJar(event->mimeData())) event->acceptProposedAction();
    else event->ignore();
}

void ModManagePage::dragLeaveEvent(QDragLeaveEvent *event) {
    dragOverlay_->hide();
    event->accept();
}

void ModManagePage::dropEvent(QDropEvent *event) {
    dragOverlay_->hide();

    const QMimeData *mime = event->mimeData();
    if (!mime || !mime->hasUrls()) {
        event->ignore();
        return;
    }

    const QString dirPath = modsDirPath();
    if (dirPath.isEmpty()) {
        NFDialog dlg("提示", "请先选择一个实例。", false, this);
        dlg.exec();
        event->ignore();
        return;
    }

    // 目录不存在时先建出来
    if (!NewFogL::FileUtil::exists(dirPath.toStdString())) {
        NewFogL::FileUtil::createDirectories(dirPath.toStdString());
    }

    QStringList sources;
    for (const QUrl& url : mime->urls()) {
        if (!url.isLocalFile()) continue;
        sources << url.toLocalFile();
    }
    if (sources.isEmpty()) {
        event->ignore();
        return;
    }

    QStringList imported, skipped, failed;
    importJars(sources, imported, skipped, failed);

    // 导入后立即刷新列表，用户能马上看到新增的 Mod
    reloadMods();
    reportImport(imported, skipped, failed);

    event->acceptProposedAction();
}

void ModManagePage::resizeEvent(QResizeEvent *event) {
    QWidget::resizeEvent(event);
    // 提示层始终铺满整页
    if (dragOverlay_) dragOverlay_->setGeometry(rect());
    // 浮动操作条与空状态提示跟随窗口位置
    positionSelectBar();
    positionEmptyLabel();
}

bool ModManagePage::eventFilter(QObject *watched, QEvent *event) {
    if (watched != modList_->viewport())
        return QWidget::eventFilter(watched, event);

    switch (event->type()) {
    case QEvent::MouseButtonPress: {
        auto* mouseEvent = static_cast<QMouseEvent*>(event);
        if (mouseEvent->button() != Qt::LeftButton) break;

        const QPoint pos = mouseEvent->pos();

        // 行内悬停按钮的点击优先于一切选择行为
        const QString action = modList_->actionButtonAt(pos);
        if (!action.isEmpty()) {
            handleRowAction(action, modList_->itemAt(pos));
            return true;
        }

        const Qt::KeyboardModifiers mods = mouseEvent->modifiers();
        QListWidgetItem* item = modList_->itemAt(pos);

        if (!item) {
            // 空白处按下：清空选择；事件继续传给基类，保留拖动滚动
            modList_->clearSelection();
            modList_->setCurrentRow(-1);
            lastClickRow_ = -1;
            swipeActive_ = false;
            // 事件被过滤层拦截前基类不会自动给焦点，这里显式补上，
            // 保证之后的 Ctrl+A / Esc 快捷键守卫能生效
            modList_->setFocus(Qt::MouseFocusReason);
            break;
        }

        // 选中语义全部自己接管：单击切换（PCL 式）、Ctrl 加选、Shift 范围选
        modList_->setFocus(Qt::MouseFocusReason);
        modList_->setCurrentItem(item, QItemSelectionModel::NoUpdate);
        const int row = modList_->row(item);

        if (mods & Qt::ShiftModifier) {
            // 从最近一次普通单击的行到本行，选中区间内全部可见项
            modList_->blockSignals(true);
            modList_->clearSelection();
            if (lastClickRow_ >= 0) {
                const int lo = qMin(lastClickRow_, row);
                const int hi = qMax(lastClickRow_, row);
                for (int i = lo; i <= hi; ++i) {
                    QListWidgetItem* it = modList_->item(i);
                    if (it && !it->isHidden()) it->setSelected(true);
                }
            } else {
                item->setSelected(true);
            }
            modList_->blockSignals(false);
            refreshSelectionUi();
            return true;
        }

        if (mods & Qt::ControlModifier) {
            // Ctrl 点击：只切换本项，不动其它选中，也不移动范围选起点
            item->setSelected(!item->isSelected());
            refreshSelectionUi();
            return true;
        }

        // 普通单击：切换本项选中，并记下锚点供 Shift 范围选 / 滑动选使用
        swipeTarget_ = !item->isSelected();
        item->setSelected(swipeTarget_);
        lastClickRow_ = row;
        swipeActive_ = true;
        swipeAnchor_ = row;
        swipeLast_ = row;
        swipePressPos_ = pos;
        refreshSelectionUi();
        return true;
    }
    case QEvent::MouseMove: {
        if (!swipeActive_) break;
        auto* mouseEvent = static_cast<QMouseEvent*>(event);
        // 位移没超过容差仍算单击，不触发批量
        if ((mouseEvent->pos() - swipePressPos_).manhattanLength() <= kSwipeSlop) break;

        QListWidgetItem* under = modList_->itemAt(mouseEvent->pos());
        if (!under) break;
        const int row = modList_->row(under);
        if (row == swipeLast_) break;
        swipeLast_ = row;

        // [锚点行..光标行] 区间内的可见项全部设为按下时的目标态
        const int lo = qMin(swipeAnchor_, row);
        const int hi = qMax(swipeAnchor_, row);
        modList_->blockSignals(true);
        for (int i = lo; i <= hi; ++i) {
            QListWidgetItem* it = modList_->item(i);
            if (it && !it->isHidden()) it->setSelected(swipeTarget_);
        }
        modList_->blockSignals(false);
        refreshSelectionUi();
        break;
    }
    case QEvent::MouseButtonRelease:
        swipeActive_ = false;
        break;
    default:
        break;
    }

    return QWidget::eventFilter(watched, event);
}
