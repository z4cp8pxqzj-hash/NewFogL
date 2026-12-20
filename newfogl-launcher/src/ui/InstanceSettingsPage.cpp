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
#include <QSignalBlocker>
#include <QGridLayout>
#include <QDesktopServices>
#include <QUrl>
#include <QFileDialog>
#include <QFileInfo>
#include <QDir>
#include <QTimer>
#include <QThread>
#include <QPointer>
#include <QMetaObject>
#include <QPainter>
#include <QSettings>
#include <QMouseEvent>
#include <QStyleOptionSlider>
#include <QVariantAnimation>
#include <QtMath>
#include <QVariant>
#include <filesystem>
#include <system_error>
#include <utility>
#include <vector>
#include <windows.h>

#include "NFButton.h"
#include "NFDialog.h"
#include "InstanceWidgets.h"
#include "ModManagePage.h"
#include "ModBrowserPage.h"
#include "ExportPage.h"
#include "NFTheme.h"
#include "core/PathResolver.h"
#include "core/Config.h"
#include "core/Logger.h"
#include "pack/PackExporter.h"
#include "instance/InstanceManager.h"
#include "instance/JunctionSync.h"
#include "resource/ResourceExtractor.h"
#include "fs/FileUtil.h"

namespace {

    /**
     * UTF-8 路径转宽字符
     *
     * @param path UTF-8 编码的路径
     * @return 宽字符路径；失败返回空串
     *
     * 注意事项：
     *   · 实例重命名需要直接调用 std::filesystem::rename，
     *     中文实例名必须先转宽字符，否则路径按系统 ANSI 解释会失败
     */
    std::wstring utf8ToWide(const std::string& path) {
        if (path.empty()) return L"";

        const int size = MultiByteToWideChar(
            CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()), nullptr, 0);
        if (size <= 0) return L"";

        std::wstring result(static_cast<size_t>(size), L'\0');
        MultiByteToWideChar(CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                            result.data(), size);
        return result;
    }

    /**
     * UTF-8 路径转 std::filesystem::path
     *
     * @param path UTF-8 编码的路径
     * @return 可安全操作中文路径的对象
     */
    std::filesystem::path toPath(const std::string& path) {
        return std::filesystem::path(utf8ToWide(path));
    }

}

// 底片滑动时长（毫秒）
constexpr int kNavSlideMs = 180;

/**
 * 读取全局设置里的内存分配值
 *
 * 全局为自动配置时，与全局设置页保持同一套算法：
 * 取可分配内存的一半，限制在 1~8 GB
 *
 * @return 分配内存（MB）
 */
static long long globalAllocMB() {
    NewFogL::GlobalConfig cfg =
        NewFogL::Config::loadGlobal(NewFogL::PathResolver::getConfigPath());

    if (!cfg.memory.autoMode) {
        return cfg.memory.allocMB;
    }

    MEMORYSTATUSEX status;
    status.dwLength = sizeof(status);
    if (!GlobalMemoryStatusEx(&status)) return 4096;

    long long totalMB = status.ullTotalPhys / (1024 * 1024);
    long long usedMB  = (status.ullTotalPhys - status.ullAvailPhys) / (1024 * 1024);
    long long freeMB  = totalMB - usedMB;

    long long autoMB = (freeMB / 2 / 1024) * 1024;
    if (autoMB < 1024)  autoMB = 1024;
    if (autoMB > 8192)  autoMB = 8192;
    return autoMB;
}

