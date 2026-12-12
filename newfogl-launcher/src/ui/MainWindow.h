#pragma once

#include "FramelessWindow.h"
#include <QByteArray>
#include <QLabel>
#include <QPushButton>
#include <QStackedWidget>
#include <QPropertyAnimation>
#include <QGraphicsOpacityEffect>
#include <QPixmap>

// 前置声明
class Sidebar;
class LogPanel;
class VersionSelectPage;
class InstanceSettingsPage;
class SettingsPage;
class DisclaimerPanel;
class QTimer;

/**
 * MainWindow.h - 启动器主窗口
 *
 * 职责：
 *   · 组装自绘标题栏（启动器名 + 导航按钮 + 窗口按钮）与左右分栏布局
 *   · 通过 QStackedWidget 管理右侧内容区的页面切换
 *   · 启动时先展示条款页，同意后才切回日志并解锁启动
 *   · 未登录时点击启动会先弹登录窗口，登录成功后再继续
 *   · 新建实例后接管游戏文件下载并展示进度
 *   · 关闭时把窗口大小写回配置
 *   · 尺寸变化时重建圆角遮罩
 *   · 运行期间定时复查内存，低于阈值时提示用户
 *
 * 不负责：
 *   · 无边框拖动与缩放（由 FramelessWindow 负责）
 *   · 具体的页面内部排版（由各个 Page 负责）
 *   · 登录协议本身（由 auth/MicrosoftAuth 负责）
 *
 * 依赖：
 *   · FramelessWindow / Sidebar / LogPanel / VersionSelectPage / InstanceSettingsPage
 *   · SettingsPage / DisclaimerPanel / LoginDialog
 *   · LaunchFlow / GameDownloader / Config / PathResolver
 *   · MemoryGuard - 内存检查
 *
 * 被依赖：
 *   · main.cpp - 程序入口
 *
 * @author NewFogL
 * @since 1.0.0
 */
class MainWindow : public FramelessWindow {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父窗口指针
     */
    explicit MainWindow(QWidget *parent = nullptr);

protected:
    /**
     * 绘制窗口背景
     *
     * 无背景图时填页面底色；有背景图时按不透明度绘制
     *
     * @param event 绘制事件
     */
    void paintEvent(QPaintEvent *event) override;

    /**
     * 关闭前把窗口大小写回配置
     *
     * @param event 关闭事件
     */
    void closeEvent(QCloseEvent *event) override;

    /**
     * 窗口尺寸变化时重建圆角遮罩
     *
     * QSS 的圆角不会裁剪子控件，只能靠窗口遮罩实现四个角的圆弧
     *
     * @param event 尺寸变化事件
     */
    void resizeEvent(QResizeEvent *event) override;

    /**
     * 窗口状态变化（最大化/还原）时同步最大化按钮的图形
     *
     * @param event 状态变化事件
     */
    void changeEvent(QEvent *event) override;

private:
    /**
     * 初始化整体 UI 布局与信号连接
     */
    void setupUi();

    /**
     * 加载主窗口的通用 QSS
     */
    void setupStyle();

    /**
     * 处理从侧边栏发出的启动请求
     *
     * 未登录时先打开登录窗口，登录成功才继续拉起游戏
     *
     * 文档依据：启动器开发文档 13 节
     *
     * @param instanceName 要启动的实例名称
     */
    void handleLaunch(const QString& instanceName);

    /**
     * 展示重复版本选择窗口，并按玩家选择停用多余版本
     *
     * 文档依据：03 号文档 7.2 节、04 号文档 13.8 节
     *
     * @param instanceName 当前实例名
     * @param reportPath   加载器写出的 multi-version-report.json 路径
     *
     * 说明：
     *   · 读取失败时退回提示玩家手动处理
     *   · 玩家确认后只把未选中的 jar 改名为 .jar.disabled
     *   · 全部改名成功时提供"重新启动"按钮
     */
    void showMultiVersionDialog(const QString& instanceName,
                                const QString& reportPath);

    /**
     * 切换顶部导航按钮的选中态
     *
     * 供页面切换与“运行环境缺失”弹窗共用，避免两处逻辑漂移
     *
     * @param home true 高亮“启动”，false 高亮“设置”
     */
    void selectNav(bool home);

    /**
     * 新建实例后下载游戏文件
     *
     * 在后台线程调用 GameDownloader，进度同步到日志区状态条
     *
     * @param instanceName 目标实例名
     */
    void startGameDownload(const QString& instanceName);

