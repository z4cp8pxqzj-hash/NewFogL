#include "VersionSelectPage.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QFileDialog>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QDesktopServices>
#include <QUrl>
#include <QSettings>
#include <QTimer>
#include <QApplication>
#include <QMetaObject>
#include <QPointer>

#include <thread>

#include "core/PathResolver.h"
#include "core/Config.h"
#include "instance/InstanceManager.h"
#include "fs/FileUtil.h"
#include "NFButton.h"
#include "NFListWidget.h"
#include "NFDialog.h"
#include "NFTheme.h"
#include "LoginDialog.h"
#include "pack/PackImporter.h"

namespace {

/**
 * 取目录的显示名（只看末段目录名）
 *
 * 完整路径作为列表项的第二行小字显示
 *
 * @param path 目录完整路径
 * @return 末段目录名；取不到时回退为完整路径
 */
QString folderDisplayName(const QString& path) {
    const QString name = QFileInfo(path).fileName();
    return name.isEmpty() ? path : name;
}

/**
 * 判断当前是否已登录正版账号
 *
 * 只做本地配置判断，真正的在线校验在登录流程里完成
 *
 * @return 已登录返回 true
 */
bool hasLoggedIn() {
    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());
    return NewFogL::Config::hasLoggedInAccount(cfg);
}

} // namespace

/**
 * VersionSelectPage.cpp - 版本选择双栏布局实现
 *
 * 说明：
 *   · 新建实例前检查登录态；未登录时弹「未登录」并引导登录
 *   · 新建成功后发 gameDownloadRequested，由主窗口接管下载
 *   · 记住上次选中的游戏目录，下次启动时恢复
 *   · 全部颜色取自 NFTheme
 *
 * @author NewFogL
 * @since 1.0.0
 */
VersionSelectPage::VersionSelectPage(QWidget *parent) : QWidget(parent) {
    setupUi();
    setupStyle();
}

void VersionSelectPage::reload() {
    if (!currentFolderPath_.isEmpty()) {
        loadInstancesFromFolder(currentFolderPath_);
    }
}