/**
 * InstanceSettingsPage.cpp - 实例设置页业务实现
 *
 * 职责：
 *   · setupUi：顶部返回栏 + 左侧导航（选中底片可滑动）+ 右侧 QStackedWidget 四个子页面
 *   · createOverviewPage：版本名卡片 → 修改版本名 → 快捷方式 → 高级管理
 *   · createSettingsPage：Java 选择 + 内存分配 + JVM 参数 + 游戏参数
 *   · loadSettings / saveSettings：按实例名持久化上次配置到 QSettings
 *   · refreshBars：刷新系统已用内存、滑块可分配范围与分配条刻度
 *
 * 说明：
 *   · 导航底片、内存滑块与内存条均为自绘控件，定义在 InstanceWidgets.h
 *   · 全部颜色取自 NFTheme，本文件不再出现字面色号
 *   · "跟随全局设置" 的内存值从全局配置读取，不再显示空条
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
    if (browsePage_) {
        browsePage_->setInstanceName(instanceName);
    }

    // 切到另一个实例时回到概览，避免停留在上个实例看过的子页
    if (navList_) {
        navList_->setCurrentRow(0);
        // navList_ 的声明类型是 QListWidget，这里还原成实际的自绘列表
        static_cast<NavListWidget*>(navList_)->setPillRow(0);
    }

    loadSettings();
}

void InstanceSettingsPage::loadSettings() {
    if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") return;

    loading_ = true;

    QSettings settings("NewFogL", "Launcher");
    QString key = "instance/" + currentInstanceName_;

    // Java 主版本与自定义路径以 instance.json 为准，界面其它项仍在 QSettings
    NewFogL::InstanceConfig instCfg =
        NewFogL::InstanceManager::load(currentInstanceName_.toStdString());
    const bool customJava = !instCfg.javaPath.empty();
    const int javaVer = instCfg.javaVersion == 21 ? 21 : 17;

    if (javaCombo_) {
        javaCombo_->blockSignals(true);
        javaCombo_->setCurrentIndex(customJava ? 2 : (javaVer == 21 ? 1 : 0));
        javaCombo_->blockSignals(false);
    }
    if (javaPathEdit_) {
        javaPathEdit_->setText(QString::fromStdString(instCfg.javaPath));
    }
    if (javaPathRow_) {
        javaPathRow_->setVisible(customJava);
    }
    if (javaWarnLabel_) {
        javaWarnLabel_->setVisible(!customJava && javaVer == 21);
    }

    int allocMode = settings.value(key + "/allocMode", 1).toInt();
    if (rbGlobal_ && rbAuto_ && rbCustom_) {
        if      (allocMode == 0) rbGlobal_->setChecked(true);
        else if (allocMode == 2) rbCustom_->setChecked(true);
        else                     rbAuto_->setChecked(true);
    }

    int allocMB = settings.value(key + "/allocMB", 4096).toInt();
    if (allocSlider_) {
        int snapped = ((allocMB + 512) / 1024) * 1024;
        allocSlider_->setValue(snapped);
    }

    if (jvmArgsEdit_) {
        jvmArgsEdit_->setPlainText(settings.value(key + "/jvmArgs").toString());
    }

    if (gameArgsEdit_) {
        gameArgsEdit_->setText(settings.value(key + "/gameArgs").toString());
    }

    refreshBars();

    loading_ = false;
}

void InstanceSettingsPage::saveSettings() {
    if (loading_) return;

    if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") return;

    QSettings settings("NewFogL", "Launcher");
    QString key = "instance/" + currentInstanceName_;

    if (javaCombo_) {
        // 读改写，保留 loader / 内存 / 错误提示等其它字段
        NewFogL::InstanceConfig instCfg =
            NewFogL::InstanceManager::load(currentInstanceName_.toStdString());
        const int index = javaCombo_->currentIndex();

        if (index == 2) {
            instCfg.javaPath = javaPathEdit_
                ? javaPathEdit_->text().trimmed().toStdString()
                : std::string();
            // 自定义路径为空时退回默认 Java 17，避免留下一个空的自定义项
            if (instCfg.javaPath.empty()) {
                instCfg.javaVersion = 17;
            }
        } else {
            instCfg.javaPath.clear();
            instCfg.javaVersion = index == 1 ? 21 : 17;
        }

        if (!NewFogL::InstanceManager::save(instCfg)) {
            NewFogL::Logger::instance().warn(
                "Instance", "实例 Java 配置保存失败: "
                + currentInstanceName_.toStdString());
        }
    }

    int allocMode = 1;
    if (rbGlobal_ && rbGlobal_->isChecked())      allocMode = 0;
    else if (rbCustom_ && rbCustom_->isChecked()) allocMode = 2;
    settings.setValue(key + "/allocMode", allocMode);

    if (allocSlider_) {
        settings.setValue(key + "/allocMB", allocSlider_->value());
    }

    if (jvmArgsEdit_) {
        settings.setValue(key + "/jvmArgs", jvmArgsEdit_->toPlainText());
    }

    if (gameArgsEdit_) {
        settings.setValue(key + "/gameArgs", gameArgsEdit_->text());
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

    // 可分配上限必须留安全余量：至少留下 2 GB 或总量的 20%
    long long reserve = totalMB / 5;
    if (reserve < 2048) reserve = 2048;
    if (reserve > 8192) reserve = 8192;
    limitMB -= reserve;
    if (limitMB < 1024) limitMB = 1024;

    sysBar_->setValues(usedMB, totalMB);

    // 正在拖动时不改动范围，避免打断拖动造成卡顿
    if (!allocSlider_->isSliderDown()) {
        int maxGB = (int)(limitMB / 1024);
        if (maxGB < 1) maxGB = 1;
        allocSlider_->setRange(1024, maxGB * 1024);
    }

    // 橙条：跟随全局设置或当前实例的自定义值
    long long allocMB = 0;
    if (rbGlobal_ && rbGlobal_->isChecked()) {
        allocMB = globalAllocMB();

        // 把全局值回显到滑块上，切到自定义时有个合理起点
        if (!allocSlider_->isSliderDown()) {
            int shown = static_cast<int>(
                qMin<long long>(allocMB, allocSlider_->maximum()));
            if (allocSlider_->value() != shown) {
                QSignalBlocker blocker(allocSlider_);
                allocSlider_->setValue(shown);
            }
        }
    } else {
        allocMB = allocSlider_->value();
    }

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

    // 下载 Mod 是页面栈里的第 5 页（索引 4），不占导航行：
    // 只能从 Mod 管理的「浏览下载」按钮进来，返回时回到 Mod 管理页
    browsePage_ = new ModBrowserPage(pageStack_);
    pageStack_->addWidget(browsePage_);

    connect(modPage_, &ModManagePage::browseRequested, this, [this]() {
        browsePage_->setInstanceName(currentInstanceName_);
        pageStack_->setCurrentWidget(browsePage_);
    });

    connect(browsePage_, &ModBrowserPage::backRequested, this, [this]() {
        // 进入下载页时用 setCurrentWidget 不改变导航行，currentRow 仍停在 2，
        // 若再 setCurrentRow(2) 设相同值不会发射 currentRowChanged，返回按钮就失效。
        // 所以导航行已停在 Mod 管理(2) 时直接切回该页 widget。
        if (navList_->currentRow() == 2) {
            pageStack_->setCurrentWidget(modPage_);
        } else {
            navList_->setCurrentRow(2);
        }
    });

    connect(browsePage_, &ModBrowserPage::modDownloaded,
            modPage_, &ModManagePage::reloadFromDisk);

    // 导出：选好保存位置后在后台打包，避免阻塞界面
    connect(exportPage_, &ExportPage::exportRequested, this, [this]() {
        if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") {
            NFDialog dlg("提示", "请先选择一个实例。", false, this);
            dlg.exec();
            return;
        }

        const QString exportsDir =
            QString::fromStdString(NewFogL::PathResolver::getNewFogLDir()) + "\\exports";
        QDir().mkpath(exportsDir);

        const QString target = QFileDialog::getSaveFileName(
            this, "导出整合包",
            QDir(exportsDir).absoluteFilePath(currentInstanceName_ + ".nfp"),
            "NewFogL 整合包 (*.nfp)");
        if (target.isEmpty()) return;

        const std::string instanceName = currentInstanceName_.toStdString();
        const std::string outputPath   = target.toStdString();

        // 导出选项必须取自用户在当前页的勾选，不能再用默认值
        const NewFogL::ExportOptions options =
            exportPage_ ? exportPage_->buildOptions(currentInstanceName_)
                        : NewFogL::ExportOptions();

        QPointer<InstanceSettingsPage> self(this);

        QThread* thread = QThread::create([self, instanceName, outputPath, options]() {
            const NewFogL::ExportResult result =
                NewFogL::PackExporter::exportPack(instanceName, outputPath, options, nullptr);

            QMetaObject::invokeMethod(self, [self, result]() {
                if (!self) return;

                if (result.success) {
                    NFDialog dlg("导出完成",
                        "整合包已生成：\n" + QString::fromStdString(result.outputPath),
                        false, self);
                    dlg.exec();
                } else {
                    NFDialog dlg("导出失败",
                        QString::fromStdString(result.errorMsg),
                        false, self);
                    dlg.exec();
                }
            }, Qt::QueuedConnection);
        });

        connect(thread, &QThread::finished, thread, &QObject::deleteLater);
        thread->start();
    });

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
        if (dlg.exec() != QDialog::Accepted) return;

        const QString newName = dlg.getInputText().trimmed();
        const QString oldName = currentInstanceName_;
        if (newName.isEmpty() || newName == oldName) return;

        // 实例名会进入目录与命令行，规则必须和新建实例完全一致
        // M09-005：统一走 InstanceManager 集中校验（含保留名、
        // 首尾点/空格、控制字符等 Windows 口径）
        if (!NewFogL::InstanceManager::isValidInstanceName(
                newName.toStdString())) {
            NFDialog errDlg("错误",
                "实例名不合法：不能包含引号、斜杠、冒号等特殊字符，"
                "不能以点号或空格开头结尾，不能用 Windows 保留名，"
                "长度不超过 64 个字符。",
                false, this);
            errDlg.exec();
            return;
        }

        // Windows 文件系统不区分大小写，只改大小写时 exists 会命中自己，
        // 这里必须放行，否则这种改名永远被拦下
        const bool caseOnlyName = oldName.toLower() == newName.toLower();

        if (!caseOnlyName
            && NewFogL::InstanceManager::exists(newName.toStdString())) {
            NFDialog errDlg("错误", "该实例名已存在！", false, this);
            errDlg.exec();
            return;
        }

        // exists 只查 instances 下的 json，目录本身可能还残留着旧文件。
        // 直接改过去时，rename 会在"目标已存在"这一步失败，
        // 用户看到的是莫名其妙的"重命名失败"，所以先把五个目标路径查一遍
        if (!caseOnlyName) {
            const std::string newStrCheck = newName.toStdString();
            const std::vector<std::string> conflictPaths = {
                NewFogL::PathResolver::getInstanceDir(newStrCheck),
                NewFogL::PathResolver::getInstanceCacheDir(newStrCheck),
                NewFogL::PathResolver::getModsDir() + "\\" + newStrCheck,
                NewFogL::PathResolver::getInstanceLogDir(newStrCheck),
                NewFogL::PathResolver::getInstancesDir() + "\\" + newStrCheck + ".json"
            };
            for (const auto& path : conflictPaths) {
                if (!NewFogL::FileUtil::exists(path)) continue;

                NFDialog errDlg("错误",
                    "该名称下还有残留文件：\n" + QString::fromStdString(path)
                        + "\n请先删除它们，或换一个名字。",
                    false, this);
                errDlg.exec();
                return;
            }
        }
        const std::string oldStr = oldName.toStdString();
        const std::string newStr = newName.toStdString();

        // 逐个改名并记录已完成项；中途失败就按相反顺序回滚，
        // 否则会留下"目录改了、配置没改"的半新半旧实例
        std::vector<std::pair<std::string, std::string>> done;
        auto renameOne = [&done](const std::string& from, const std::string& to) {
            if (!NewFogL::FileUtil::exists(from)) return;   // 可选目录不存在就跳过
            std::filesystem::rename(toPath(from), toPath(to));
            done.emplace_back(from, to);
        };

        try {
            renameOne(NewFogL::PathResolver::getInstanceDir(oldStr),
                      NewFogL::PathResolver::getInstanceDir(newStr));
            renameOne(NewFogL::PathResolver::getInstanceCacheDir(oldStr),
                      NewFogL::PathResolver::getInstanceCacheDir(newStr));
            renameOne(NewFogL::PathResolver::getModsDir() + "\\" + oldStr,
                      NewFogL::PathResolver::getModsDir() + "\\" + newStr);
            renameOne(NewFogL::PathResolver::getInstanceLogDir(oldStr),
                      NewFogL::PathResolver::getInstanceLogDir(newStr));
            renameOne(NewFogL::PathResolver::getInstancesDir() + "\\" + oldStr + ".json",
                      NewFogL::PathResolver::getInstancesDir() + "\\" + newStr + ".json");

            NewFogL::InstanceConfig cfg = NewFogL::InstanceManager::load(newStr);
            cfg.instanceName = newStr;
            NewFogL::InstanceManager::save(cfg);

            // 实例目录里的 Junction 存的是绝对路径，改名后全部指向旧目录，
            // 在资源管理器里会显示成打不开的链接。这里立即重建一次，
            // 不依赖用户下次启动时才修好
            NewFogL::JunctionSync::syncAll(newStr);

            // QSettings 里的实例级配置按旧名存放，必须整体搬到新名下
            QSettings settings("NewFogL", "Launcher");
            settings.beginGroup("instance/" + oldName);
            QVariantMap moved;
            const QStringList keys = settings.childKeys();
            for (const QString& keyItem : keys) {
                moved.insert(keyItem, settings.value(keyItem));
            }
            settings.endGroup();
            settings.remove("instance/" + oldName);
            settings.beginGroup("instance/" + newName);
            for (auto it = moved.constBegin(); it != moved.constEnd(); ++it) {
                settings.setValue(it.key(), it.value());
            }
            settings.endGroup();
            if (settings.value("lastInstance").toString() == oldName) {
                settings.setValue("lastInstance", newName);
            }
            settings.sync();

            currentInstanceName_ = newName;
            if (nameLabel_) nameLabel_->setText(newName);
            emit instanceNameChanged(oldName, newName);
            loadSettings();

            NFDialog okDlg("成功", "实例名称已修改。", false, this);
            okDlg.exec();
        } catch (const std::exception&) {
            // 回滚：把已经改成功的目录逐个改回去
            std::error_code ec;
            for (auto it = done.rbegin(); it != done.rend(); ++it) {
                std::filesystem::rename(toPath(it->second), toPath(it->first), ec);
            }

            NFDialog errDlg("错误",
                "重命名失败，已尽量恢复原状。请确认没有游戏正在运行、目录未被占用。",
                false, this);
            errDlg.exec();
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

    // 启动脚本依赖加载器就绪，当前阶段先明确标为不可用，避免点了没反应
    auto *btnExport = new NFButton("导出启动脚本（待接入）");
    btnExport->setStyleType(NFButton::StyleType::Outline);
    btnExport->setFixedHeight(32);
    btnExport->setEnabled(false);
    btnExport->setToolTip("启动脚本需要加载器就绪后才能生成，将在核心阶段接入");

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

    connect(btnFix, &NFButton::clicked, this, [this]() {
        if (currentInstanceName_.isEmpty() || currentInstanceName_ == "未选择实例") {
            NFDialog dlg("提示", "请先选择一个实例。", false, this);
            dlg.exec();
            return;
        }
        // 与新建实例后的下载共用同一条流程：缺哪个文件就补哪个
        emit gameRepairRequested(currentInstanceName_);
    });

    connect(btnDelete, &NFButton::clicked, this, [this]() {
        NFDialog dlg("确认删除", "确定要彻底删除实例 [" + currentInstanceName_ + "] 吗？\n该操作不可恢复。", false, this);
        if (dlg.exec() != QDialog::Accepted) {
            return;
        }

        const QString removed = currentInstanceName_;

        // 删除失败通常是文件被游戏或资源管理器占用，必须提示而不是静默刷新
        if (!NewFogL::InstanceManager::remove(removed.toStdString())) {
            NFDialog err("删除失败",
                         "实例 [" + removed + "] 未能完全删除。\n"
                         "常见原因是游戏进程或资源管理器仍占用其中的文件，\n"
                         "关闭占用后重试。", false, this);
            err.exec();
            return;
        }

        // 实例级 QSettings 与最近实例记录一并清掉，防止下次同名实例继承旧配置
        QSettings settings("NewFogL", "Launcher");
        settings.remove("instance/" + removed);
        if (settings.value("lastInstance").toString() == removed) {
            settings.remove("lastInstance");
        }

        emit instanceDeleted(removed);
        emit goBack();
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
    javaCombo_->addItem("自定义路径");
    form1->addWidget(javaCombo_, 0, 1);

    javaPathRow_ = new QWidget(card1);
    auto *javaPathLayout = new QHBoxLayout(javaPathRow_);
    javaPathLayout->setContentsMargins(0, 0, 0, 0);
    javaPathLayout->setSpacing(8);

    javaPathEdit_ = new QLineEdit(javaPathRow_);
    javaPathEdit_->setPlaceholderText("选择 java.exe 或 javaw.exe");

    auto *btnBrowseJava = new NFButton("浏览", javaPathRow_);
    btnBrowseJava->setStyleType(NFButton::StyleType::Outline);
    btnBrowseJava->setFixedSize(64, 30);

    javaPathLayout->addWidget(javaPathEdit_, 1);
    javaPathLayout->addWidget(btnBrowseJava);
    form1->addWidget(javaPathRow_, 1, 1);
    javaPathRow_->hide();

    javaWarnLabel_ = new QLabel(
        "Java 21 会同时用于游戏 JVM。部分 Mod 只支持 Java 17，\n"
        "若启动后崩溃，请切回 Java 17 或改用自定义路径。");
    javaWarnLabel_->setWordWrap(true);
    javaWarnLabel_->setStyleSheet(NFTheme::styleSheet(
        "color: @industry;"
        "font-size: 12px;"
        "background-color: @tipBg;"
        "border: 1px solid @tipBorder;"
        "border-radius: 4px;"
        "padding: 8px;"));
    javaWarnLabel_->hide();
    c1->addWidget(javaWarnLabel_);

    connect(javaCombo_, &QComboBox::currentIndexChanged, this,
        [this](int index) {
            const bool custom = index == 2;
            if (javaPathRow_) javaPathRow_->setVisible(custom);
            if (javaWarnLabel_) javaWarnLabel_->setVisible(index == 1);
            saveSettings();
        });

    connect(btnBrowseJava, &NFButton::clicked, this, [this]() {
        const QString path = QFileDialog::getOpenFileName(
            this, "选择 Java 可执行文件", QString(),
            "Java 可执行文件 (java.exe javaw.exe);;所有文件 (*.*)");
        if (!path.isEmpty() && javaPathEdit_) {
            javaPathEdit_->setText(path);
            saveSettings();
        }
    });

    connect(javaPathEdit_, &QLineEdit::editingFinished, this, [this]() {
        saveSettings();
    });

    c1->addLayout(form1);

    auto *javaHint = new QLabel(
        "Java 17 / 21 决定游戏使用的 JVM；NewFog 加载器始终使用 Java 21。\n"
        "选择“自定义路径”时，路径优先于版本选择；留空则回到 Java 17。");
    javaHint->setWordWrap(true);
    javaHint->setStyleSheet(NFTheme::styleSheet(
        "color: @textMuted; font-size: 12px; background: transparent;"));
    c1->addWidget(javaHint);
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
        // 与加载器扫描的是同一处：NewFogL\mods\<实例名>\mods
        const QString modsPath = QString::fromStdString(
            NewFogL::PathResolver::getInstanceModsDir(currentInstanceName_.toStdString()));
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
            if      (totalMB >= 16384) maxMB = 8192;
            else if (totalMB >= 8192)  maxMB = 6144;
            else                        maxMB = 3072;

            // 安全余量：至少留下 2 GB 或总量的 20%
            long long reserve = totalMB / 5;
            if (reserve < 2048) reserve = 2048;
            if (reserve > 8192) reserve = 8192;
            long long usableMB = limitMB - reserve;
            if (usableMB < 1024) usableMB = 1024;
            if (maxMB > usableMB) maxMB = usableMB;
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
                refreshBars();   // 读取全局配置的内存分配并刷新两条内存条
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

    // ---- 高级选项 ----
    auto *card4 = new QWidget();
    card4->setObjectName("settingCard");
    auto *c4 = new QVBoxLayout(card4);
    c4->addWidget(new QLabel("高级选项"));

    auto *form4 = new QGridLayout();

    form4->addWidget(new QLabel("Java 虚拟机参数"), 0, 0, Qt::AlignTop);

    jvmArgsEdit_ = new QTextEdit();
    jvmArgsEdit_->setPlaceholderText("每行一个参数，例如 -XX:+UseG1GC");
    jvmArgsEdit_->setFixedHeight(60);
    form4->addWidget(jvmArgsEdit_, 0, 1);

    form4->addWidget(new QLabel("游戏参数"), 1, 0);

    gameArgsEdit_ = new QLineEdit();
    gameArgsEdit_->setPlaceholderText("例如 --fullscreen");
    form4->addWidget(gameArgsEdit_, 1, 1);

    c4->addLayout(form4);
    layout->addWidget(card4);

    // 输入后延迟保存：连续键入不会每敲一个字就写一次配置
    auto *jvmSaveTimer = new QTimer(this);
    jvmSaveTimer->setSingleShot(true);
    jvmSaveTimer->setInterval(400);
    connect(jvmArgsEdit_, &QTextEdit::textChanged, this, [jvmSaveTimer]() {
        jvmSaveTimer->start();
    });
    connect(jvmSaveTimer, &QTimer::timeout, this, [this]() {
        saveSettings();
    });

    connect(gameArgsEdit_, &QLineEdit::editingFinished, this, [this]() {
        saveSettings();
    });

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