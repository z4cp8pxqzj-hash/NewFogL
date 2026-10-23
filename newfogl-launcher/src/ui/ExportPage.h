#pragma once

#include <QWidget>
#include <QString>

#include "pack/PackExporter.h"

class QLabel;
class QLineEdit;
class QCheckBox;
class NFButton;

/**
 * ExportPage.h - 实例设置页内的「导出」页
 *
 * 职责：
 *   · 参照 PCL「导出整合包」页摆放界面，并按本项目需要做过删减：
 *     整合包名称与版本、导出内容列表、可折叠的高级选项、底部开始导出
 *   · 子项显隐跟随父项勾选状态（与 PCL 的 Visibility 绑定一致）
 *   · 只做界面；点击「开始导出」仅发出 exportRequested()，不执行任何打包动作
 *
 * 不负责：
 *   · 整合包打包与文件写入（将来接在 exportRequested 信号上）
 *   · 资源包 / 存档 / 光影包下的动态子项（当前留空容器）
 *   · 卡片与输入框的底色描边（沿用父页 InstanceSettingsPage 的样式表）
 *
 * 依赖：
 *   · NFButton - 纯自绘按钮
 *   · NFTheme - 提示条与说明文字取色
 *   · PathResolver - 判定 TaCZ 枪包目录是否存在
 *
 * 被依赖：
 *   · InstanceSettingsPage - 作为导航第 4 项「导出」的子页面
 *
 * 文档依据：PCL 源码 Pages/PageInstance/PageInstanceExport.xaml
 *
 * @author NewFogL
 * @since 1.0.0
 */
class ExportPage : public QWidget {
    Q_OBJECT

public:
    explicit ExportPage(QWidget *parent = nullptr);

    /**
     * 设置当前实例名
     *
     * 用作「整合包名称」输入框的占位提示，并据此判定 TaCZ 枪包选项是否该出现
     *
     * @param instanceName 实例名
     */
    void setInstanceName(const QString& instanceName);

    /**
     * 按当前界面勾选生成导出选项
     *
     * 用户在页面上勾了什么，打包就按什么来，不再使用默认值
     *
     * @param instanceName 实例名，用于名称与版本为空时的兜底
     * @return 可直接交给 PackExporter 的选项
     */
    NewFogL::ExportOptions buildOptions(const QString& instanceName) const;

signals:
    /**
     * 「开始导出」被点击时发射
     *
     * 特意不带参数：将来接功能时由接收方读本页控件取值，
     * 避免此刻就定下一套可能对不上的参数结构
     */
    void exportRequested();

private:
    void setupUi();
    void setupStyle();

    /**
     * 造一行导出内容选项
     *
     * @param objectName     控件名（留空表示不需要，供将来按名查找）
     * @param title          复选框标题
     * @param description    灰色说明文字（留空则不显示）
     * @param defaultChecked 是否默认勾选
     * @param indent         左缩进像素（沿用 PCL 的 0 与 26 两级）
     * @param enabled        是否可点
     * @return 该行的容器控件
     */
    QWidget* createOption(const QString& objectName,
                          const QString& title,
                          const QString& description,
                          bool defaultChecked,
                          int indent,
                          bool enabled = true);

    /**
     * 造一条提示条
     *
     * @param text 提示文字
     * @return 提示条控件（黄底橙字）
     */
    QLabel* createHint(const QString& text);

    /**
     * 把一组子项的显隐绑到父项的勾选状态上
     *
     * 对应 PCL 里子项容器上的 Visibility 绑定：父项没勾则子项整片收起
     *
     * @param parentRow 父项所在行（内部自动取该行的复选框）
     * @param subRows   跟随显隐的子项行
     */
    void bindSubOptions(QWidget* parentRow, const QList<QWidget*>& subRows);

    /**
     * 刷新 TaCZ 枪包一行的显隐
     *
     * 该行需要同时满足：父项「Mod」已勾选，且实例里确实有枪包内容
     */
    void refreshTaczRow();

    /**
     * 判定实例工作目录里是否存在 TaCZ 枪包内容
     *
     * @return 存在返回 true
     */
    bool hasTaczContent() const;

    QString instanceName_;              // 当前实例名

    QLineEdit* nameEdit_    = nullptr;  // 整合包名称输入框
    QLineEdit* versionEdit_ = nullptr;  // 整合包版本输入框
    QWidget*   taczRow_     = nullptr;  // TaCZ 枪包所在行，按需显隐
    QCheckBox* boxMod_      = nullptr;  // 父项「Mod」的复选框，用于给 TaCZ 加一层判定

    // 导出选项复选框，buildOptions 直接读取这些状态
    QCheckBox* boxBasicSettings_ = nullptr;  // 游戏本体设置 → includeOptions
    QCheckBox* boxPersonal_      = nullptr;  // 本体个人信息 → includeSkins
    QCheckBox* boxDisabledMod_   = nullptr;  // 已禁用的 Mod
    QCheckBox* boxImportant_     = nullptr;  // 整合包重要数据
    QCheckBox* boxModSettings_   = nullptr;  // Mod 设置
    QCheckBox* boxTacz_          = nullptr;  // TaCZ 枪包
    QCheckBox* boxResourcePacks_ = nullptr;  // 资源包
    QCheckBox* boxShaderPacks_   = nullptr;  // 光影包
    QCheckBox* boxShaderSettings_= nullptr;  // 光影包设置
    QCheckBox* boxScreenshots_   = nullptr;  // 截图
    QCheckBox* boxSchematics_    = nullptr;  // 导出的结构
    QCheckBox* boxSaves_         = nullptr;  // 单人游戏存档
    QCheckBox* boxJava_          = nullptr;  // 版本文件夹中的 Java

    bool hasTacz_ = false;              // 实例里是否真的有枪包内容
};