void VersionSelectPage::setupUi() {
    auto *mainLayout = new QVBoxLayout(this);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 顶部导航栏 =====
    auto *topBar = new QWidget(this);
    topBar->setObjectName("topBar");
    topBar->setFixedHeight(50);
    auto *topLayout = new QHBoxLayout(topBar);
    topLayout->setContentsMargins(15, 0, 15, 0);

    auto *btnBack = new NFButton("← 返回", topBar);
    btnBack->setStyleType(NFButton::StyleType::Normal);
    btnBack->setFixedSize(80, 32);
    connect(btnBack, &NFButton::clicked, this, &VersionSelectPage::goBack);

    auto *titleLabel = new QLabel("实例选择", topBar);
    titleLabel->setObjectName("titleLabel");

    topLayout->addWidget(btnBack);
    topLayout->addSpacing(15);
    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    mainLayout->addWidget(topBar);

    // ===== 核心分栏 =====
    splitter_ = new QSplitter(Qt::Horizontal, this);
    splitter_->setObjectName("mainSplitter");
    splitter_->setChildrenCollapsible(false);

    // --- 左侧：游戏目录 ---
    auto *leftPanel = new QWidget(splitter_);
    auto *leftLayout = new QVBoxLayout(leftPanel);
    leftLayout->setContentsMargins(15, 15, 10, 15);
    leftLayout->setSpacing(10);

    auto *folderHeaderRow = new QHBoxLayout();
    auto *folderHeader = new QLabel("游戏目录", leftPanel);
    folderHeader->setObjectName("sectionTitle");

    btnRemoveDir_ = new NFButton("移除目录", leftPanel);
    btnRemoveDir_->setStyleType(NFButton::StyleType::Outline);
    btnRemoveDir_->setFixedSize(70, 24);
    btnRemoveDir_->setFontSize(12);

    folderHeaderRow->addWidget(folderHeader);
    folderHeaderRow->addStretch();
    folderHeaderRow->addWidget(btnRemoveDir_);
    leftLayout->addLayout(folderHeaderRow);

    folderList_ = new NFListWidget(leftPanel);

    QString mcPath = QString::fromStdString(NewFogL::PathResolver::getMcDir());
    auto *defaultItem = new QListWidgetItem(folderDisplayName(mcPath));
    defaultItem->setData(Qt::UserRole, mcPath);
    defaultItem->setData(NFListWidget::kRoleSubText, mcPath);
    folderList_->addItem(defaultItem);

    leftLayout->addWidget(folderList_);

    // --- 右侧：实例列表 ---
    auto *rightPanel = new QWidget(splitter_);
    auto *rightLayout = new QVBoxLayout(rightPanel);
    rightLayout->setContentsMargins(10, 15, 15, 15);
    rightLayout->setSpacing(10);

    auto *instanceHeaderLayout = new QHBoxLayout();
    auto *instanceHeader = new QLabel("实例列表", rightPanel);
    instanceHeader->setObjectName("sectionTitle");

    btnOpenFolder_ = new NFButton("打开目录", rightPanel);
    btnOpenFolder_->setStyleType(NFButton::StyleType::Primary);
    btnOpenFolder_->setFixedSize(80, 26);
    btnOpenFolder_->setFontSize(12);

    btnNewInstance_ = new NFButton("+ 新建实例", rightPanel);
    btnNewInstance_->setStyleType(NFButton::StyleType::Outline);
    btnNewInstance_->setFixedSize(80, 26);
    btnNewInstance_->setFontSize(12);

    btnDeleteInstance_ = new NFButton("- 删除实例", rightPanel);
    btnDeleteInstance_->setStyleType(NFButton::StyleType::Danger);
    btnDeleteInstance_->setFixedSize(80, 26);
    btnDeleteInstance_->setFontSize(12);

    instanceHeaderLayout->addWidget(instanceHeader);
    instanceHeaderLayout->addStretch();
    instanceHeaderLayout->addWidget(btnOpenFolder_);
    instanceHeaderLayout->addSpacing(10);
    instanceHeaderLayout->addWidget(btnNewInstance_);
    instanceHeaderLayout->addWidget(btnDeleteInstance_);
    rightLayout->addLayout(instanceHeaderLayout);

    instanceList_ = new NFListWidget(rightPanel);
    rightLayout->addWidget(instanceList_);

    auto *actionLayout = new QHBoxLayout();
    actionLayout->setSpacing(10);

    btnImport_ = new NFButton("+ 导入整合包", rightPanel);
    btnImport_->setStyleType(NFButton::StyleType::Primary);
    btnImport_->setFixedHeight(36);

    btnAddFolder_ = new NFButton("+ 选择文件夹", rightPanel);
    btnAddFolder_->setStyleType(NFButton::StyleType::Outline);
    btnAddFolder_->setFixedHeight(36);

    actionLayout->addWidget(btnImport_);
    actionLayout->addWidget(btnAddFolder_);
    rightLayout->addLayout(actionLayout);

    splitter_->addWidget(leftPanel);
    splitter_->addWidget(rightPanel);
    splitter_->setSizes({240, 760});
    mainLayout->addWidget(splitter_, 1);

    // ===== 初始目录：优先恢复上次选择 =====
    QSettings settings("NewFogL", "Launcher");
    const QString lastFolder = settings.value("lastFolder").toString();

    QString startFolder = mcPath;
    int startRow = 0;

    if (!lastFolder.isEmpty() && lastFolder != mcPath && QDir(lastFolder).exists()) {
        auto *lastItem = new QListWidgetItem(folderDisplayName(lastFolder));
        lastItem->setData(Qt::UserRole, lastFolder);
        lastItem->setData(NFListWidget::kRoleSubText, lastFolder);
        folderList_->addItem(lastItem);
        startFolder = lastFolder;
        startRow = folderList_->count() - 1;
    }

    folderList_->setCurrentRow(startRow);
    loadInstancesFromFolder(startFolder);

    connect(folderList_, &QListWidget::itemClicked, this, [this](QListWidgetItem *item) {
        if (item) {
            QString path = item->data(Qt::UserRole).toString();
            if (!path.isEmpty()) {
                loadInstancesFromFolder(path);
            }
        }
    });

    connect(instanceList_, &QListWidget::itemClicked, this, [this](QListWidgetItem *item) {
        if (item && (item->flags() & Qt::ItemIsSelectable)) {
            emit instanceSelected(item->text());
        }
    });

    connect(btnOpenFolder_, &NFButton::clicked, this, [this]() {
        if (!currentFolderPath_.isEmpty() && QDir(currentFolderPath_).exists()) {
            QDesktopServices::openUrl(QUrl::fromLocalFile(currentFolderPath_));
        } else {
            NFDialog dlg("提示", "当前文件夹不存在或路径为空。", false, this);
            dlg.exec();
        }
    });

    connect(btnAddFolder_, &NFButton::clicked, this, [this]() {
        QString dir = QFileDialog::getExistingDirectory(this, "选择 Minecraft 文件夹", "", QFileDialog::ShowDirsOnly);
        if (!dir.isEmpty()) {
            bool exists = false;
            for (int i = 0; i < folderList_->count(); ++i) {
                if (folderList_->item(i)->data(Qt::UserRole).toString() == dir) {
                    exists = true;
                    folderList_->setCurrentRow(i);
                    loadInstancesFromFolder(dir);
                    break;
                }
            }
            if (!exists) {
                auto *newItem = new QListWidgetItem(folderDisplayName(dir));
                newItem->setData(Qt::UserRole, dir);
                newItem->setData(NFListWidget::kRoleSubText, dir);
                folderList_->addItem(newItem);
                folderList_->setCurrentRow(folderList_->count() - 1);
                loadInstancesFromFolder(dir);
            }
        }
    });

    // 新建实例：未登录先引导登录
    connect(btnNewInstance_, &NFButton::clicked, this, [this]() {
        if (!hasLoggedIn()) {
            NFDialog prompt("未登录", "请登录正版账号。", false, this, "登录", "取消");
            if (prompt.exec() != QDialog::Accepted) return;

            LoginDialog login(this);
            if (login.exec() != QDialog::Accepted) return;
            emit loginStateChanged();
        }

        NFDialog dlg("新建实例", "请输入新实例的名称：", true, this);
        if (dlg.exec() == QDialog::Accepted) {
            QString name = dlg.getInputText().trimmed();
            if (name.isEmpty()) return;

            // 实例名会进入命令行与目录，禁止引号、路径分隔符与上跳写法
            if (name.contains('"') || name.contains('\\') || name.contains('/')
                || name.contains("..")) {
                NFDialog errDlg("错误",
                    "实例名不能包含引号、斜杠或连续两个点。", false, this);
                errDlg.exec();
                return;
            }

            QString targetDir = QDir(currentFolderPath_).absoluteFilePath("versions/" + name);
            if (QDir(targetDir).exists()) {
                NFDialog errDlg("错误", "该实例名已存在！", false, this);
                errDlg.exec();
                return;
            }

            try {
                QDir().mkpath(targetDir);

                // 新建实例的默认 Java 主版本读全局设置，之后可在实例设置里改
                const int defaultJava = NewFogL::Config::loadGlobal(
                    NewFogL::PathResolver::getConfigPath()).java.defaultVersion == 21
                    ? 21 : 17;

                QString jsonPath = targetDir + "/instance.json";
                QFile file(jsonPath);
                if (file.open(QIODevice::WriteOnly)) {
                    // 不写 loader：共存模式下实例不声明单一加载器，
                    // mod 归属由扫描器按每个 jar 自己判断
                    QByteArray jsonStr = "{\n  \"instanceName\": \"" + name.toUtf8()
                        + "\",\n  \"gameVersion\": \"1.20.1\",\n"
                        + "  \"javaVersion\": "
                        + QByteArray::number(defaultJava) + "\n}";
                    file.write(jsonStr);
                    file.close();
                }

                QString globalInstDir = QString::fromStdString(NewFogL::PathResolver::getInstancesDir());
                QDir().mkpath(globalInstDir);
                QString globalJsonPath = globalInstDir + "/" + name + ".json";
                QFile::copy(jsonPath, globalJsonPath);

                if (currentFolderPath_ == QString::fromStdString(NewFogL::PathResolver::getMcDir())) {
                    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getCacheDir()) + "/" + name);
                    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getModsDir()) + "/" + name + "/mods");
                    QDir().mkpath(QString::fromStdString(NewFogL::PathResolver::getLogsDir()) + "/" + name);
                }

                QSettings instanceSettings("NewFogL", "Launcher");
                instanceSettings.setValue("lastInstance", name);

                loadInstancesFromFolder(currentFolderPath_);

                // 新建完成，交给主窗口下载游戏文件
                emit gameDownloadRequested(name);

            } catch (...) {
                NFDialog errDlg("错误", "创建实例时发生错误。", false, this);
                errDlg.exec();
            }
        }
    });

    // 移除所选游戏目录：只从启动器列表移除入口，目录本身与实例都不删除
    connect(btnRemoveDir_, &NFButton::clicked, this, [this]() {
        QListWidgetItem *item = folderList_->currentItem();
        if (!item) {
            NFDialog warn("提示", "请先选择一个游戏目录。", false, this);
            warn.exec();
            return;
        }

        const QString path = item->data(Qt::UserRole).toString();
        const QString mcPath = QString::fromStdString(NewFogL::PathResolver::getMcDir());

        // 默认目录由启动器自带，移除后下次启动还会自动出现，直接禁止
        if (QDir::cleanPath(path) == QDir::cleanPath(mcPath)) {
            NFDialog warn("提示",
                          "默认游戏目录由启动器自带，不能移除。\n"
                          "如需移除其他目录，请先在左侧选中它。",
                          false, this);
            warn.exec();
            return;
        }

        NFDialog dlg("移除游戏目录",
                     "确定要把目录 [" + path + "] 从启动器列表中移除吗？\n\n"
                     "这只会移除启动器里的入口，目录本身与其中已有的实例都会完整保留。",
                     false, this, "移除", "取消");
        if (dlg.exec() != QDialog::Accepted) return;

        const bool wasCurrent =
            QDir::cleanPath(currentFolderPath_) == QDir::cleanPath(path);

        delete folderList_->takeItem(folderList_->row(item));

        // 被移除的目录如果被记作上次选择，必须清掉，否则下次启动还会恢复它
        QSettings settings("NewFogL", "Launcher");
        if (settings.value("lastFolder").toString() == path) {
            settings.remove("lastFolder");
        }

        if (wasCurrent) {
            folderList_->setCurrentRow(0);
            const QString firstPath =
                folderList_->item(0)->data(Qt::UserRole).toString();
            loadInstancesFromFolder(firstPath);
        }
    });

    // 删除实例逻辑
    connect(btnDeleteInstance_, &NFButton::clicked, this, [this]() {
        QListWidgetItem *item = instanceList_->currentItem();
        if (!item || !(item->flags() & Qt::ItemIsSelectable)) {
            NFDialog warnDlg("提示", "请先选择一个有效的实例。", false, this);
            warnDlg.exec();
            return;
        }

        QString targetName = item->text();
        NFDialog dlg("确认删除", "确定要删除实例 [" + targetName + "] 吗？\n该操作不可恢复。", false, this);

        if (dlg.exec() == QDialog::Accepted) {
            // 统一走 InstanceManager：它会把 versions、cache、mods、instances 里的
            // 副本一起删掉，避免这里手删时漏掉 mods 与日志目录
            NewFogL::InstanceManager::remove(targetName.toStdString());

            // 实例级 QSettings 也一并清掉，防止下次同名实例继承旧配置
            QSettings settings("NewFogL", "Launcher");
            settings.remove("instance/" + targetName);
            if (settings.value("lastInstance").toString() == targetName) {
                settings.remove("lastInstance");
            }

            // 侧边栏不能继续指着已经删掉的实例
            emit instanceSelected("");

            loadInstancesFromFolder(currentFolderPath_);
        }
    });

    // 导入整合包：先选文件与校验登录，再两段式导入
    connect(btnImport_, &NFButton::clicked, this, [this]() {
        const QString file = QFileDialog::getOpenFileName(
            this, "选择整合包", "",
            "整合包 (*.nfp *.zip *.mrpack);;NewFogL 整合包 (*.nfp);;所有文件 (*.*)");
        if (file.isEmpty()) return;

        if (!hasLoggedIn()) {
            NFDialog prompt("未登录", "请登录正版账号。", false, this, "登录", "取消");
            if (prompt.exec() != QDialog::Accepted) return;

            LoginDialog login(this);
            if (login.exec() != QDialog::Accepted) return;
            emit loginStateChanged();
        }

        // 第一段：只探测类型与版本，不创建实例、不落盘
        NewFogL::ImportOptions options;
        options.sourceNfpPath = file.toStdString();
        options.allowForeignPack = false;

        QApplication::setOverrideCursor(Qt::WaitCursor);
        const NewFogL::ImportResult probe =
            NewFogL::PackImporter::importPack(options, nullptr);
        QApplication::restoreOverrideCursor();

        // 版本不符、类型不认识都在这一步被拦下
        if (!probe.errorMsg.empty()) {
            NFDialog err("无法导入", QString::fromStdString(probe.errorMsg), false, this);
            err.exec();
            return;
        }

        // 外来包先说明限制，用户点取消就什么都不做
        if (probe.needsConfirm) {
            NFDialog confirm("不是 NewFogL 整合包",
                             QString::fromStdString(probe.confirmMessage), false, this,
                             "继续导入", "取消");
            if (confirm.exec() != QDialog::Accepted) return;
        }

        // 第二段：确认后放到后台线程真正搬运，避免大包把界面卡死
        options.allowForeignPack = true;
        QPointer<VersionSelectPage> self(this);

        std::thread([self, options]() {
            const NewFogL::ImportResult result =
                NewFogL::PackImporter::importPack(options, nullptr);

            if (!self) return;
            QMetaObject::invokeMethod(self.data(), [self, result]() {
                if (!self) return;

                if (!result.success) {
                    NFDialog err("导入失败",
                                 QString::fromStdString(result.errorMsg), false, self);
                    err.exec();
                    return;
                }

                // 导入固定落在 exe 所在游戏目录；若当前看的是别的目录，
                // 直接切回第一项，否则用户看不到刚导入的实例
                const QString mcDir =
                    QString::fromStdString(NewFogL::PathResolver::getMcDir());
                self->folderList_->setCurrentRow(0);
                self->loadInstancesFromFolder(mcDir);

                // 选中刚导入的实例，侧边栏跟着更新
                const QString name = QString::fromStdString(result.instanceName);
                for (int i = 0; i < self->instanceList_->count(); ++i) {
                    if (self->instanceList_->item(i)->text() == name) {
                        self->instanceList_->setCurrentRow(i);
                        emit self->instanceSelected(name);
                        break;
                    }
                }

                QString msg = QString("整合包已导入。\n实例名：%1\n游戏版本：%2")
                                  .arg(name)
                                  .arg(QString::fromStdString(result.gameVersion));
                if (result.modCount > 0)
                    msg += QString("\n已放入模组：%1 个").arg(result.modCount);
                if (result.pendingCount > 0)
                    msg += QString("\n待下载文件：%1 个，已在 Mod 管理里标红，"
                                   "悬停对应行即可点「下载」查看获取地址。")
                               .arg(result.pendingCount);

                NFDialog ok("导入完成", msg, false, self);
                ok.exec();
            }, Qt::QueuedConnection);
        }).detach();
    });
}

