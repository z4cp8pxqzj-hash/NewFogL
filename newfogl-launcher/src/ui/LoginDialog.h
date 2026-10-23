#pragma once

#include <QDialog>
#include <QPointer>
#include <atomic>
#include <memory>

#include "auth/MicrosoftAuth.h"

class QLabel;
class NFButton;

/**
 * LoginDialog.h - 微软正版登录窗口
 *
 * 职责：
 *   · 申请设备码并展示给用户
 *   · 后台轮询令牌，完成 Xbox → XSTS → Minecraft 登录
 *   · 成功后把账号与加密令牌写入配置，并通知外部刷新登录状态
 *
 * 不负责：
 *   · 登录协议本身（由 auth/MicrosoftAuth 负责）
 *   · 登录态展示（由 Sidebar 负责）
 *
 * 依赖：
 *   · MicrosoftAuth / NFButton / NFTheme
 *
 * 被依赖：
 *   · MainWindow - 点击侧边栏登录入口时打开
 *
 * @author NewFogL
 * @since 1.0.0
 */
class LoginDialog : public QDialog {
    Q_OBJECT

public:
    explicit LoginDialog(QWidget* parent = nullptr);
    ~LoginDialog() override;

signals:
    /**
     * 登录成功时发射
     *
     * @param username 玩家名
     */
    void loginSucceeded(const QString& username);

protected:
    void paintEvent(QPaintEvent* event) override;
    void closeEvent(QCloseEvent* event) override;

private:
    void setupUi();

    /**
     * 申请设备码并开始轮询
     */
    void startDeviceFlow();

    /**
     * 在后台线程执行完整登录链
     */
    void startPolling();

    /**
     * 停止轮询线程
     */
    void stopPolling();

    /**
     * 更新状态文字
     *
     * @param text 状态描述
     */
    void setStatus(const QString& text);

    /**
     * 登录流程结束后的界面处理（GUI 线程）
     *
     * @param result 登录结果
     */
    void onLoginFinished(const NewFogL::LoginResult& result);

    NewFogL::DeviceCodeInfo code_;

    // 取消标志由 UI 与工作线程共享；线程不持有本对象指针
    std::shared_ptr<std::atomic<bool>> cancelled_;

    QLabel*    codeLabel_   = nullptr;
    QLabel*    statusLabel_ = nullptr;
    NFButton*  btnCopy_     = nullptr;
    NFButton*  btnOpen_     = nullptr;
    NFButton*  btnCancel_   = nullptr;
};