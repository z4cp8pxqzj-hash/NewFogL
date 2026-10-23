#include "ModManagePage.h"

#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QTimer>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QListWidgetItem>
#include <QPixmap>
#include <QIcon>
#include <QMouseEvent>
#include <QDesktopServices>
#include <QUrl>
#include <QMimeData>
#include <QDragEnterEvent>
#include <QDragMoveEvent>
#include <QDragLeaveEvent>
#include <QDropEvent>

#include "NFListWidget.h"
#include "NFButton.h"
#include "NFSwitch.h"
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
constexpr int kRoleDisabled    = Qt::UserRole + 1;  // 是否处于禁用态
constexpr int kRoleModId       = Qt::UserRole + 2;  // modid
constexpr int kRoleVersion     = Qt::UserRole + 3;  // 版本号
constexpr int kRoleLoader      = Qt::UserRole + 4;  // 加载器归属
constexpr int kRolePending     = Qt::UserRole + 5;  // 是否为待下载占位项
constexpr int kRolePendingUrl  = Qt::UserRole + 6;  // 占位项的下载 / 项目页地址
constexpr int kRolePendingDesc = Qt::UserRole + 7;  // 占位项的详细说明

constexpr int kListIconSize    = 24;  // 列表图标尺寸，需与 NFListWidget 的绘制代理一致
constexpr int kDetailIconSize  = 56;  // 详情区图标尺寸
constexpr int kActionBarHeight = 32;  // 操作行固定高度，保证控件显隐时卡片不跳动

