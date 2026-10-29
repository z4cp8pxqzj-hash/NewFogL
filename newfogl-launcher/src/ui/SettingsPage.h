#pragma once

#include <QWidget>
#include <QCheckBox>
#include <QComboBox>
#include <QLabel>
#include <QRadioButton>
#include <QSlider>

class NFButton;
class QLineEdit;

/**
 * SettingsPage.h - 全局设置页面
 *
 * 职责：
 *   · 顶部返回栏 + 可滚动的设置卡片区
 *   · 全局启动选项：启动器可见性、进程优先级、窗口大小、实验性功能
 *   · 内存分配：自动配置 / 自定义滑块 / 启动前内存优化，并展示系统内存条
 *   · Java 运行环境：加载器 JRE 21、游戏 JRE 17、游戏 Java 路径、默认版本
 *   · 高级选项：内存管理、JVM 与显卡相关的三个开关
 *   · 自带运行环境：启动时自动校验补全开关 + 手动校验并补全按钮
 *   · 背景图片：自适应方式、不透明度、模糊、叠加彩色背景与三个操作按钮
 *   · 辅助功能：游戏语言自动设置为中文
 *   · 打开时从 NewFogL-config.json 读取全部全局设置，改动后写回
 *
 * 不负责：
 *   · 背景图片的加载、绘制与缓存（后续阶段实现）
 *
 * 依赖：
 *   · NFButton / NFTheme - 自绘按钮与全局配色
 *   · Config / PathResolver - 全局设置持久化
 *   · DisclaimerDialog - 勾选实验性功能前展示条款
 *   · windows.h - 读取系统物理内存（仅用于内存条展示）
 *
 * 被依赖：
 *   · MainWindow - 顶部「设置」导航打开本页
 *
 * @author NewFogL
 * @since 1.0.0
 */
class SettingsPage : public QWidget {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父控件指针
     */
    explicit SettingsPage(QWidget *parent = nullptr);

signals:
    /**
     * 点击顶部返回按钮时发射，由 MainWindow 切回启动界面
     */
    void goBack();

    /**
     * 背景相关设置发生变化时发射
     *
     * MainWindow 收到后立即重读背景配置，改动不必重启启动器才生效
     */
    void backgroundSettingsChanged();

private:
    /**
     * 搭建顶部返回栏与设置卡片
     */
    void setupUi();

    /**
     * 加载本页通用的 QSS
     */
    void setupStyle();

    /**
     * 从全局配置读取各项设置并回填到控件
     */
    void loadGlobalSettings();

    /**
     * 把控件当前值写回全局配置
     */
    void saveGlobalSettings();

    QWidget* createLaunchOptionsCard();
    QWidget* createMemoryCard();
    QWidget* createJavaCard();
    QWidget* createAdvancedCard();
    QWidget* createRuntimeCard();
    QWidget* createBackgroundCard();
    QWidget* createAccessibilityCard();

    /**
     * 读取系统内存并把已用 / 分配两条内存条刷新到界面
     */
    void refreshMemoryBars();

    /**
     * 打开背景图片所在文件夹（功能留空）
     */
    void openBackgroundFolder();

    /**
     * 重新扫描背景图片（功能留空）
     */
    void refreshBackgroundImages();

    /**
     * 清空背景图片（功能留空）
     */
    void clearBackgroundImages();

    // ---- 全局启动选项 ----
    QComboBox *visibilityCombo_ = nullptr;
    QComboBox *priorityCombo_   = nullptr;
    QComboBox *windowSizeCombo_ = nullptr;

    QCheckBox *chkExperimental_ = nullptr;   // 实验性功能：勾选前展示条款
    QWidget   *experimentalBox_ = nullptr;   // 实验性功能折叠内容
    // ---- 内存分配 ----
    QRadioButton *rbAuto_               = nullptr;
    QRadioButton *rbCustom_             = nullptr;
    QSlider      *memSlider_            = nullptr;
    QCheckBox    *chkOptimizeBeforeRun_ = nullptr;
    class MemBar *systemBar_            = nullptr;
    class MemBar *gameBar_              = nullptr;
    QLabel       *systemValueLabel_     = nullptr;
    QLabel       *gameValueLabel_       = nullptr;

    // ---- Java 运行环境 ----
    QLineEdit *jre21PathEdit_    = nullptr;   // 加载器 JRE 21
    QLineEdit *jre17PathEdit_    = nullptr;   // 游戏 JRE 17
    QLineEdit *gameJavaPathEdit_ = nullptr;   // 游戏 Java 自定义路径
    QComboBox *defaultJavaCombo_ = nullptr;   // 新建实例默认 Java

    // ---- 高级选项 ----
    QComboBox *memManagerCombo_         = nullptr;
    QCheckBox *chkDisableLaunchWrapper_ = nullptr;
    QCheckBox *chkDisableUnsafeAgent_   = nullptr;
    QCheckBox *chkHighPerformanceGpu_   = nullptr;
    QSlider   *threadSlider_            = nullptr;   // 下载线程上限
    QLabel    *threadValueLabel_        = nullptr;   // 当前线程数显示

    // ---- 自带运行环境 ----
    QCheckBox *chkAutoRepairEnv_ = nullptr;   // 启动时自动校验并补全
    class NFButton *btnRepairEnv_ = nullptr;  // 立即校验并补全
    QLabel    *envStatusLabel_   = nullptr;   // 手动校验结果
    bool       envRepairing_     = false;     // 防止重复点击

    // ---- 背景图片 ----
    QComboBox *fitCombo_        = nullptr;
    QSlider   *opacitySlider_   = nullptr;
    QSlider   *blurSlider_      = nullptr;
    QCheckBox *chkColorOverlay_ = nullptr;
    QLabel    *bgTitle_         = nullptr;   // 背景图片数量标题

    // ---- 辅助功能 ----
    QCheckBox *chkAutoChinese_ = nullptr;

    bool loading_ = false;   // 正在回填配置，此期间禁止回写
};