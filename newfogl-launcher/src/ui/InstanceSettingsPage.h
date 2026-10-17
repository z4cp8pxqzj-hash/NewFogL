#pragma once

#include <QWidget>
#include <QListWidget>
#include <QStackedWidget>
#include <QLabel>
#include <QComboBox>
#include <QSlider>
#include <QRadioButton>

class NFButton;

/**
 * InstanceSettingsPage.h - 实例设置页面
 *
 * 文档依据：UI设计文档 三 页面3
 *
 * 职责：
 *   · 左侧 220px 导航栏 + 右侧 QStackedWidget 四个子页面
 *   · 概览页：版本名修改、快捷方式、高级管理
 *   · 设置页：Java 选择、内存分配（含自动/全局/自定义）、服务器、JVM 参数
 *   · 通过 QSettings 按实例名持久化用户配置
 *
 * 不负责：
 *   · Mod 管理页面具体实现（当前为占位）
 *   · 导出整合包流程（当前为占位）
 *
 * 依赖：
 *   · NFButton / NFDialog - 纯自绘按钮与弹窗
 *   · InstanceManager - 重命名/删除实例
 *   · PathResolver - 路径推导
 *   · QSettings - 配置持久化
 *
 * 被依赖：
 *   · MainWindow - 主窗口 QStackedWidget 页面之一
 *
 * @author NewFogL
 * @since 1.0.0
 */
class InstanceSettingsPage : public QWidget {
    Q_OBJECT

public:
    explicit InstanceSettingsPage(QWidget *parent = nullptr);

    /**
     * 设置当前正在编辑的实例名，并恢复该实例上次的配置
     *
     * @param instanceName 实例名
     */
    void setInstanceName(const QString& instanceName);

signals:
    void goBack();

    /**
     * 实例名修改完成时发射
     *
     * @param oldName 旧实例名
     * @param newName 新实例名
     */
    void instanceNameChanged(const QString& oldName, const QString& newName);

private:
    void setupUi();
    void setupStyle();

    QWidget* createOverviewPage();
    QWidget* createSettingsPage();
    QWidget* createPlaceholderPage(const QString& title);

    /**
     * 从 QSettings 恢复当前实例的上次配置
     */
    void loadSettings();

    /**
     * 把当前控件的值写入 QSettings
     */
    void saveSettings();

    /**
     * 刷新内存条和滑块范围的显示
     */
    void refreshBars();

    QListWidget *navList_;
    QStackedWidget *pageStack_;
    
    QString currentInstanceName_ = "未选择实例";
    QLabel *nameLabel_;

    // 设置页控件指针（用于 loadSettings / saveSettings 读写）
    QComboBox    *javaCombo_    = nullptr;
    QSlider      *allocSlider_  = nullptr;
    QRadioButton *rbGlobal_     = nullptr;
    QRadioButton *rbAuto_       = nullptr;
    QRadioButton *rbCustom_     = nullptr;

    // 内存条
    class SystemBar *sysBar_   = nullptr;
    class AllocBar   *allocBar_ = nullptr;
};