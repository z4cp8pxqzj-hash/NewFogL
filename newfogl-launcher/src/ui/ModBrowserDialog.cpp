#include "ModBrowserDialog.h"

#include "NFButton.h"
#include "NFListWidget.h"
#include "NFTheme.h"
#include "core/PathResolver.h"
#include "instance/InstanceManager.h"
#include "mod/AddonService.h"

#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QListWidgetItem>
#include <QMetaObject>
#include <QPointer>
#include <QThread>
#include <QVBoxLayout>

/**
 * ModBrowserDialog.cpp - Mod 在线下载对话框实现
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 组织搜索框、结果列表、版本列表与操作按钮
 *   · 把耗时请求放到后台线程，结果回主线程刷新
 *
 * 依赖：
 *   · AddonService / InstanceManager / PathResolver
 *   · NFListWidget / NFButton / NFTheme
 *
 * @author NewFogL
 * @since 1.0.0
 */

namespace {

    /** 项目版本固定为 1.20.1，与项目目标一致 */
    constexpr const char* kGameVersion = "1.20.1";

    /** 结果列表项存放项目 id 的角色 */
    constexpr int kRoleProjectId = Qt::UserRole + 1;

}

ModBrowserDialog::ModBrowserDialog(const QString& instanceName, QWidget* parent)
    : QDialog(parent), instanceName_(instanceName) {
    gameVersion_ = QString::fromLatin1(kGameVersion);

    // 共存模式下实例不声明加载器，所以不给搜索加加载器过滤：
    // 三家平台的模组都能搜到，装进来以后由扫描器判断归属

    setupUi();
    setupStyle();
    startSearch();
}

void ModBrowserDialog::setupUi() {
    setWindowTitle("下载 Mod");
    resize(760, 540);

    auto* layout = new QVBoxLayout(this);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(12);

    // ---- 搜索行 ----
    auto* searchRow = new QHBoxLayout();
    searchRow->setSpacing(12);

    searchEdit_ = new QLineEdit(this);
    searchEdit_->setPlaceholderText("搜索 Modrinth 上的 Mod…");
    searchEdit_->setClearButtonEnabled(true);
    searchRow->addWidget(searchEdit_, 1);

    btnSearch_ = new NFButton("搜索", this);
    btnSearch_->setStyleType(NFButton::StyleType::Primary);
    btnSearch_->setFixedHeight(30);
    btnSearch_->setFixedWidth(72);
    searchRow->addWidget(btnSearch_);

    layout->addLayout(searchRow);

    // ---- 结果与版本两栏 ----
    auto* lists = new QHBoxLayout();
    lists->setSpacing(16);

    auto* left = new QVBoxLayout();
    left->setSpacing(8);
    left->addWidget(new QLabel("搜索结果", this));
    resultList_ = new NFListWidget(this);
    left->addWidget(resultList_, 1);
    lists->addLayout(left, 3);

    auto* right = new QVBoxLayout();
    right->setSpacing(8);
    right->addWidget(new QLabel("可用版本", this));
    versionList_ = new NFListWidget(this);
    right->addWidget(versionList_, 1);
    lists->addLayout(right, 2);

    layout->addLayout(lists, 1);

    // ---- 底部状态与操作 ----
    auto* bottom = new QHBoxLayout();
    bottom->setSpacing(12);

    statusLabel_ = new QLabel("输入关键词开始搜索", this);
    statusLabel_->setObjectName("statusLabel");
    statusLabel_->setWordWrap(false);
    bottom->addWidget(statusLabel_, 1);

    btnDownload_ = new NFButton("下载", this);
    btnDownload_->setStyleType(NFButton::StyleType::Primary);
    btnDownload_->setFixedHeight(32);
    btnDownload_->setFixedWidth(88);
    btnDownload_->setEnabled(false);
    bottom->addWidget(btnDownload_);

    btnClose_ = new NFButton("关闭", this);
    btnClose_->setStyleType(NFButton::StyleType::Normal);
    btnClose_->setFixedHeight(32);
    btnClose_->setFixedWidth(72);
    bottom->addWidget(btnClose_);

    layout->addLayout(bottom);

    // ---- 信号 ----
    connect(btnSearch_, &NFButton::clicked, this, &ModBrowserDialog::startSearch);
    connect(searchEdit_, &QLineEdit::returnPressed, this, &ModBrowserDialog::startSearch);
    connect(btnClose_, &NFButton::clicked, this, &QDialog::reject);
    connect(btnDownload_, &NFButton::clicked, this, &ModBrowserDialog::downloadSelected);

    connect(resultList_, &QListWidget::itemClicked, this,
            [this](QListWidgetItem* item) {
                if (!item) return;
                loadVersions(item->data(kRoleProjectId).toString(), item->text());
            });

    connect(versionList_, &QListWidget::currentRowChanged, this,
            [this](int row) {
                btnDownload_->setEnabled(row >= 0 && row < static_cast<int>(versions_.size()));
            });
}

