#include "VersionSelectPage.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QLabel>

#include "core/PathResolver.h"
#include "instance/InstanceManager.h"
#include "NFButton.h"
#include "NFListWidget.h"
#include "NFDialog.h"

/**
 * VersionSelectPage.cpp - 版本选择双栏布局实现（全自绘版）
 *
 * @author NewFogL
 * @since 1.0.0
 */
VersionSelectPage::VersionSelectPage(QWidget *parent) : QWidget(parent) {
    setupUi();
    setupStyle();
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
    btnBack->setFixedSize(80, 32);
    connect(btnBack, &NFButton::clicked, this, &VersionSelectPage::goBack);

    auto *titleLabel = new QLabel("版本选择", topBar);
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

    // --- 左侧 ---
    auto *leftPanel = new QWidget(splitter_);
    auto *leftLayout = new QVBoxLayout(leftPanel);
    leftLayout->setContentsMargins(15, 15, 10, 15);
    leftLayout->setSpacing(10);

    auto *folderHeader = new QLabel("文件夹列表", leftPanel);
    folderHeader->setObjectName("sectionTitle");
    leftLayout->addWidget(folderHeader);

    folderList_ = new NFListWidget(leftPanel);
    folderList_->setWordWrap(true); 
    
    std::string realMcDir = NewFogL::PathResolver::getMcDir();
    QString mcPath = QString::fromStdString(realMcDir);
    if (mcPath.isEmpty()) mcPath = "未找到 .minecraft";
    folderList_->addItem("当前文件夹\n(" + mcPath + ")");
    leftLayout->addWidget(folderList_);

    // --- 右侧 ---
    auto *rightPanel = new QWidget(splitter_);
    auto *rightLayout = new QVBoxLayout(rightPanel);
    rightLayout->setContentsMargins(10, 15, 15, 15);
    rightLayout->setSpacing(10);

    auto *instanceHeaderLayout = new QHBoxLayout();
    auto *instanceHeader = new QLabel("实例列表", rightPanel);
    instanceHeader->setObjectName("sectionTitle");
    
    btnNewInstance_ = new NFButton("+ 新建实例", rightPanel);
    btnNewInstance_->setFixedSize(80, 26);
    btnNewInstance_->setFontSize(12);

    btnDeleteInstance_ = new NFButton("- 删除实例", rightPanel);
    btnDeleteInstance_->setFixedSize(80, 26);
    btnDeleteInstance_->setFontSize(12);
    
    instanceHeaderLayout->addWidget(instanceHeader);
    instanceHeaderLayout->addStretch();
    instanceHeaderLayout->addWidget(btnNewInstance_);
    instanceHeaderLayout->addWidget(btnDeleteInstance_);
    rightLayout->addLayout(instanceHeaderLayout);

    instanceList_ = new NFListWidget(rightPanel);
    
    auto instances = NewFogL::InstanceManager::loadAll();
    for (const auto& inst : instances) {
        if (inst.instanceName.find("__smoke") != std::string::npos) continue;
        instanceList_->addItem(QString::fromStdString(inst.instanceName));
    }

    if (instanceList_->count() == 0) {
        auto *emptyItem = new QListWidgetItem("暂无实例，请导入或新建");
        emptyItem->setFlags(emptyItem->flags() & ~Qt::ItemIsSelectable);
        emptyItem->setForeground(QColor("#999999"));
        instanceList_->addItem(emptyItem);
    } else {
        // 默认选中第一个，并通知外部
        instanceList_->setCurrentRow(0);
        emit instanceSelected(instanceList_->item(0)->text());
    }
    
    rightLayout->addWidget(instanceList_);

    auto *actionLayout = new QHBoxLayout();
    actionLayout->setSpacing(10);
    
    btnImport_ = new NFButton("+ 导入整合包", rightPanel);
    btnImport_->setPrimary(true);
    btnImport_->setFixedHeight(36);
    
    btnAddFolder_ = new NFButton("+ 选择文件夹", rightPanel);
    btnAddFolder_->setFixedHeight(36);
    
    actionLayout->addWidget(btnImport_);
    actionLayout->addWidget(btnAddFolder_);
    rightLayout->addLayout(actionLayout);

    splitter_->addWidget(leftPanel);
    splitter_->addWidget(rightPanel);
    splitter_->setSizes({280, 620}); 
    mainLayout->addWidget(splitter_, 1);

    // ===== 事件绑定 =====
    
    // 【核心新增】点击列表项时，发射选中信号
    connect(instanceList_, &QListWidget::itemClicked, this, [this](QListWidgetItem *item) {
        if (item && (item->flags() & Qt::ItemIsSelectable)) {
            emit instanceSelected(item->text());
        }
    });

    connect(btnImport_, &NFButton::clicked, this, [this]() {
        NFDialog dlg("提示", "导入整合包功能正在开发中...", false, this);
        dlg.exec();
    });

    connect(btnAddFolder_, &NFButton::clicked, this, [this]() {
        NFDialog dlg("提示", "即将打开系统文件夹选择器（自绘目录树过于庞大，此处暂用系统组件）。", false, this);
        if (dlg.exec() == QDialog::Accepted) {}
    });
    
    connect(btnNewInstance_, &NFButton::clicked, this, [this]() {
        NFDialog dlg("新建实例", "请输入新实例的名称：", true, this);
        if (dlg.exec() == QDialog::Accepted) {
            QString name = dlg.getInputText().trimmed();
            if (name.isEmpty()) return;

            try {
                NewFogL::InstanceConfig cfg;
                cfg.instanceName = name.toStdString();
                NewFogL::InstanceManager::createInstanceDirectories(cfg.instanceName);
                NewFogL::InstanceManager::save(cfg);
                
                if (instanceList_->count() > 0 && !(instanceList_->item(0)->flags() & Qt::ItemIsSelectable)) {
                    delete instanceList_->takeItem(0);
                }
                instanceList_->addItem(name);
                instanceList_->setCurrentItem(instanceList_->item(instanceList_->count() - 1));
                
                // 【核心新增】新建成功后自动选中并通知
                emit instanceSelected(name);
                
            } catch (...) {
                NFDialog errDlg("错误", "创建实例时发生错误。", false, this);
                errDlg.exec();
            }
        }
    });

    connect(btnDeleteInstance_, &NFButton::clicked, this, [this]() {
        QListWidgetItem *item = instanceList_->currentItem();
        if (!item || !(item->flags() & Qt::ItemIsSelectable)) {
            NFDialog warnDlg("提示", "请先选择一个实例。", false, this);
            warnDlg.exec();
            return;
        }

        QString targetName = item->text();
        NFDialog dlg("确认删除", "确定要删除实例 [" + targetName + "] 吗？\n该操作不可恢复。", false, this);
        
        if (dlg.exec() == QDialog::Accepted) {
            try {
                NewFogL::InstanceManager::remove(targetName.toStdString());
            } catch (...) {}

            for (int i = instanceList_->count() - 1; i >= 0; --i) {
                if (instanceList_->item(i)->text() == targetName) {
                    delete instanceList_->takeItem(i);
                    break;
                }
            }
            if (instanceList_->count() == 0) {
                auto *emptyItem = new QListWidgetItem("暂无实例，请导入或新建");
                emptyItem->setFlags(emptyItem->flags() & ~Qt::ItemIsSelectable);
                instanceList_->addItem(emptyItem);
                emit instanceSelected(""); // 列表空了通知外部
            } else {
                instanceList_->setCurrentRow(0);
                emit instanceSelected(instanceList_->item(0)->text());
            }
        }
    });
}

void VersionSelectPage::setupStyle() {
    this->setStyleSheet(R"(
        VersionSelectPage { background-color: #F3F4F6; }
        #topBar { background-color: #FFFFFF; border-bottom: 1px solid #EAEAEA; }
        QLabel#titleLabel { color: #333333; font-size: 16px; font-weight: bold; }
        QSplitter#mainSplitter::handle { background-color: #E0E0E0; width: 1px; }
        QLabel#sectionTitle { color: #666666; font-size: 13px; font-weight: bold; }
    )");
}