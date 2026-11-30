#include "ModBrowserPage.h"

#include "NFButton.h"
#include "NFListWidget.h"
#include "NFTheme.h"
#include "core/PathResolver.h"
#include "mod/AddonService.h"

#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QListWidgetItem>
#include <QMetaObject>
#include <QPainter>
#include <QPainterPath>
#include <QPointer>
#include <QThread>
#include <QVBoxLayout>

/**
 * ModBrowserPage.cpp - 在线下载页实现
 *
 * 文档依据：04 号文档 13 节、UI 高度自定义规范
 *
 * 职责：
 *   · 自绘页面底与内容卡片，控件用 NFButton / NFListWidget
 *   · 组织搜索框、结果列表、版本列表与下载操作
 *   · 耗时请求走后台线程，结果回主线程刷新
 *
 * 依赖：
 *   · AddonService / PathResolver
 *   · NFTheme / NFButton / NFListWidget
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    /** 项目版本固定为 1.20.1，与项目目标一致 */
    constexpr const char* kGameVersion = "1.20.1";

    /** 结果列表项存放项目 id 的角色 */
    constexpr int kRoleProjectId = Qt::UserRole + 1;

    /** 卡片与页面四边的留白 */
    constexpr int kPageMargin = 16;
    /** 卡片圆角 */
    constexpr int kCardRadius = 10;

}

ModBrowserPage::ModBrowserPage(QWidget* parent) : QWidget(parent) {
    gameVersion_ = QString::fromLatin1(kGameVersion);

    // 共存模式下实例不声明加载器，搜索不加加载器过滤：
    // 三家平台的模组都能搜到，装进来以后由扫描器判断归属

    setupUi();
    setupStyle();
    setStatus("输入关键词开始搜索，例如 sodium、jei、create");
}

void ModBrowserPage::setInstanceName(const QString& instanceName) {
    if (instanceName == instanceName_) {
        return;
    }

    instanceName_ = instanceName;

    // 换了实例就丢掉上一个实例的结果，避免误点到别的实例的版本
    resultList_->clear();
    versionList_->clear();
    hits_.clear();
    versions_.clear();
    currentProjectId_.clear();
    currentTitle_.clear();
    btnDownload_->setEnabled(false);
    ++requestSerial_;
    busy_ = false;

    if (instanceName_.isEmpty() || instanceName_ == "未选择实例") {
        setStatus("当前没有选中实例，无法下载", true);
        return;
    }
    setStatus("输入关键词开始搜索，例如 sodium、jei、create");
}

void ModBrowserPage::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event);

    QPainter painter(this);
    painter.setRenderHint(QPainter::Antialiasing, true);

    // 页面底
    painter.fillRect(rect(), QColor(NFTheme::kBgPage));

    // 内容卡片：白底 + 浅灰描边，圆角由自绘保证，不依赖 QSS
    const QRectF card = QRectF(rect()).adjusted(
        kPageMargin, kPageMargin, -kPageMargin, -kPageMargin);
    if (card.width() <= 0 || card.height() <= 0) {
        return;
    }

    QPainterPath path;
    path.addRoundedRect(card, kCardRadius, kCardRadius);
    painter.fillPath(path, QColor(NFTheme::kBgPanel));

    painter.setPen(QPen(QColor(NFTheme::kBorderSoft), 1));
    painter.drawPath(path);
}

