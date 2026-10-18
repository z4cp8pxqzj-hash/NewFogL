#pragma once

#include <QWidget>
#include <QString>

class QLabel;
class QPushButton;
class QComboBox;
class NFSwitch;

/**
 * Sidebar.h - 启动器左侧边栏
 *
 * 职责：
 *   · 声明左侧边栏的控件、对外信号与实例选中接口
 *
 * 不负责：
 *   · 任何界面构建与样式绘制（全部在 Sidebar.cpp 中实现）
 *
 * 依赖：
 *   · QtWidgets - QWidget 基类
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
     * 供标题栏「设置」按钮判断该进哪个实例的设置页
     *
     * @return 实例名；未选择时为空
     */
    QString currentInstance() const { return currentInstanceName_; }

signals:
    void launchRequested(const QString& instanceName);      // 请求启动某个实例
    void openInstanceSelect();                              // 请求打开发起实例选择页
    void openInstanceSettings(const QString& instanceName); // 请求打开实例设置页

private:
    void setupUi();
    void setupStyle();
    void updateButtonTexts();

    QString currentInstanceName_;   // 当前选中实例名

    QLabel*      labelOnline_    = nullptr;  // "正版"标签
    QLabel*      labelOffline_   = nullptr;  // "离线"标签
    NFSwitch*    switchLogin_    = nullptr;  // 登录方式开关

    QLabel*      userNameLabel_  = nullptr;  // 玩家名显示
    QComboBox*   comboInstances_ = nullptr;  // 实例下拉框（当前隐藏）
    QPushButton* btnLaunch_      = nullptr;  // 启动按钮
    QPushButton* btnSetVer_      = nullptr;  // 实例设置按钮
};