void VersionSelectPage::loadInstancesFromFolder(const QString& folderPath) {
    currentFolderPath_ = folderPath;
    instanceList_->clear();

    // 记住本次选择的目录，下次启动直接回到这里
    QSettings folderSettings("NewFogL", "Launcher");
    folderSettings.setValue("lastFolder", folderPath);

    QString versionsPath = QDir(folderPath).absoluteFilePath("versions");
    QDir versionsDir(versionsPath);

    if (!versionsDir.exists()) {
        auto *emptyItem = new QListWidgetItem("未找到 versions 文件夹");
        emptyItem->setFlags(emptyItem->flags() & ~Qt::ItemIsSelectable);
        instanceList_->addItem(emptyItem);
        emit instanceSelected("");
        return;
    }

    auto dirs = versionsDir.entryInfoList(QDir::Dirs | QDir::NoDotAndDotDot);
    int count = 0;
    for (const auto& dirInfo : dirs) {
        QString vName = dirInfo.fileName();

        // 被“从启动器移除”的实例只隐藏入口，文件夹与存档完整保留，
        // 用户删掉这个标记文件即可恢复显示
        if (QFile::exists(dirInfo.absoluteFilePath() + "/.launcher-removed")) {
            continue;
        }

        bool hasInstanceJson = QFile::exists(dirInfo.absoluteFilePath() + "/instance.json");
        bool hasVanillaJson = QFile::exists(dirInfo.absoluteFilePath() + "/" + vName + ".json");

        if (hasInstanceJson || hasVanillaJson) {
            instanceList_->addItem(vName);
            count++;
        }
    }

    if (count == 0) {
        auto *emptyItem = new QListWidgetItem("暂无版本，请导入或新建");
        emptyItem->setFlags(emptyItem->flags() & ~Qt::ItemIsSelectable);
        instanceList_->addItem(emptyItem);
        emit instanceSelected("");
    } else {
        QSettings settings("NewFogL", "Launcher");
        QString lastInst = settings.value("lastInstance").toString();

        int targetRow = -1;
        for (int i = 0; i < instanceList_->count(); ++i) {
            if (instanceList_->item(i)->text() == lastInst) {
                targetRow = i;
                break;
            }
        }

        if (targetRow != -1) {
            instanceList_->setCurrentRow(targetRow);
            QTimer::singleShot(0, this, [this, lastInst]() {
                emit instanceSelected(lastInst);
            });
        } else {
            instanceList_->setCurrentRow(0);
            QString firstInst = instanceList_->item(0)->text();
            QTimer::singleShot(0, this, [this, firstInst]() {
                emit instanceSelected(firstInst);
            });
        }
    }
}

void VersionSelectPage::setupStyle() {
    this->setStyleSheet(NFTheme::styleSheet(R"(
        VersionSelectPage { background-color: @bgPage; }
        #topBar { background-color: @bgPanel; border-bottom: 1px solid @borderSoft; }
        QLabel#titleLabel { color: @textPrimary; font-size: 16px; font-weight: bold; }
        QSplitter#mainSplitter::handle { background-color: @borderSoft; width: 1px; }
        QLabel#sectionTitle { color: @textSecondary; font-size: 13px; font-weight: bold; }
    )"));
}