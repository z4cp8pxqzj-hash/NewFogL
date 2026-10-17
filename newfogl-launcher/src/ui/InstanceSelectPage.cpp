#include "InstanceSelectPage.h"
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QListWidget>
#include "instance/InstanceManager.h"
#include "core/PathResolver.h"

/**
 * InstanceSelectPage.cpp - 版本选择页面实现
 *
 * 文档依据：11 UI设计文档 四、左栏
 */
InstanceSelectPage::InstanceSelectPage(QWidget *parent) : QWidget(parent) {
    setupUi();
    setupStyle();
}

void InstanceSelectPage::setupUi() {
    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);

    // ===== 顶部导航栏 =====
    auto *titleBar = new QWidget(this);
    titleBar->setObjectName("titleBar");
    titleBar->setFixedHeight(48);
    auto *titleLayout = new QHBoxLayout(titleBar);
    titleLayout->setContentsMargins(15, 0, 15, 0);

    auto *btnBack = new QPushButton("←", titleBar);
    btnBack->setObjectName("btnBack");
    btnBack->setFixedSize(36, 30);
    // 点击返回主页面
    connect(btnBack, &QPushButton::clicked, this, &InstanceSelectPage::goBack);

    auto *titleLabel = new QLabel("版本选择", titleBar);
    titleLabel->setObjectName("titleLabel");

    titleLayout->addWidget(btnBack);
    titleLayout->addWidget(titleLabel);
    titleLayout->addStretch();
    layout->addWidget(titleBar);

    // ===== 滚动内容区 =====
    scrollArea_ = new QScrollArea(this);
    scrollArea_->setWidgetResizable(true);
    scrollArea_->setObjectName("scrollArea");
    
    auto *scrollContent = new QWidget(scrollArea_);
    scrollContent->setObjectName("scrollContent");
    auto *scrollLayout = new QVBoxLayout(scrollContent);
    scrollLayout->setContentsMargins(20, 20, 20, 20);
    scrollLayout->setSpacing(15);

    // 1. 文件夹列表标题
    auto *labelFolderList = new QLabel("文件夹列表", scrollContent);
    labelFolderList->setObjectName("sectionTitle");
    scrollLayout->addWidget(labelFolderList);

    // 获取真实实例和路径
    auto realInstances = NewFogL::InstanceManager::loadAll();
    QStringList instanceNames;
    for (const auto &inst : realInstances) {
        if (inst.instanceName.find("__smoke") != std::string::npos) continue;
        instanceNames << QString::fromStdString(inst.instanceName);
    }
    if (instanceNames.isEmpty()) {
        instanceNames << "__smoke_test__";
    }

    // 获取真实的 .minecraft 路径
    QString realPath = QString::fromStdString(NewFogL::PathResolver::getMcDir());
    
    // 添加真实的文件夹组
    scrollLayout->addWidget(createFolderGroup("当前文件夹", realPath, instanceNames));

    // 2. 添加或导入标题
    auto *labelAddImport = new QLabel("添加或导入", scrollContent);
    labelAddImport->setObjectName("sectionTitle");
    scrollLayout->addWidget(labelAddImport);

    auto *btnAddFolder = new QPushButton("⊕ 添加已有文件夹", scrollContent);
    auto *btnImport = new QPushButton("↻ 导入整合包", scrollContent);
    btnAddFolder->setObjectName("btnAction");
    btnImport->setObjectName("btnAction");

    scrollLayout->addWidget(btnAddFolder);
    scrollLayout->addWidget(btnImport);
    scrollLayout->addStretch();

    scrollArea_->setWidget(scrollContent);
    layout->addWidget(scrollArea_, 1);
}

