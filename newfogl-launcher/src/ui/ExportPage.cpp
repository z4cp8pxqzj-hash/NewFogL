#include "ExportPage.h"

#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QGridLayout>
#include <QScrollArea>
#include <QLabel>
#include <QLineEdit>
#include <QCheckBox>
#include <QDir>

#include "NFButton.h"
#include "NFTheme.h"
#include "core/PathResolver.h"

/**
 * ExportPage.cpp - 「导出」页的界面实现
 *
 * 职责：
 *   · setupUi：Java 提示条 + 整合包信息卡片 + 导出内容列表卡片 + 底部开始导出
 *   · setInstanceName：填名称占位提示，并判定 TaCZ 枪包选项是否出现
 *   · 父项取消勾选时，其子项整片收起（与 PCL 一致）
 *   · 开始导出按钮只发 exportRequested()，不含任何打包逻辑
 *
 * 说明：
 *   · 控件集参照 PCL 的 PageInstanceExport.xaml，已删去与本项目无关的项与高级选项卡片
 *   · 层级缩进沿用 PCL 的 0 / 26 像素
 *   · 卡片、输入框、复选框不做自绘样式，交由父页样式表统一处理
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace {
// 子选项左缩进，对应 PCL XAML 里的 Margin="30,0,0,0"
constexpr int kSubIndent = 26;
}

ExportPage::ExportPage(QWidget *parent) : QWidget(parent) {
    setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
    setupUi();
    setupStyle();
}

// ---------------------------------------------------------------------------
// 实例与条件显示
// ---------------------------------------------------------------------------

bool ExportPage::hasTaczContent() const {
    if (instanceName_.isEmpty() || instanceName_ == "未选择实例") return false;

    // 枪包位于游戏工作目录，与存档、截图同一个根
    const QString indie = QString::fromStdString(
        NewFogL::PathResolver::getInstanceCacheDir(instanceName_.toStdString()));

    return QDir(indie + "/tacz").exists()
        || QDir(indie + "/config/tacz/custom").exists();
}

void ExportPage::refreshTaczRow() {
    if (!taczRow_) return;

    // 父项勾着才轮到看有没有枪包
    const bool modOn = boxMod_ ? boxMod_->isChecked() : true;
    taczRow_->setVisible(hasTacz_ && modOn);
}

void ExportPage::setInstanceName(const QString& instanceName) {
    instanceName_ = instanceName;

    // 名称留空时用实例名做占位提示，与 PCL 的 HintText 行为一致
    if (nameEdit_) {
        nameEdit_->setPlaceholderText(instanceName);
    }

    hasTacz_ = hasTaczContent();
    refreshTaczRow();
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

QWidget* ExportPage::createOption(const QString& objectName,
                                  const QString& title,
                                  const QString& description,
                                  bool defaultChecked,
                                  int indent,
                                  bool enabled) {
    auto *row = new QWidget();
    auto *rowLayout = new QHBoxLayout(row);
    rowLayout->setContentsMargins(indent, 0, 0, 0);
    rowLayout->setSpacing(8);

    auto *box = new QCheckBox(title, row);
    if (!objectName.isEmpty()) {
        box->setObjectName(objectName);
    }
    box->setChecked(defaultChecked);
    box->setEnabled(enabled);
    rowLayout->addWidget(box);

    if (!description.isEmpty()) {
        auto *desc = new QLabel(description, row);
        desc->setObjectName("optionDescription");
        rowLayout->addWidget(desc);
    }

    rowLayout->addStretch();
    return row;
}

QLabel* ExportPage::createHint(const QString& text) {
    auto *label = new QLabel(text);
    label->setObjectName("exportHintWarn");
    label->setWordWrap(true);
    return label;
}

void ExportPage::bindSubOptions(QWidget* parentRow, const QList<QWidget*>& subRows) {
    if (!parentRow) return;

    // 一行里只有一个复选框，直接取出来即可
    auto *box = parentRow->findChild<QCheckBox*>();
    if (!box) return;

    auto apply = [box, subRows]() {
        const bool show = box->isChecked();
        for (QWidget* row : subRows) {
            if (row) row->setVisible(show);
        }
    };

    connect(box, &QCheckBox::toggled, this, [apply](bool) { apply(); });
    apply();   // 先同步一次，避免开局时父子状态不一致
}

// ---------------------------------------------------------------------------
// 界面
// ---------------------------------------------------------------------------

void ExportPage::setupUi() {
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->setSpacing(0);

    // ===== 滚动区（对应 PCL 的 MyScrollViewer）=====
    auto *scrollArea = new QScrollArea(this);
    scrollArea->setObjectName("scrollArea");
    scrollArea->setWidgetResizable(true);

    auto *content = new QWidget();
    content->setObjectName("scrollContent");
    auto *layout = new QVBoxLayout(content);
    layout->setContentsMargins(25, 20, 25, 20);
    layout->setSpacing(15);

    // ---- Java 提示条：PCL 仅在 Java 设置异常时显示，此处先建好并隐藏 ----
    auto *hintJava = createHint(QString());
    hintJava->hide();
    layout->addWidget(hintJava);

    // ---- 卡片一：整合包名称 / 整合包版本 ----
    auto *cardBasic = new QWidget(content);
    cardBasic->setObjectName("settingCard");
    auto *basicLayout = new QGridLayout(cardBasic);
    basicLayout->setContentsMargins(20, 12, 20, 12);
    basicLayout->setHorizontalSpacing(20);

    nameEdit_ = new QLineEdit(cardBasic);
    auto *versionEdit = new QLineEdit(cardBasic);
    versionEdit->setPlaceholderText("1.0.0");

    basicLayout->addWidget(new QLabel("整合包名称", cardBasic), 0, 0);
    basicLayout->addWidget(nameEdit_, 0, 1);
    basicLayout->addWidget(new QLabel("整合包版本", cardBasic), 0, 2);
    basicLayout->addWidget(versionEdit, 0, 3);
    basicLayout->setColumnStretch(1, 10);
    basicLayout->setColumnStretch(3, 3);
    layout->addWidget(cardBasic);

    // ---- 卡片二：导出内容列表 ----
    auto *cardOptions = new QWidget(content);
    cardOptions->setObjectName("settingCard");
    auto *optionsLayout = new QVBoxLayout(cardOptions);
    optionsLayout->setContentsMargins(20, 12, 20, 12);
    optionsLayout->setSpacing(6);

    auto *optionsTitle = new QLabel("导出内容列表", cardOptions);
    optionsTitle->setObjectName("cardTitle");
    optionsLayout->addWidget(optionsTitle);

    // 游戏本体：PCL 里固定勾选且不可取消，故其子项不需要跟随显隐
    optionsLayout->addWidget(createOption("checkOptionsBasic", "游戏本体", "", true, 0, false));
    optionsLayout->addWidget(createOption(QString(), "游戏本体设置", "键位、音量、视频设置等", true, kSubIndent));
    optionsLayout->addWidget(createOption(QString(), "游戏本体个人信息", "命令历史、已保存的快捷栏", false, kSubIndent));

    // Mod 及其子项
    auto *rowMod         = createOption("checkOptionsMod", "Mod", "模组", true, 0);
    auto *rowDisabledMod = createOption(QString(), "已禁用的 Mod", QString(), false, kSubIndent);
    auto *rowImportant   = createOption(QString(), "整合包重要数据", "脚本文件、内置资源包、数据包等", true, kSubIndent);
    auto *rowModSettings = createOption(QString(), "Mod 设置", QString(), true, kSubIndent);
    taczRow_             = createOption("checkOptionsTacz", "TaCZ 枪包", QString(), true, kSubIndent);

    optionsLayout->addWidget(rowMod);
    optionsLayout->addWidget(rowDisabledMod);
    optionsLayout->addWidget(rowImportant);
    optionsLayout->addWidget(rowModSettings);
    optionsLayout->addWidget(taczRow_);

    bindSubOptions(rowMod, { rowDisabledMod, rowImportant, rowModSettings });

    // TaCZ 还要额外看实例里有没有枪包，所以单独接一层判定，不并进上面的绑定
    boxMod_ = rowMod->findChild<QCheckBox*>();
    if (boxMod_) {
        connect(boxMod_, &QCheckBox::toggled, this, [this](bool) { refreshTaczRow(); });
    }
    refreshTaczRow();

    // 资源包及其子项容器
    auto *rowResourcePacks = createOption("checkOptionsResourcePacks", "资源包", "纹理包/材质包", true, 0);
    auto *panResourcePacks = new QWidget(cardOptions);
    panResourcePacks->setObjectName("panOptionsResourcePacks");
    auto *panResourcePacksLayout = new QVBoxLayout(panResourcePacks);
    panResourcePacksLayout->setContentsMargins(kSubIndent, 0, 0, 0);
    panResourcePacksLayout->setSpacing(6);

    optionsLayout->addWidget(rowResourcePacks);
    optionsLayout->addWidget(panResourcePacks);   // 子项接入功能后按目录内容生成，当前为空

    bindSubOptions(rowResourcePacks, { panResourcePacks });

    // 光影包及其子项
    auto *rowShaderPacks    = createOption("checkOptionsShaderPacks", "光影包", QString(), true, 0);
    auto *rowShaderSettings = createOption(QString(), "光影包设置", "已选光影包的自定义设置", true, kSubIndent);
    auto *panShaderPacks    = new QWidget(cardOptions);
    panShaderPacks->setObjectName("panOptionsShaderPacks");
    auto *panShaderPacksLayout = new QVBoxLayout(panShaderPacks);
    panShaderPacksLayout->setContentsMargins(kSubIndent, 0, 0, 0);
    panShaderPacksLayout->setSpacing(6);

    optionsLayout->addWidget(rowShaderPacks);
    optionsLayout->addWidget(rowShaderSettings);
    optionsLayout->addWidget(panShaderPacks);     // 同上，当前为空

    bindSubOptions(rowShaderPacks, { rowShaderSettings, panShaderPacks });

    optionsLayout->addWidget(createOption(QString(), "截图", QString(), false, 0));
    optionsLayout->addWidget(createOption(QString(), "导出的结构", "schematics 文件夹", false, 0));

    // 单人游戏存档及其子项容器
    auto *rowSaves = createOption("checkOptionsSaves", "单人游戏存档", "世界/地图", false, 0);
    auto *panSaves = new QWidget(cardOptions);
    panSaves->setObjectName("panOptionsSaves");
    auto *panSavesLayout = new QVBoxLayout(panSaves);
    panSavesLayout->setContentsMargins(kSubIndent, 0, 0, 0);
    panSavesLayout->setSpacing(6);

    optionsLayout->addWidget(rowSaves);
    optionsLayout->addWidget(panSaves);           // 同上，当前为空

    bindSubOptions(rowSaves, { panSaves });

    optionsLayout->addWidget(createOption(QString(), "协议", "Licence 文件", true, 0));
    optionsLayout->addWidget(createOption(QString(), "多人游戏服务器列表", QString(), false, 0));
    optionsLayout->addWidget(createOption("checkOptionsJava", "版本文件夹中的 Java", QString(), true, 0));

    layout->addWidget(cardOptions);
    layout->addStretch();

    scrollArea->setWidget(content);
    rootLayout->addWidget(scrollArea, 1);

    // ===== 底部：开始导出（居中）=====
    auto *bottomLayout = new QHBoxLayout();
    bottomLayout->setContentsMargins(25, 0, 25, 15);

    auto *btnExport = new NFButton("开始导出", this);
    btnExport->setStyleType(NFButton::StyleType::Primary);
    btnExport->setFixedSize(160, 38);

    bottomLayout->addStretch();
    bottomLayout->addWidget(btnExport);
    bottomLayout->addStretch();
    rootLayout->addLayout(bottomLayout);

    // 功能接入点：此刻只把信号发出去，不写任何打包逻辑
    connect(btnExport, &NFButton::clicked, this, [this]() {
        emit exportRequested();
    });
}

void ExportPage::setupStyle() {
    // 卡片、输入框、复选框的样式由父页 InstanceSettingsPage 的样式表统一提供，
    // 这里只补本页独有的提示条与说明文字
    this->setStyleSheet(NFTheme::styleSheet(R"(
        QLabel#exportHintWarn {
            background-color: @tipBg;
            border: 1px solid @tipBorder;
            border-radius: 4px;
            color: @industry;
            font-size: 12px;
            padding: 8px;
        }
        QLabel#optionDescription { color: @textSecondary; font-size: 12px; }
    )"));
}