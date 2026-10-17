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
#include <filesystem>

#include "NFButton.h"
#include "NFDialog.h"
#include "core/PathResolver.h"
#include "core/Logger.h"
#include "instance/InstanceManager.h"
#include "resource/ResourceExtractor.h"
#include "fs/FileUtil.h"

/**
 * InstanceSettingsPage.cpp - 实例设置页面实现
 *
 * @author NewFogL
 * @since 1.0.0
 */
InstanceSettingsPage::InstanceSettingsPage(QWidget *parent) : QWidget(parent) {
    setupUi();
    setupStyle();
}

void InstanceSettingsPage::setInstanceName(const QString& instanceName) {
    currentInstanceName_ = instanceName;
    if (nameLabel_) {
        nameLabel_->setText(instanceName);
    }
}

void InstanceSettingsPage::setupUi() {
    auto *mainLayout = new QVBoxLayout(this);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    // ===== 顶部返回栏 =====
    auto *topBar = new QWidget(this);
    topBar->setObjectName("topBar");
    topBar->setFixedHeight(50);
    auto *topLayout = new QHBoxLayout(topBar);
    topLayout->setContentsMargins(15, 0, 15, 0);

    auto *btnBack = new NFButton("← 返回", topBar);
    btnBack->setStyleType(NFButton::StyleType::Normal);
    btnBack->setFixedSize(80, 32);
    connect(btnBack, &NFButton::clicked, this, &InstanceSettingsPage::goBack);

    auto *titleLabel = new QLabel("实例设置 (已更新)", topBar); // 加个后缀证明是新版
    titleLabel->setObjectName("titleLabel");

    topLayout->addWidget(btnBack);
    topLayout->addSpacing(15);
    topLayout->addWidget(titleLabel);
    topLayout->addStretch();
    mainLayout->addWidget(topBar);

    // ===== 主体左右布局 =====
    auto *contentLayout = new QHBoxLayout();
    contentLayout->setContentsMargins(0, 0, 0, 0);
    contentLayout->setSpacing(0);

    // --- 左侧导航 ---
    auto *navContainer = new QWidget(this);
    navContainer->setObjectName("navContainer");
    navContainer->setFixedWidth(220);
    auto *navLayout = new QVBoxLayout(navContainer);
    navLayout->setContentsMargins(15, 20, 15, 20);

    navList_ = new QListWidget(navContainer);
    navList_->setObjectName("navList");
    navList_->addItem("概览");
    navList_->addItem("设置");
    navList_->addItem("Mod 管理");
    navList_->addItem("导出");
    navList_->setCurrentRow(0);
    navLayout->addWidget(navList_);

    // --- 右侧内容栈 ---
    pageStack_ = new QStackedWidget(this);
    pageStack_->setObjectName("pageStack");
    
    pageStack_->addWidget(createOverviewPage());
    pageStack_->addWidget(createSettingsPage());
    pageStack_->addWidget(createPlaceholderPage("Mod 管理功能开发中..."));
    pageStack_->addWidget(createPlaceholderPage("导出功能开发中..."));

    contentLayout->addWidget(navContainer);
    contentLayout->addWidget(pageStack_, 1);

    mainLayout->addLayout(contentLayout, 1);

    connect(navList_, &QListWidget::currentRowChanged, pageStack_, &QStackedWidget::setCurrentIndex);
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

    // 顶部概览卡片
    auto *card1 = new QWidget();
    card1->setObjectName("settingCard");
    auto *c1Layout = new QVBoxLayout(card1);
    nameLabel_ = new QLabel(currentInstanceName_);
    nameLabel_->setObjectName("boldText");
    c1Layout->addWidget(nameLabel_);
    layout->addWidget(card1);

    layout->addStretch();
    scrollArea->setWidget(content);
    return scrollArea;
}

// ================== 设置页面 ==================
QWidget* InstanceSettingsPage::createSettingsPage() {
    auto *scrollArea = new QScrollArea();
    scrollArea->setWidgetResizable(true);
    
    auto *content = new QWidget();
    content->setObjectName("scrollContent");
    auto *layout = new QVBoxLayout(content);
    layout->setContentsMargins(20, 20, 20, 20);
    layout->setSpacing(15);

    // 【此处添加了巨大的红字测试】
    auto *testLabel = new QLabel("如果你看到这段红字，说明你跑的绝对是新编译的程序！", this);
    testLabel->setStyleSheet("color: red; font-size: 18px; font-weight: bold; background: yellow; padding: 10px;");
    layout->addWidget(testLabel);

    // 仅保留 Java 选项，其余全部干掉
    auto *card1 = new QWidget(); card1->setObjectName("settingCard");
    auto *c1 = new QVBoxLayout(card1);
    c1->addWidget(new QLabel("启动选项"));
    auto *form1 = new QGridLayout();
    
    form1->addWidget(new QLabel("Java"), 0, 0);
    auto *comboJava = new QComboBox(); comboJava->addItem("自动选择");
    form1->addWidget(comboJava, 0, 1);
    
    c1->addLayout(form1);
    layout->addWidget(card1);

    layout->addStretch();
    scrollArea->setWidget(content);
    return scrollArea;
}

QWidget* InstanceSettingsPage::createPlaceholderPage(const QString& title) {
    auto *w = new QWidget();
    auto *l = new QVBoxLayout(w);
    auto *label = new QLabel(title);
    label->setAlignment(Qt::AlignCenter);
    label->setStyleSheet("font-size: 18px; color: #999;");
    l->addWidget(label);
    return w;
}

void InstanceSettingsPage::setupStyle() {
    this->setStyleSheet(R"(
        InstanceSettingsPage { background-color: #F3F4F6; }
        #topBar { background-color: #FFFFFF; border-bottom: 1px solid #EAEAEA; }
        QLabel#titleLabel { color: #333333; font-size: 16px; font-weight: bold; }
        
        #navContainer { background-color: #FFFFFF; border-right: 1px solid #EAEAEA; }
        QListWidget#navList {
            background: transparent; border: none; outline: none; font-size: 14px;
        }
        QListWidget#navList::item {
            padding: 12px 15px; border-radius: 6px; margin-bottom: 5px; color: #333;
        }
        QListWidget#navList::item:selected {
            background-color: #EBF2FF; color: #2C74F1; font-weight: bold;
        }
        
        #pageStack { background: transparent; }
        QScrollArea { border: none; background: transparent; }
        
        QWidget#settingCard {
            background-color: #FFFFFF;
            border: 1px solid #EAEAEA;
            border-radius: 8px;
            padding: 15px;
        }
        
        QLabel { font-size: 13px; color: #333; }
        QLabel#boldText { font-size: 15px; font-weight: bold; }
        
        QComboBox, QLineEdit, QTextEdit {
            background-color: #F8F9FA; border: 1px solid #D0D0D0;
            border-radius: 4px; padding: 6px; font-size: 13px;
        }
    )");
}