void ModBrowserDialog::setupStyle() {
    setStyleSheet(NFTheme::styleSheet(R"(
        QDialog {
            background: @bgPanel;
        }
        QLabel {
            color: @textSecondary;
            font-size: 13px;
        }
        QLabel#statusLabel {
            color: @textMuted;
        }
        QLineEdit {
            background: @bgInput;
            border: 1px solid @borderInput;
            border-radius: 6px;
            padding: 6px 10px;
            color: @textPrimary;
            font-size: 13px;
        }
    )"));
}

void ModBrowserDialog::setStatus(const QString& text, bool warn) {
    statusLabel_->setText(text);
    statusLabel_->setStyleSheet(warn
        ? QString("color: %1;").arg(NFTheme::kDanger)
        : QString());
}

void ModBrowserDialog::startSearch() {
    if (busy_) return;

    NewFogL::Addons::Query query;
    query.text = searchEdit_->text().trimmed().toStdString();
    query.gameVersion = gameVersion_.toStdString();
    query.loader = loader_.toStdString();
    query.pageSize = 20;

    busy_ = true;
    const int serial = ++requestSerial_;
    setStatus("正在搜索…");

    QPointer<ModBrowserDialog> self(this);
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

void ModBrowserDialog::applyResults(const NewFogL::Addons::Results& results) {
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

void ModBrowserDialog::loadVersions(const QString& projectId, const QString& title) {
    if (busy_ || projectId.isEmpty()) return;

    currentProjectId_ = projectId;
    currentTitle_ = title;

    busy_ = true;
    setStatus(QString("正在读取 %1 的版本…").arg(title));

    const QString gameVersion = gameVersion_;
    const QString loader = loader_;
    const int serial = ++requestSerial_;

    QPointer<ModBrowserDialog> self(this);
    QThread* worker = QThread::create([self, projectId, gameVersion, loader, serial]() {
        NewFogL::Addons::Versions versions;
        NewFogL::AddonService::fetchVersions(projectId.toStdString(),
                                             gameVersion.toStdString(),
                                             loader.toStdString(),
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

void ModBrowserDialog::applyVersions(const NewFogL::Addons::Versions& versions) {
    versions_ = versions.list;
    versionList_->clear();

    if (versions.status == NewFogL::Addons::Status::Failed) {
        setStatus(versions.error.empty() ? "读取版本失败"
                                         : QString::fromStdString(versions.error), true);
        return;
    }

    if (versions_.empty()) {
        setStatus("这个项目没有匹配当前实例版本与加载器的文件", true);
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

void ModBrowserDialog::downloadSelected() {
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

    QPointer<ModBrowserDialog> self(this);
    QThread* worker = QThread::create([self, target, modsDir]() {
        std::string savePath;
        std::string error;
        NewFogL::AddonService::download(target, modsDir, nullptr, savePath, error);

        if (!self) return;
        QMetaObject::invokeMethod(self.data(), [self, savePath, error]() {
            if (!self) return;
            self->busy_ = false;
            if (error.empty()) {
                self->setStatus(QString("已下载到 mods：%1")
                                    .arg(QString::fromStdString(savePath)));
                self->btnDownload_->setEnabled(true);
                self->modDownloaded();
            } else {
                self->setStatus(QString::fromStdString(error), true);
                self->btnDownload_->setEnabled(true);
            }
        }, Qt::QueuedConnection);
    });
    connect(worker, &QThread::finished, worker, &QObject::deleteLater);
    worker->start();
}