void ModBrowserPage::setupUi() {
    auto* layout = new QVBoxLayout(this);
    layout->setContentsMargins(kPageMargin + 20, kPageMargin + 18,
                               kPageMargin + 20, kPageMargin + 18);
    layout->setSpacing(12);

    // ---- 标题行：返回 + 标题 + 说明 ----
    auto* header = new QHBoxLayout();
    header->setSpacing(14);

    btnBack_ = new NFButton("← 返回", this);
    btnBack_->setStyleType(NFButton::StyleType::Normal);
    btnBack_->setFixedSize(80, 32);

    auto* title = new QLabel("下载 Mod", this);
    title->setObjectName("titleLabel");

    auto* hint = new QLabel("来自 Modrinth · 文件直接放进实例 mods", this);
    hint->setObjectName("hintLabel");

    header->addWidget(btnBack_);
    header->addWidget(title);
    header->addSpacing(6);
    header->addWidget(hint);
    header->addStretch();
    layout->addLayout(header);

    // ---- 搜索行 ----
    auto* searchRow = new QHBoxLayout();
    searchRow->setSpacing(12);

    searchEdit_ = new QLineEdit(this);
    searchEdit_->setPlaceholderText("搜索 Modrinth 上的 Mod…");
    searchEdit_->setClearButtonEnabled(true);
    searchEdit_->setFixedHeight(34);
    searchRow->addWidget(searchEdit_, 1);

    btnSearch_ = new NFButton("搜索", this);
    btnSearch_->setStyleType(NFButton::StyleType::Primary);
    btnSearch_->setFixedSize(80, 34);
    searchRow->addWidget(btnSearch_);

    layout->addLayout(searchRow);

    // ---- 结果与版本两栏 ----
    auto* lists = new QHBoxLayout();
    lists->setSpacing(18);

    auto* left = new QVBoxLayout();
    left->setSpacing(8);
    auto* leftTitle = new QLabel("搜索结果", this);
    leftTitle->setObjectName("columnTitle");
    left->addWidget(leftTitle);
    resultList_ = new NFListWidget(this);
    left->addWidget(resultList_, 1);
    lists->addLayout(left, 3);

    auto* right = new QVBoxLayout();
    right->setSpacing(8);
    auto* rightTitle = new QLabel("可用版本", this);
    rightTitle->setObjectName("columnTitle");
    right->addWidget(rightTitle);
    versionList_ = new NFListWidget(this);
    right->addWidget(versionList_, 1);
    lists->addLayout(right, 2);

    layout->addLayout(lists, 1);

    // ---- 底部状态与下载 ----
    auto* bottom = new QHBoxLayout();
    bottom->setSpacing(12);

    statusLabel_ = new QLabel(this);
    statusLabel_->setObjectName("statusLabel");
    bottom->addWidget(statusLabel_, 1);

    btnDownload_ = new NFButton("下载", this);
    btnDownload_->setStyleType(NFButton::StyleType::Primary);
    btnDownload_->setFixedSize(96, 34);
    btnDownload_->setEnabled(false);
    bottom->addWidget(btnDownload_);

    layout->addLayout(bottom);

    // ---- 信号 ----
    connect(btnBack_, &NFButton::clicked, this, &ModBrowserPage::backRequested);
    connect(btnSearch_, &NFButton::clicked, this, &ModBrowserPage::startSearch);
    connect(searchEdit_, &QLineEdit::returnPressed, this, &ModBrowserPage::startSearch);
    connect(btnDownload_, &NFButton::clicked, this, &ModBrowserPage::downloadSelected);

    connect(resultList_, &QListWidget::itemClicked, this,
            [this](QListWidgetItem* item) {
                if (!item) return;
                loadVersions(item->data(kRoleProjectId).toString(), item->text());
            });

    connect(versionList_, &QListWidget::currentRowChanged, this,
            [this](int row) {
                if (busy_) return;
                btnDownload_->setEnabled(row >= 0
                                         && row < static_cast<int>(versions_.size()));
            });
}

void ModBrowserPage::setupStyle() {
    setStyleSheet(NFTheme::styleSheet(R"(
        QLabel {
            color: @textSecondary;
            font-size: 13px;
        }
        QLabel#titleLabel {
            color: @textStrong;
            font-size: 18px;
            font-weight: 600;
        }
        QLabel#hintLabel {
            color: @textMuted;
            font-size: 12px;
        }
        QLabel#columnTitle {
            color: @textPrimary;
            font-size: 13px;
            font-weight: 600;
        }
        QLabel#statusLabel {
            color: @textMuted;
            font-size: 12px;
        }
        QLineEdit {
            background: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 6px;
            padding: 4px 10px;
            color: @textPrimary;
            font-size: 13px;
        }
        QLineEdit:focus {
            border-color: @accent;
        }
    )"));
}

void ModBrowserPage::setStatus(const QString& text, bool warn) {
    statusLabel_->setText(text);
    statusLabel_->setStyleSheet(warn
        ? QString("color: %1;").arg(NFTheme::kDanger)
        : QString());
}

void ModBrowserPage::startSearch() {
    if (busy_) return;

    if (instanceName_.isEmpty() || instanceName_ == "未选择实例") {
        setStatus("当前没有选中实例，无法确定 mods 目录", true);
        return;
    }

    NewFogL::Addons::Query query;
    query.text = searchEdit_->text().trimmed().toStdString();
    query.gameVersion = gameVersion_.toStdString();
    query.pageSize = 20;

    busy_ = true;
    const int serial = ++requestSerial_;
    setStatus("正在搜索…");

    QPointer<ModBrowserPage> self(this);
    QThread* worker = QThread::create([self, query, serial]() {
        NewFogL::Addons::Results results;
        NewFogL::AddonService::search(query, results);

        if (!self) return;
        QMetaObject::invokeMethod(self.data(), [self, results, serial]() {
            if (!self || serial != self->requestSerial_) return;
            self->busy_ = false;
            self->applyResults(results);
        }, Qt::QueuedConnection);
    });
    connect(worker, &QThread::finished, worker, &QObject::deleteLater);
    worker->start();
}

