#pragma once

#include <QWidget>
#include <QLabel>
#include <QPushButton>
#include <QListWidget>
#include <QComboBox>

class NFSwitch; // 前置声明自绘开关

/**
 * Sidebar.h - 启动器左侧边栏
 *
 * 文档依据：11 UI设计文档 四、左栏
 *
 * 职责：
 *   · 展示正版/离线登录切换开关（带居中胶囊背景）
 *   · 提供实例选择、版本设置与启动按钮
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFSwitch; 

/**
 * Sidebar.h - 启动器左侧边栏
 */
class Sidebar : public QWidget {
    Q_OBJECT

public:
    explicit Sidebar(QWidget *parent = nullptr);

    /**
     * 设置当前实例名并更新 UI 显示
     *
     * @param instanceName 实例名
     */
    void setCurrentInstance(const QString& instanceName);

signals:
    void launchRequested(const QString& instanceName);
    void openInstanceSelect();
    void openInstanceSettings(const QString& instanceName); // 新增：打开设置信号

private:
    void setupUi();
    void setupStyle();
    void updateButtonTexts();

    QLabel *userNameLabel_;       
    NFSwitch *switchLogin_;       
    QLabel *labelOffline_;        
    QLabel *labelOnline_;         
    
    QComboBox *comboInstances_;
    QPushButton *btnLaunch_;
    QPushButton *btnSetVer_; // 提升为成员变量
    
    QString currentInstanceName_; // 记录当前实例名
};