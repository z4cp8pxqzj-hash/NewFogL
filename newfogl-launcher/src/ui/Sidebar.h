#pragma once

#include <QWidget>
#include <QString>

class QLabel;
class QPushButton;
class QComboBox;
class NFButton;

/**
 * Sidebar.h - 启动器左侧边栏
 *
 * 职责：
 *   · 正版登录入口（未登录显示“未登录”，点击打开登录窗口）
 *   · 展示当前玩家名
 *   · 底部提供启动、实例选择、实例设置三个入口
 *   · 提供启动按钮的锁定接口，供启动条款页控制
 *
 * 不负责：
 *   · 登录流程本身（由 ui/LoginDialog 负责）
 *
 * 依赖：
 *   · QtWidgets / NFButton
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
     * 重新读取全局配置，刷新登录徽标与玩家名
     *
     * 登录成功后由 MainWindow 调用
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

    QString currentInstanceName_;   // 当前选中实例名
    bool    launchAllowed_ = true;  // 是否允许启动（条款未同意时锁定）

    NFButton*    btnLogin_       = nullptr;  // "正版登录"/"未登录" 入口
    QLabel*      userNameLabel_  = nullptr;  // 玩家名显示
    QComboBox*   comboInstances_ = nullptr;  // 实例下拉框（当前隐藏）
    QPushButton* btnLaunch_      = nullptr;  // 启动按钮
    QPushButton* btnSetVer_      = nullptr;  // 实例设置按钮
};