    /**
     * 开始跟随后台进程日志
     *
     * 说明：
     *   · 启动流程已经交给 --daemon 进程，界面不再拿到输出回调
     *   · 这里从日志文件末尾开始读增量，保证界面还能看到启动进度
     */
    void startDaemonLogFollow();

    /**
     * 读取后台日志的新增内容并追加到日志页
     */
    void pollDaemonLog();

    /**
     * 返回当前"启动"分支的首页
     *
     * 条款未同意时是条款页，同意后是日志页
     *
     * @return 首页控件
     */
    QWidget* homePage() const;

    /**
     * 带动画效果的页面切换
     *
     * 参数对齐 PCL 的 MyPageRight 进入/退出动画
     *
     * @param targetWidget 要切换到的目标页面指针
     */
    void animatePageSwitch(QWidget* targetWidget);

    /**
     * 重新读取全局配置里的背景设置并重建缓存
     *
     * 全局设置页改动背景后立即生效，不必重启启动器
     */
    void reloadBackgroundSettings();

    /**
     * 按当前适应方式、模糊与尺寸生成背景缓存
     *
     * 缩放只在这里做一次，paintEvent 只负责贴图，避免每次重绘都缩放大图
     */
    void rebuildBackgroundCache();

    /**
     * 同步最大化按钮的图形与窗口状态
     */
    void updateWindowControls();

    /**
     * 运行期间定时复查内存
     *
     * 只在"从安全跌到不足"的那一刻提示一次，内存恢复后才允许再次提示
     */
    void checkMemoryRealtime();

    /**
     * 首次显示后再加载背景图
     *
     * 说明：
     *   · 背景图解码与两次平滑缩放会拖慢首帧，推到窗口显示之后执行
     *
     * @param event 显示事件
     */
    void showEvent(QShowEvent *event) override;

    QWidget *mainContainer_;   // 承载标题栏与内容区的圆角容器
    QWidget *titleBar_;        // 渐变标题栏
    QWidget *contentArea_;     // 侧边栏 + 右侧页面栈

    // 标题栏左侧的启动器名
    QLabel *launcherNameLabel_;

    QPushButton *btnHome_;      // 顶部导航：启动
    QPushButton *btnSettings_;  // 顶部导航：设置

    QPushButton *btnClose_;    // 关闭按钮
    QPushButton *btnMax_;      // 最大化/还原按钮
    QPushButton *btnMin_;      // 最小化按钮

    Sidebar *sidebar_;         // 左侧边栏

    // 右侧页面切换栈
    QStackedWidget *rightStack_;
    LogPanel *logPanel_;                          // 日志页
    VersionSelectPage *versionSelectPage_;        // 实例选择页
    InstanceSettingsPage *instanceSettingsPage_;  // 实例设置页
    SettingsPage *settingsPage_;                  // 全局设置页
    DisclaimerPanel *disclaimerPanel_;            // 启动条款页

    bool disclaimerAgreed_ = false;   // 本次运行是否已同意条款
    bool launching_ = false;          // 是否有启动或下载流程正在执行

    QTimer *daemonLogTimer_ = nullptr;    // 跟随后台进程日志的定时器
    qint64 daemonLogRead_ = 0;            // 已读到的字节位置
    QByteArray daemonLogRest_;            // 最后一行未读完的字节

    QPixmap backgroundPixmap_;        // 当前背景原图，空表示无背景
    QPixmap backgroundSource_;        // 按模糊参数处理后的背景图
    QPixmap backgroundCache_;         // 按窗口尺寸缩放后的背景图
    bool    backgroundCacheDirty_ = true;  // 尺寸或参数变化后需要重建缓存
    int     backgroundOpacity_ = 100; // 背景不透明度
    int     backgroundBlur_    = 0;   // 背景模糊强度（0~20）
    bool    backgroundOverlay_ = false; // 是否叠加彩色背景
    QString backgroundFitMode_;       // 背景适应方式
    bool    backgroundLoaded_ = false;    // 背景是否已加载，避免每次显示都重读

    QWidget *veil_ = nullptr;         // 当前正在播放的切页幕布，避免连续点击叠多层

    QTimer *memoryTimer_ = nullptr;   // 运行时内存复查定时器
    bool    memoryWarned_ = false;    // 是否已就低内存提醒过，避免反复弹窗
    QTimer *runCheckTimer_ = nullptr; // 实例运行检测定时器（按实例锁，防重复启动）
    bool    lastInstanceRunning_ = false; // 上次探测到的运行状态（驱动进度条切换）
};