constexpr int kLongPressMs   = 400;  // 长按判定时长
constexpr int kLongPressSlop = 12;   // 长按期间允许的位移，超过即视为拖动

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

    return QIcon(pix.scaled(kDetailIconSize, kDetailIconSize,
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
 *   · setupUi：工具条分两行（搜索一行、按钮一行）+ Mod 列表 + 详情卡片
 *   · reloadMods：用 QDir 扫描 mods 目录，逐个读取元数据后重建列表
 *   · refreshDetail：无选中时隐藏启用开关与删除按钮，有选中时回填信息
 *   · 长按左键可进入多选模式；实际选中多于一个时，启用与删除自动按批量处理
 *   · dropEvent：把拖入的 jar 复制进当前实例的 mods 目录
 *
 * 说明：
 *   · "打开 mod 文件夹" 与 "全选" 常驻显示，分居按钮行左右两端，不会被其它控件推走
 *   · 是否按批量处理以"实际选中数量"为准，不取决于是否走过长按入口
 *   · 全选按钮只作用于当前可见项，被搜索过滤掉的不会被选中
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
    reloadMods();

    // 长按计时器：按下后启动，到点即进入多选模式
    longPressTimer_ = new QTimer(this);
    longPressTimer_->setSingleShot(true);
    longPressTimer_->setInterval(kLongPressMs);
    connect(longPressTimer_, &QTimer::timeout, this, [this]() {
        longPressTimer_->stop();
        if (!pressItem_) return;

        enterMultiSelect();
        pressItem_->setSelected(true);
        refreshDetail();
    });

    // 长按判定需要盯着列表的鼠标事件
    modList_->viewport()->installEventFilter(this);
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
    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(15);

    // ===== 1. 工具条（两行） =====
    auto *toolbar = new QWidget(this);
    toolbar->setObjectName("modToolbar");
    auto *toolLayout = new QVBoxLayout(toolbar);
    toolLayout->setContentsMargins(15, 12, 15, 12);
    toolLayout->setSpacing(10);

    // 第一行：搜索框独占一行
    searchEdit_ = new QLineEdit(toolbar);
    searchEdit_->setPlaceholderText("搜索 Mod…（支持 modid 与显示名）");
    searchEdit_->setClearButtonEnabled(true);
    toolLayout->addWidget(searchEdit_);

    // 第二行：按钮行。左端常驻"打开 mod 文件夹"，右端常驻"全选"
    auto *buttonRow = new QHBoxLayout();
    buttonRow->setSpacing(12);

    auto *btnOpen = new NFButton("打开 mod 文件夹", toolbar);
    btnOpen->setStyleType(NFButton::StyleType::Outline);
    btnOpen->setFixedHeight(30);

    auto *btnRefresh = new NFButton("刷新", toolbar);
    btnRefresh->setStyleType(NFButton::StyleType::Outline);
    btnRefresh->setFixedHeight(30);

    // 选中多于一个时才出现；它长在左组，不会把两端的按钮推走
    btnExitMulti_ = new NFButton("退出多选", toolbar);
    btnExitMulti_->setStyleType(NFButton::StyleType::Outline);
    btnExitMulti_->setFixedHeight(30);
    btnExitMulti_->hide();

    countLabel_ = new QLabel(toolbar);
    countLabel_->setObjectName("modCount");

    auto *btnSelectAll = new NFButton("全选", toolbar);
    btnSelectAll->setStyleType(NFButton::StyleType::Outline);
    btnSelectAll->setFixedHeight(30);

    buttonRow->addWidget(btnOpen);
    buttonRow->addWidget(btnRefresh);
    buttonRow->addWidget(btnExitMulti_);
    buttonRow->addStretch();
    buttonRow->addWidget(countLabel_);
    buttonRow->addWidget(btnSelectAll);

    toolLayout->addLayout(buttonRow);
    layout->addWidget(toolbar);

    // ===== 2. Mod 列表 =====
    modList_ = new NFListWidget(this);
    modList_->setObjectName("modList");
    modList_->setIconSize(QSize(kListIconSize, kListIconSize));
    // 放开多选，Ctrl / Shift 点击也能用；单次单击仍按单选处理
    modList_->setSelectionMode(QAbstractItemView::ExtendedSelection);
    layout->addWidget(modList_, 1);

    // ===== 3. 详情卡片 =====
    auto *detail = new QWidget(this);
    detail->setObjectName("modDetail");
    auto *detailLayout = new QHBoxLayout(detail);
    detailLayout->setContentsMargins(15, 15, 15, 15);
    detailLayout->setSpacing(15);

    // 左侧图标
    detailIcon_ = new QLabel(detail);
    detailIcon_->setObjectName("modIcon");
    detailIcon_->setFixedSize(kDetailIconSize, kDetailIconSize);
    detailIcon_->setAlignment(Qt::AlignCenter);

    // 右侧文字与操作
    auto *textLayout = new QVBoxLayout();
    textLayout->setSpacing(6);

    detailName_ = new QLabel("未选择 Mod", detail);
    detailName_->setObjectName("modName");

    detailMeta_ = new QLabel("在列表中选择一个 Mod 查看详情，或长按左键进入多选", detail);
    detailMeta_->setObjectName("modMeta");

    detailDesc_ = new QLabel(detail);
    detailDesc_->setObjectName("modDesc");
    detailDesc_->setWordWrap(true);

    // 操作行单独套一层容器并锁死高度：内部控件随选中状态显隐，卡片高度不跳
    actionBar_ = new QWidget(detail);
    actionBar_->setFixedHeight(kActionBarHeight);
    auto *actionRow = new QHBoxLayout(actionBar_);
    actionRow->setContentsMargins(0, 0, 0, 0);
    actionRow->setSpacing(10);

    enableLabel_ = new QLabel("启用", actionBar_);
    enableSwitch_ = new NFSwitch(actionBar_);
    btnOpenPage_ = new NFButton("打开下载页", actionBar_);
    btnOpenPage_->setStyleType(NFButton::StyleType::Outline);
    btnOpenPage_->setFixedHeight(32);
    btnOpenPage_->hide(); // 只有待下载占位项才显示
    btnDelete_ = new NFButton("删除", actionBar_);
    btnDelete_->setStyleType(NFButton::StyleType::Danger);
    btnDelete_->setFixedHeight(32);

    actionRow->addWidget(enableLabel_);
    actionRow->addWidget(enableSwitch_);
    actionRow->addStretch();
    actionRow->addWidget(btnOpenPage_);
    actionRow->addWidget(btnDelete_);

    textLayout->addWidget(detailName_);
    textLayout->addWidget(detailMeta_);
    textLayout->addWidget(detailDesc_, 1);
    textLayout->addWidget(actionBar_);

    detailLayout->addWidget(detailIcon_);
    detailLayout->addLayout(textLayout, 1);
    layout->addWidget(detail);

    // ===== 4. 拖拽提示层 =====
    dragOverlay_ = new QLabel("松开鼠标即可导入到当前实例", this);
    dragOverlay_->setObjectName("dragOverlay");
    dragOverlay_->setAlignment(Qt::AlignCenter);
    // 让拖拽事件落到下层的列表与页面，提示层本身不接事件
    dragOverlay_->setAttribute(Qt::WA_TransparentForMouseEvents, true);
    dragOverlay_->setGeometry(rect());
    dragOverlay_->hide();

    // ===== 5. 信号与槽 =====
    connect(searchEdit_, &QLineEdit::textChanged, this, [this](const QString& text) {
        applyFilter(text);
    });

    connect(btnRefresh, &NFButton::clicked, this, [this]() { reloadMods(); });

    connect(btnExitMulti_, &NFButton::clicked, this, [this]() { exitMultiSelect(); });

    connect(btnOpen, &NFButton::clicked, this, [this]() {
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

    // 全选：只处理当前可见项；全部已选中时再点一次即取消全选并退出多选
    connect(btnSelectAll, &NFButton::clicked, this, [this]() {
        QList<QListWidgetItem*> visibleItems;
        for (int i = 0; i < modList_->count(); ++i) {
            QListWidgetItem* item = modList_->item(i);
            if (!item->isHidden()) visibleItems.append(item);
        }
        if (visibleItems.isEmpty()) return;

        bool allSelected = true;
        for (QListWidgetItem* item : visibleItems) {
            if (!item->isSelected()) {
                allSelected = false;
                break;
            }
        }

        if (allSelected) {
            // 取消全选：清空选中并退出多选
            exitMultiSelect();
            return;
        }

        // 批量选中期间屏蔽信号，避免每设一项都触发一次详情刷新
        multiSelectMode_ = true;
        modList_->blockSignals(true);
        for (QListWidgetItem* item : visibleItems) item->setSelected(true);
        modList_->blockSignals(false);

        refreshDetail();
    });

    connect(modList_, &QListWidget::itemSelectionChanged, this,
        [this]() { refreshDetail(); });

    // 启用开关：逐项按当前状态决定是否改名，混杂选中也不能误伤
    connect(enableSwitch_, &NFSwitch::toggled, this, [this](bool on) {
        if (loading_) return; // 回填详情时触发的信号，不动磁盘

        const QList<QListWidgetItem*> items = targetItems();
        if (items.isEmpty()) return;

        int failed = 0;
        int changed = 0;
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

            if (QFile::rename(oldPath, newPath)) {
                ++changed;
            } else {
                ++failed;
            }
        }

        // 一项都不需要改：只把开关状态刷回与磁盘一致
        if (changed == 0 && failed == 0) {
            reloadMods();
            return;
        }

        // 只要这次是批量语义（含 Ctrl 多选与全选），操作完就收拾干净
        const bool wasBatch = multiSelectMode_ || items.size() > 1;
        if (wasBatch) exitMultiSelect();
        reloadMods();

        if (failed > 0) {
            NFDialog dlg("部分操作失败",
                         QString("%1 个文件重命名失败，请确认未被游戏占用。").arg(failed),
                         false, this);
            dlg.exec();

            // 单个操作失败时把开关拨回原位，避免状态与磁盘不符
            if (!wasBatch) {
                loading_ = true;
                enableSwitch_->setOn(!on, false);
                loading_ = false;
            }
        }
    });

    connect(btnDelete_, &NFButton::clicked, this, [this]() {
        const QList<QListWidgetItem*> items = targetItems();
        if (items.isEmpty()) return;

        const QString message = (items.size() == 1)
            ? "确定要删除 ["
                  + QFileInfo(items.first()->data(kRoleFilePath).toString()).fileName()
                  + "] 吗？\n删除后无法恢复。"
            : QString("确定要删除选中的 %1 个 Mod 吗？\n删除后无法恢复。").arg(items.size());

        NFDialog dlg("确认删除", message, false, this);
        if (dlg.exec() != QDialog::Accepted) return;

        int failed = 0;
        for (QListWidgetItem* item : items) {
            if (!QFile::remove(item->data(kRoleFilePath).toString())) ++failed;
        }

        if (multiSelectMode_ || items.size() > 1) exitMultiSelect();
        reloadMods();

        if (failed > 0) {
            NFDialog err("部分删除失败",
                         QString("%1 个文件删除失败，请关闭游戏后重试。").arg(failed),
                         false, this);
            err.exec();
        }
    });

    // 打开下载页：占位项带着获取地址，点开交给系统浏览器
    connect(btnOpenPage_, &NFButton::clicked, this, [this]() {
        const QList<QListWidgetItem*> items = targetItems();
        if (items.isEmpty()) return;

        const QString url = items.first()->data(kRolePendingUrl).toString();
        if (url.isEmpty()) {
            NFDialog dlg("提示",
                         "这个占位文件没有附带下载地址，请向整合包作者索取。",
                         false, this);
            dlg.exec();
            return;
        }
        QDesktopServices::openUrl(QUrl(url));
    });
}

bool ModManagePage::eventFilter(QObject *watched, QEvent *event) {
    if (watched != modList_->viewport())
        return QWidget::eventFilter(watched, event);

    switch (event->type()) {
    case QEvent::MouseButtonPress: {
        auto* mouseEvent = static_cast<QMouseEvent*>(event);
        if (mouseEvent->button() != Qt::LeftButton) break;

        const QPoint pos = mouseEvent->pos();
        QListWidgetItem* item = modList_->itemAt(pos);

        if (multiSelectMode_) {
            // 多选模式下单击即切换该项，吃掉事件以免基类清掉其他选中项
            if (item) {
                item->setSelected(!item->isSelected());
                refreshDetail();
            }
            return true;
        }

        // 空白处按下交给基类处理（清空选中）
        if (!item) break;

        // 记录长按起点，等着计时器判定
        pressPos_ = pos;
        pressItem_ = item;
        longPressTimer_->start();
        break;
    }
    case QEvent::MouseMove: {
        if (longPressTimer_->isActive()) {
            auto* mouseEvent = static_cast<QMouseEvent*>(event);
            // 按住后鼠标挪动了就按拖动处理，取消长按判定
            if ((mouseEvent->pos() - pressPos_).manhattanLength() > kLongPressSlop)
                longPressTimer_->stop();
        }
        break;
    }
    case QEvent::MouseButtonRelease: {
        longPressTimer_->stop();
        pressItem_ = nullptr;
        if (multiSelectMode_)
            return true; // 与多选模式下的按下配对，一并吃掉
        break;
    }
    default:
        break;
    }

    return QWidget::eventFilter(watched, event);
}

void ModManagePage::enterMultiSelect() {
    if (multiSelectMode_) return;

    multiSelectMode_ = true;
    btnExitMulti_->show();
    updateCountLabel();
}

void ModManagePage::exitMultiSelect() {
    multiSelectMode_ = false;
    btnExitMulti_->hide();

    modList_->clearSelection();
    modList_->setCurrentRow(-1);
    updateCountLabel();
    refreshDetail();
}

QList<QListWidgetItem*> ModManagePage::targetItems() const {
    // 以"实际选中"为准：Ctrl 多选、长按多选、全选一视同仁
    QList<QListWidgetItem*> candidates = modList_->selectedItems();

    // 没有任何选中时退回当前项，保证单选流程照旧可用
    if (candidates.isEmpty() && modList_->currentItem())
        candidates.append(modList_->currentItem());

    // 被搜索隐藏的项不该参与批量操作
    QList<QListWidgetItem*> result;
    for (QListWidgetItem* item : candidates) {
        if (!item->isHidden()) result.append(item);
    }
    return result;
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

    QDir dir(dirPath);
    QStringList imported; // 成功导入的文件名
    QStringList skipped;  // 非 jar 而跳过的文件名
    QStringList failed;   // 复制失败的文件名

    const QList<QUrl> urls = mime->urls();
    for (const QUrl& url : urls) {
        if (!url.isLocalFile()) continue;

        const QFileInfo sourceInfo(url.toLocalFile());
        if (!sourceInfo.isFile()) continue;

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

    // 导入后立即刷新列表，用户能马上看到新增的 Mod
    reloadMods();

    if (!imported.isEmpty() || !skipped.isEmpty() || !failed.isEmpty()) {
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

    event->acceptProposedAction();
}

void ModManagePage::resizeEvent(QResizeEvent *event) {
    QWidget::resizeEvent(event);
    // 提示层始终铺满整页
    if (dragOverlay_) dragOverlay_->setGeometry(rect());
}

void ModManagePage::reloadMods() {
    loading_ = true;
    modList_->clear();

    const QString dirPath = modsDirPath();
    if (!dirPath.isEmpty()) {
        QDir dir(dirPath);
        const QFileInfoList entries = dir.entryInfoList(
            QStringList() << "*.jar" << "*.jar.disabled",
            QDir::Files | QDir::NoDotAndDotDot, QDir::Name);

        for (const QFileInfo& fileInfo : entries) {
            const QString fileName = fileInfo.fileName();
            const bool disabled = fileName.endsWith(kDisabledSuffix, Qt::CaseInsensitive);

            // 读元数据：拿到 modid、显示名与图标
            const NewFogL::ModJarReader::ModInfo meta =
                NewFogL::ModJarReader::read(fileInfo.absoluteFilePath());

            QString displayName = meta.ok ? meta.name : baseFileName(fileName);
            if (displayName.isEmpty()) displayName = baseFileName(fileName);
            if (disabled) displayName += "（已禁用）";

            auto* item = new QListWidgetItem(displayName, modList_);
            item->setData(kRoleFilePath, fileInfo.absoluteFilePath());
            item->setData(kRoleDisabled, disabled);
            item->setData(kRoleModId, meta.modId);
            item->setData(kRoleVersion, meta.version);
            item->setData(kRoleLoader, meta.loaderName);
            item->setIcon(makeIcon(meta.iconData));

            item->setToolTip(QString("%1\nmodid：%2\n版本：%3\n加载器：%4")
                                 .arg(fileName)
                                 .arg(meta.modId.isEmpty() ? "未知" : meta.modId)
                                 .arg(meta.version.isEmpty() ? "未知" : meta.version)
                                 .arg(meta.loaderName.isEmpty() ? "未知" : meta.loaderName));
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

    loading_ = false;

    // 扫描后不自动选中，避免详情区显示一个不该显示的名字
    modList_->setCurrentRow(-1);
    updateCountLabel();
    refreshDetail();

    // 让搜索框里已有的关键字对新列表继续生效
    applyFilter(searchEdit_->text());
}

void ModManagePage::applyFilter(const QString& keyword) {
    const QString key = keyword.trimmed();
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);

        // 显示名与 modid 都参与匹配
        const bool hit = key.isEmpty()
                         || item->text().contains(key, Qt::CaseInsensitive)
                         || item->data(kRoleModId).toString().contains(key, Qt::CaseInsensitive);
        item->setHidden(!hit);
    }
    updateCountLabel();
}

void ModManagePage::updateCountLabel() {
    int total = 0;
    int enabled = 0;
    int pending = 0;
    for (int i = 0; i < modList_->count(); ++i) {
        QListWidgetItem* item = modList_->item(i);
        if (item->isHidden()) continue; // 被搜索过滤掉的不计入

        ++total;
        if (item->data(kRolePending).toBool()) {
            ++pending;
            continue;
        }
        if (!item->data(kRoleDisabled).toBool()) ++enabled;
    }

    // 选中多于一个（无论长按、Ctrl 还是全选）都按多选语义显示
    const int selectedCount = modList_->selectedItems().size();
    if (multiSelectMode_ || selectedCount > 1) {
        countLabel_->setText(QString("多选：已选 %1 / 共 %2").arg(selectedCount).arg(total));
        return;
    }

    const int realTotal = total - pending;
    QString text = QString("共 %1 个 · 启用 %2 · 禁用 %3")
                       .arg(realTotal).arg(enabled).arg(realTotal - enabled);
    if (pending > 0) text += QString(" · 待下载 %1").arg(pending);
    countLabel_->setText(text);
}

void ModManagePage::refreshDetail() {
    const QList<QListWidgetItem*> selected = modList_->selectedItems();
    const bool batch = multiSelectMode_ || selected.size() > 1;

    // 选中多于一个就露出"退出多选"，方便一键清空
    btnExitMulti_->setVisible(batch);

    updateCountLabel();

    loading_ = true;

    if (batch) {
        // 进入多选但一个都没选：收起操作控件，避免误触批量删除
        if (selected.isEmpty()) {
            detailIcon_->clear();
            detailName_->setText("未选择 Mod");
            detailMeta_->setText("在列表中选择要批量操作的 Mod");
            detailDesc_->clear();
            enableLabel_->setVisible(false);
            enableSwitch_->setVisible(false);
            btnOpenPage_->setVisible(false);
            btnDelete_->setVisible(false);
            loading_ = false;
            return;
        }

        qint64 totalSize = 0;
        bool allDisabled = true;
        bool hasRealMod = false;
        for (QListWidgetItem* item : selected) {
            totalSize += QFileInfo(item->data(kRoleFilePath).toString()).size();
            if (item->data(kRolePending).toBool()) continue;
            hasRealMod = true;
            if (!item->data(kRoleDisabled).toBool()) allDisabled = false;
        }

        detailIcon_->clear();
        detailName_->setText(QString("已选择 %1 个 Mod").arg(selected.size()));
        detailMeta_->setText(QString("合计 %1 MB · %2")
                                 .arg(totalSize / 1048576.0, 0, 'f', 1)
                                 .arg(allDisabled ? "均为已禁用" : "含已启用项"));
        detailDesc_->setText("启用开关与删除按钮会作用于全部选中项");

        // 只有选中项里存在真正的 jar 时才给启用开关
        enableLabel_->setVisible(hasRealMod);
        enableSwitch_->setVisible(hasRealMod);
        btnOpenPage_->setVisible(false);
        btnDelete_->setVisible(true);
        enableSwitch_->setEnabled(hasRealMod);
        btnDelete_->setEnabled(true);
        enableSwitch_->setOn(!allDisabled, false);
        loading_ = false;
        return;
    }

    // 单选：优先用选中的那一项，其次退回当前项
    QListWidgetItem* item = selected.isEmpty() ? modList_->currentItem() : selected.first();
    const bool hasItem = (item != nullptr) && !item->isHidden();
    const bool isPending = hasItem && item->data(kRolePending).toBool();

    // 待下载占位项没有启用概念，只保留「打开下载页」与「删除」
    enableLabel_->setVisible(hasItem && !isPending);
    enableSwitch_->setVisible(hasItem && !isPending);
    enableSwitch_->setEnabled(hasItem && !isPending);
    btnOpenPage_->setVisible(isPending);
    btnDelete_->setVisible(hasItem);
    btnDelete_->setEnabled(hasItem);

    if (!hasItem) {
        detailIcon_->clear();
        detailName_->setText("未选择 Mod");
        detailMeta_->setText("在列表中选择一个 Mod 查看详情，或长按左键进入多选");
        detailDesc_->clear();
        enableSwitch_->setOn(true, false);
        loading_ = false;
        return;
    }

    // 占位项：直接把下载说明摆在详情区
    if (isPending) {
        detailIcon_->clear();
        detailName_->setText(item->text());
        detailMeta_->setText("待下载占位文件 · 不参与游戏加载");
        detailDesc_->setText(item->data(kRolePendingDesc).toString());
        loading_ = false;
        return;
    }

    const QString path = item->data(kRoleFilePath).toString();
    const bool disabled = item->data(kRoleDisabled).toBool();
    const QFileInfo fileInfo(path);

    detailIcon_->setPixmap(item->icon().pixmap(kDetailIconSize, kDetailIconSize));
    detailName_->setText(item->text());
    detailMeta_->setText(QString("%1 · %2 MB · %3 · %4")
                             .arg(fileInfo.fileName())
                             .arg(fileInfo.size() / 1048576.0, 0, 'f', 1)
                             .arg(disabled ? "已禁用" : "已启用")
                             .arg(item->data(kRoleLoader).toString().isEmpty()
                                      ? "加载器未知"
                                      : item->data(kRoleLoader).toString()));

    const QString modId = item->data(kRoleModId).toString();
    const QString version = item->data(kRoleVersion).toString();
    QStringList descParts;
    if (!modId.isEmpty()) descParts << QString("modid：%1").arg(modId);
    if (!version.isEmpty()) descParts << QString("版本：%1").arg(version);
    detailDesc_->setText(descParts.join("    "));

    enableSwitch_->setOn(!disabled, false);
    loading_ = false;
}

void ModManagePage::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        ModManagePage { background-color: @bgPage; }

        QWidget#modToolbar, QWidget#modDetail {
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
        QLabel#modCount { color: @textMuted; font-size: 12px; }
        QLabel#modName  { color: @textPrimary; font-size: 15px; font-weight: bold; }
        QLabel#modMeta  { color: @textMuted; font-size: 12px; }
        QLabel#modDesc  { color: @textSecondary; font-size: 12px; }

        QLabel#modIcon {
            background-color: @bgInput;
            border: 1px solid @borderSoft;
            border-radius: 8px;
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