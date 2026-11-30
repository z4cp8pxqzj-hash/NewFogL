#pragma once

#include <QWidget>
#include <QListWidget>
#include <QStackedWidget>
#include <QLabel>
#include <QComboBox>
#include <QSlider>
#include <QRadioButton>

class QLineEdit;
class QTextEdit;
class NFButton;
class ModManagePage;
class ModBrowserPage;
class ExportPage;

/**
 * InstanceSettingsPage.h - 实例设置页面
 *
 * 职责：
 *   · 左侧 220px 导航栏 + 右侧 QStackedWidget 四个子页面
 *   · 概览页：版本名修改、快捷方式、高级管理
 *   · 设置页：Java 选择、内存分配、JVM 参数、游戏参数
 *   · Mod 管理页与导出页各自独立成类，由本页挂进子页面栈
 *   · Java 主版本与自定义路径写入 instance.json，其余界面项用 QSettings
 *
 * 不负责：
 *   · Mod 管理页面的具体实现（由 ModManagePage 负责）
 *   · 导出页的界面与打包流程（界面由 ExportPage 负责，打包尚未实现）
 *
 * 依赖：
 *   · NFButton / NFDialog - 纯自绘按钮与弹窗
 *   · ModManagePage / ExportPage - 子页面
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

    /**
     * 请求补全当前实例的游戏文件
     *
     * 与新建实例后的下载共用一条流程，避免重复实现下载与进度展示
     *
     * @param instanceName 需要补全的实例名
     */
    void gameRepairRequested(const QString& instanceName);

    /**
     * 实例被彻底删除时发射
     *
     * 主窗口收到后清空侧边栏并刷新实例列表，避免已删除的实例继续显示
     *
     * @param instanceName 被删除的实例名
     */
    void instanceDeleted(const QString& instanceName);

private:
    void setupUi();
    void setupStyle();

    QWidget* createOverviewPage();
    QWidget* createSettingsPage();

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

    QListWidget    *navList_;
    QStackedWidget *pageStack_;
    ModManagePage  *modPage_    = nullptr;
    ModBrowserPage *browsePage_ = nullptr;
    ExportPage     *exportPage_ = nullptr;

    QString currentInstanceName_ = "未选择实例";
    QLabel *nameLabel_;

    // 设置页控件指针（用于 loadSettings / saveSettings 读写）
    QComboBox    *javaCombo_     = nullptr;
    QWidget      *javaPathRow_   = nullptr;   // 自定义 Java 路径行
    QLineEdit    *javaPathEdit_  = nullptr;
    QLabel       *javaWarnLabel_ = nullptr;   // Java 21 提示
    QSlider      *allocSlider_   = nullptr;
    QRadioButton *rbGlobal_     = nullptr;
    QRadioButton *rbAuto_       = nullptr;
    QRadioButton *rbCustom_     = nullptr;

    // 高级选项
    QTextEdit    *jvmArgsEdit_  = nullptr;   // Java 虚拟机参数
    QLineEdit    *gameArgsEdit_ = nullptr;   // 游戏参数

    // 内存条
    class SystemBar *sysBar_   = nullptr;
    class AllocBar   *allocBar_ = nullptr;

    bool loading_ = false;   // 正在恢复配置，此期间禁止回写
};