void ModBrowserPage::applyResults(const NewFogL::Addons::Results& results) {
    hits_ = results.hits;
    resultList_->clear();
    versionList_->clear();
    versions_.clear();
    btnDownload_->setEnabled(false);

    if (results.status == NewFogL::Addons::Status::Failed) {
        setStatus(results.error.empty() ? "搜索失败" : QString::fromStdString(results.error), true);
        return;
    }

    for (const NewFogL::Addons::Hit& hit : hits_) {
        auto* item = new QListWidgetItem(QString::fromStdString(hit.title), resultList_);
        item->setData(kRoleProjectId, QString::fromStdString(hit.id));

        QString meta = QString::fromStdString(hit.author);
        if (hit.downloads > 0) {
            meta += QString(" · %1 次下载").arg(hit.downloads);
        }
        if (meta.isEmpty()) {
            meta = QString::fromStdString(hit.description).left(60);
        }
        item->setData(NFListWidget::kRoleSubText, meta);
        item->setToolTip(QString::fromStdString(hit.description));
    }

    setStatus(QString("共 %1 个结果，选中一个查看可用版本").arg(results.total > 0
                                                                    ? results.total
                                                                    : static_cast<int>(hits_.size())));
}

void ModBrowserPage::loadVersions(const QString& projectId, const QString& title) {
    if (busy_ || projectId.isEmpty()) return;

    currentProjectId_ = projectId;
    currentTitle_ = title;

    busy_ = true;
    setStatus(QString("正在读取 %1 的版本…").arg(title));

    const QString gameVersion = gameVersion_;
    const int serial = ++requestSerial_;

    QPointer<ModBrowserPage> self(this);
    QThread* worker = QThread::create([self, projectId, gameVersion, serial]() {
        NewFogL::Addons::Versions versions;
        NewFogL::AddonService::fetchVersions(projectId.toStdString(),
                                             gameVersion.toStdString(),
                                             std::string(),
                                             versions);

        if (!self) return;
        QMetaObject::invokeMethod(self.data(), [self, versions, serial]() {
            if (!self || serial != self->requestSerial_) return;
            self->busy_ = false;
            self->applyVersions(versions);
        }, Qt::QueuedConnection);
    });
    connect(worker, &QThread::finished, worker, &QObject::deleteLater);
    worker->start();
}

void ModBrowserPage::applyVersions(const NewFogL::Addons::Versions& versions) {
    versions_ = versions.list;
    versionList_->clear();
    btnDownload_->setEnabled(false);

    if (versions.status == NewFogL::Addons::Status::Failed) {
        setStatus(versions.error.empty() ? "读取版本失败"
                                         : QString::fromStdString(versions.error), true);
        return;
    }

    if (versions_.empty()) {
        setStatus("这个项目没有匹配 1.20.1 的文件", true);
        return;
    }

    for (const NewFogL::Addons::Version& version : versions_) {
        auto* item = new QListWidgetItem(
            QString("%1 · %2").arg(QString::fromStdString(version.number),
                                   QString::fromStdString(version.type)),
            versionList_);

        QString meta = QString::fromStdString(version.name);
        if (version.downloads > 0) {
            meta += QString(" · %1 次下载").arg(version.downloads);
        }
        item->setData(NFListWidget::kRoleSubText, meta);
    }

    versionList_->setCurrentRow(0);
    setStatus(QString("%1 共 %2 个可用版本").arg(currentTitle_).arg(versions_.size()));
}

void ModBrowserPage::downloadSelected() {
    if (busy_) return;

    const int row = versionList_->currentRow();
    if (row < 0 || row >= static_cast<int>(versions_.size())) return;

    const NewFogL::Addons::File* file = versions_[row].primaryFile();
    if (file == nullptr) {
        setStatus("这个版本没有可下载的文件", true);
        return;
    }

    const std::string modsDir = NewFogL::PathResolver::getInstanceModsDir(
        instanceName_.toStdString());
    if (modsDir.empty()) {
        setStatus("当前没有选中实例，无法确定 mods 目录", true);
        return;
    }

    busy_ = true;
    btnDownload_->setEnabled(false);
    setStatus(QString("正在下载 %1…").arg(QString::fromStdString(file->filename)));

    NewFogL::Addons::File target = *file;

    QPointer<ModBrowserPage> self(this);
    QThread* worker = QThread::create([self, target, modsDir]() {
        std::string savePath;
        std::string error;
        NewFogL::AddonService::download(target, modsDir, nullptr, savePath, error);

        if (!self) return;
        QMetaObject::invokeMethod(self.data(), [self, savePath, error]() {
            if (!self) return;
            self->busy_ = false;
            self->btnDownload_->setEnabled(true);
            if (error.empty()) {
                self->setStatus(QString("已下载到 mods：%1")
                                    .arg(QString::fromStdString(savePath)));
                self->modDownloaded();
            } else {
                self->setStatus(QString::fromStdString(error), true);
            }
        }, Qt::QueuedConnection);
    });
    connect(worker, &QThread::finished, worker, &QObject::deleteLater);
    worker->start();
}
