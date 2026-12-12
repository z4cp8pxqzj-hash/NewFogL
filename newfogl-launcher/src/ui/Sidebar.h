#pragma once

#include <QWidget>
#include <QString>
#include <string>

class QLabel;
class QPushButton;
class NFButton;

/**
 * Sidebar.h - 启动器左侧边栏
 *
 * 职责：
 *   · 正版登录入口（未登录显示“未登录”，点击打开登录窗口）
 *   · 已登录时再次点击，确认后退出并销毁本地凭证
 *   · 展示玩家头像与玩家名
 *   · 底部提供启动、实例选择、实例设置三个入口
 *   · 提供启动按钮的锁定接口，供启动条款页控制
 *
 * 不负责：
 *   · 登录流程本身（由 ui/LoginDialog 负责）
 *   · 头像的下载与裁剪（由 auth/AvatarLoader 负责）
 *
 * 依赖：
 *   · QtWidgets / NFButton / NFDialog
 *   · Config / PathResolver - 读取与清除账号
 *   · AvatarLoader - 生成与清理头像缓存
 *
 * 被依赖：
 *   · MainWindow - 作为主窗口的左侧栏
 *
 * @author NewFogL
 * @since 1.0.0
 */
class Sidebar : public QWidget {
    Q_OBJECT

public:
    explicit Sidebar(QWidget *parent = nullptr);

    /**
     * 设置当前选中的实例名，同步下拉框与按钮文字
     *
     * @param instanceName 实例名；传空表示回到"未选择"状态
     */
    void setCurrentInstance(const QString& instanceName);

    /**
     * 读取当前选中的实例名
     *
     * @return 实例名；未选择时为空
     */
    QString currentInstance() const { return currentInstanceName_; }

    /**
     * 解锁或锁定启动按钮
     *
     * 未同意启动条款时锁定，按钮会提示需要先阅读声明
     *
     * @param enabled true 表示允许启动
     */
    void setLaunchEnabled(bool enabled);

    /**
     * 切换启动中状态
     *
     * 启动期间锁死启动按钮，避免重复拉起进程
     *
     * @param launching true 表示正在启动
     */
    void setLaunching(bool launching);

    /**
     * 设置当前实例是否正在运行
     *
     * 实例在后台运行期间锁死启动按钮，杜绝重复启动第二个实例。
     * 由 MainWindow 周期性探测（fs/InstanceRunLock）后调用。
     *
     * @param running true 表示当前实例正在运行
     */
    void setInstanceRunning(bool running);

    /**
     * 重新读取全局配置，刷新登录徽标、玩家名与头像
     *
     * 登录成功或退出登录后由 Sidebar 自身或 MainWindow 调用
     */
    void refreshLoginState();

signals:
    void launchRequested(const QString& instanceName);      // 请求启动某个实例
    void openInstanceSelect();                              // 请求打开发起实例选择页
    void openInstanceSettings(const QString& instanceName); // 请求打开实例设置页
    void loginRequested();                                  // 请求打开登录窗口

private:
    void setupUi();
    void setupStyle();
    void updateButtonTexts();

    /**
     * 在后台线程生成并加载头像
     *
     * @param uuid    玩家 UUID
     * @param skinUrl 皮肤纹理地址
     */
    void loadAvatarAsync(const std::string& uuid, const std::string& skinUrl);

    QString currentInstanceName_;   // 当前选中实例名
    bool    launchAllowed_ = true;  // 是否允许启动（条款未同意时锁定）
    bool    launching_ = false;     // 是否有启动流程正在进行
    bool    instanceRunning_ = false; // 当前实例是否正在后台运行（按实例锁）

    NFButton*    btnLogin_       = nullptr;  // "正版登录"/"未登录" 入口
    QLabel*      userNameLabel_  = nullptr;  // 玩家名显示
    QLabel*      avatarLabel_    = nullptr;  // 64x64 头像容器
    QLabel*      faceLabel_      = nullptr;  // 脸层 48x48
    QLabel*      hairLabel_      = nullptr;  // 头发层 56x56
    QPushButton* btnLaunch_      = nullptr;  // 启动按钮
    QPushButton* btnSetVer_      = nullptr;  // 实例设置按钮
};