QWidget* InstanceSelectPage::createFolderGroup(const QString& folderName, 
                                               const QString& folderPath, 
                                               const QStringList& instances) {
    auto *group = new QWidget();
    group->setObjectName("folderGroup");
    auto *layout = new QVBoxLayout(group);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);

    auto *header = new QWidget(group);
    header->setObjectName("folderHeader");
    auto *headerLayout = new QHBoxLayout(header);
    headerLayout->setContentsMargins(15, 10, 15, 10);

    auto *nameLabel = new QLabel(folderName, header);
    nameLabel->setObjectName("folderName");
    auto *pathLabel = new QLabel(folderPath, header);
    pathLabel->setObjectName("folderPath");
    
    headerLayout->addWidget(nameLabel);
    headerLayout->addWidget(pathLabel);
    headerLayout->addStretch();

    auto *btnSettings = new QPushButton("⚙", header);
    btnSettings->setObjectName("btnSettings");
    btnSettings->setFixedSize(24, 24);
    headerLayout->addWidget(btnSettings);

    layout->addWidget(header);

    auto *listWidget = new QListWidget(group);
    listWidget->setObjectName("instancesList");
    listWidget->setSelectionMode(QAbstractItemView::SingleSelection);
    
    int maxVersions = qMin(instances.size(), 1000);
    for (int i = 0; i < maxVersions; ++i) {
        listWidget->addItem(instances[i]);
    }

    int h = listWidget->sizeHintForRow(0) * qMin(listWidget->count(), 8) + 10;
    if (listWidget->count() == 0) h = 50;
    listWidget->setFixedHeight(h);

    layout->addWidget(listWidget);
    return group;
}

void InstanceSelectPage::setupStyle() {
    this->setStyleSheet(R"(
        InstanceSelectPage { 
            background-color: #F8F9FA; 
            border-bottom-left-radius: 8px; 
            border-bottom-right-radius: 8px; 
        }
        #titleBar { 
            background-color: #2C74F1; 
            border-top-left-radius: 8px; 
            border-top-right-radius: 8px; 
        }
        QPushButton#btnBack { 
            background: transparent; color: #FFFFFF; border: none; font-size: 18px; 
        }
        QPushButton#btnBack:hover { 
            background: rgba(255,255,255,0.2); border-radius: 4px;
        }
        QLabel#titleLabel { 
            color: #FFFFFF; font-size: 16px; font-weight: bold; margin-left: 10px;
        }
        
        QScrollArea#scrollArea { border: none; background-color: #F8F9FA; }
        QWidget#scrollContent { background-color: #F8F9FA; }
        
        QLabel#sectionTitle {
            color: #666666; font-size: 13px; font-weight: bold; margin-top: 10px;
        }
        
        QWidget#folderGroup {
            background-color: #FFFFFF; border: 1px solid #EAEAEA; border-radius: 6px;
        }
        QWidget#folderHeader { border-bottom: 1px solid #EAEAEA; }
        QLabel#folderName { color: #2C74F1; font-size: 14px; font-weight: bold; }
        QLabel#folderPath { color: #999999; font-size: 12px; margin-left: 10px; }
        QPushButton#btnSettings {
            background: transparent; color: #999999; border: none; font-size: 16px;
        }
        QPushButton#btnSettings:hover { color: #2C74F1; }
        
        QListWidget#instancesList {
            background: transparent; border: none; font-size: 14px; color: #333333; outline: none;
        }
        QListWidget#instancesList::item {
            padding: 10px 15px; border-bottom: 1px solid #F5F5F5;
        }
        QListWidget#instancesList::item:hover { background-color: #F5F5F5; }
        QListWidget#instancesList::item:selected {
            background-color: #E8F0FE; color: #2C74F1; border-left: 3px solid #2C74F1;
        }
        
        QPushButton#btnAction {
            background-color: #FFFFFF; color: #333333; border: 1px solid #EAEAEA;
            border-radius: 6px; padding: 12px; font-size: 14px; text-align: left;
        }
        QPushButton#btnAction:hover { background-color: #F5F5F5; }
    )");
}