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

    auto *titleLabel = new QLabel("实例设置", topBar);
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

    // 1. 顶部概览卡片
    auto *card1 = new QWidget();
    card1->setObjectName("settingCard");
    auto *c1Layout = new QVBoxLayout(card1);
    nameLabel_ = new QLabel(currentInstanceName_);
    nameLabel_->setObjectName("boldText");
    c1Layout->addWidget(nameLabel_);
    layout->addWidget(card1);

    // 2. 个性化卡片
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

    // 修改版本名逻辑
    connect(btnRename, &NFButton::clicked, this, [this]() {
        NFDialog dlg("修改版本名", "请输入新的实例名称：", true, this);
        if (dlg.exec() == QDialog::Accepted) {
            QString newName = dlg.getInputText().trimmed();
            if (newName.isEmpty() || newName == currentInstanceName_) return;

            if (NewFogL::InstanceManager::exists(newName.toStdString())) {
                NFDialog errDlg("错误", "该实例名已存在！", false, this);
                errDlg.exec();
                return;
            }

            QString oldName = currentInstanceName_;
            std::string oldStr = oldName.toStdString();
            std::string newStr = newName.toStdString();

            try {
                std::filesystem::rename(NewFogL::PathResolver::getInstanceDir(oldStr), NewFogL::PathResolver::getInstanceDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getInstanceCacheDir(oldStr), NewFogL::PathResolver::getInstanceCacheDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getModsDir() + "\\" + oldStr, NewFogL::PathResolver::getModsDir() + "\\" + newStr);
                std::filesystem::rename(NewFogL::PathResolver::getInstanceLogDir(oldStr), NewFogL::PathResolver::getInstanceLogDir(newStr));
                std::filesystem::rename(NewFogL::PathResolver::getInstancesDir() + "\\" + oldStr + ".json", NewFogL::PathResolver::getInstancesDir() + "\\" + newStr + ".json");

                NewFogL::InstanceConfig cfg = NewFogL::InstanceManager::load(newStr);
                cfg.instanceName = newStr;
                NewFogL::InstanceManager::save(cfg);

                currentInstanceName_ = newName;
                nameLabel_->setText(newName);
                emit instanceNameChanged(oldName, newName);

                NFDialog okDlg("成功", "实例名称已修改。", false, this);
                okDlg.exec();
            } catch (const std::exception& e) {
                NFDialog errDlg("错误", "重命名文件夹失败，请检查文件是否被占用。", false, this);
                errDlg.exec();
            }
        }
    });

    // 3. 快捷方式卡片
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

    // 4. 高级管理卡片
    auto *card4 = new QWidget();
    card4->setObjectName("settingCard");
    auto *c4Layout = new QVBoxLayout(card4);
    auto *title4 = new QLabel("高级管理");
    title4->setObjectName("cardTitle");
    c4Layout->addWidget(title4);
    
    auto *btnLayout4 = new QHBoxLayout();
    btnLayout4->setSpacing(15);
    
    auto *btnExport = new NFButton("导出启动脚本");
    btnExport->setStyleType(NFButton::StyleType::Outline);
    btnExport->setFixedHeight(32);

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

    connect(btnExport, &NFButton::clicked, this, [this]() {
        QString scriptPath = QString::fromStdString(NewFogL::PathResolver::getScriptsDir()) + "\\" + currentInstanceName_ + ".bat";
        if (NewFogL::FileUtil::exists(scriptPath.toStdString())) {
            QDesktopServices::openUrl(QUrl::fromLocalFile(QFileInfo(scriptPath).absolutePath()));
        } else {
            NFDialog dlg("提示", "尚未生成启动脚本，请先启动一次游戏。", false, this);
            dlg.exec();
        }
    });

    connect(btnFix, &NFButton::clicked, this, [this]() {
        NFDialog dlg("提示", "开始补全文件...（依赖资源释放逻辑）", false, this);
        dlg.exec();
    });

    connect(btnDelete, &NFButton::clicked, this, [this]() {
        NFDialog dlg("确认删除", "确定要彻底删除实例 [" + currentInstanceName_ + "] 吗？\n该操作不可恢复。", false, this);
        if (dlg.exec() == QDialog::Accepted) {
            NewFogL::InstanceManager::remove(currentInstanceName_.toStdString());
            emit goBack(); 
        }
    });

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

    // 启动选项（这里已经彻底去掉了版本隔离和游戏窗口标题）
    auto *card1 = new QWidget(); card1->setObjectName("settingCard");
    auto *c1 = new QVBoxLayout(card1);
    c1->addWidget(new QLabel("启动选项"));
    auto *form1 = new QGridLayout();
    
    form1->addWidget(new QLabel("Java"), 0, 0);
    auto *comboJava = new QComboBox(); comboJava->addItem("自动选择");
    form1->addWidget(comboJava, 0, 1);
    
    c1->addLayout(form1);
    layout->addWidget(card1);

    // 内存分配
    auto *card2 = new QWidget(); card2->setObjectName("settingCard");
    auto *c2 = new QVBoxLayout(card2);
    c2->addWidget(new QLabel("内存分配"));
    c2->addWidget(new QRadioButton("跟随全局设置"));
    auto *rbAuto = new QRadioButton("自动配置");
    rbAuto->setChecked(true);
    c2->addWidget(rbAuto);
    c2->addWidget(new QRadioButton("自定义"));
    c2->addWidget(new QSlider(Qt::Horizontal));
    layout->addWidget(card2);

    // 服务器（这里已经彻底去掉了登录方式）
    auto *card3 = new QWidget(); card3->setObjectName("settingCard");
    auto *c3 = new QVBoxLayout(card3);
    c3->addWidget(new QLabel("服务器"));
    auto *form3 = new QGridLayout();
    
    form3->addWidget(new QLabel("自动进入服务器"), 0, 0);
    form3->addWidget(new QLineEdit(), 0, 1);
    
    c3->addLayout(form3);
    layout->addWidget(card3);

    // 高级选项
    auto *card4 = new QWidget(); card4->setObjectName("settingCard");
    auto *c4 = new QVBoxLayout(card4);
    c4->addWidget(new QLabel("高级选项"));
    auto *form4 = new QGridLayout();
    form4->addWidget(new QLabel("Java 虚拟机参数"), 0, 0, Qt::AlignTop);
    auto *txtJvm = new QTextEdit(); txtJvm->setPlaceholderText("跟随全局设置"); txtJvm->setFixedHeight(60);
    form4->addWidget(txtJvm, 0, 1);
    form4->addWidget(new QLabel("游戏参数"), 1, 0);
    form4->addWidget(new QLineEdit(), 1, 1);
    c4->addLayout(form4);
    layout->addWidget(card4);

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
        
        QLabel#cardTitle {
            font-size: 14px;
            font-weight: bold;
            color: #333333;
        }
        QLabel { font-size: 13px; color: #333; }
        QLabel#boldText { font-size: 15px; font-weight: bold; }
        
        QComboBox, QLineEdit, QTextEdit {
            background-color: #F8F9FA;
            border: 1px solid #D0D0D0;
            border-radius: 4px;
            padding: 6px;
            font-size: 13px;
        }
        QComboBox:focus, QLineEdit:focus, QTextEdit:focus {
            border: 1px solid #2C74F1;
            background-color: #FFFFFF;
        }
        QComboBox { padding-right: 20px; }
        
        QCheckBox, QRadioButton { font-size: 13px; color: #333; spacing: 8px; }
    )");
}