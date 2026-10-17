#pragma once

#include <QWidget>
#include <QLabel>
#include <QPushButton>
#include <QListWidget>
#include <QComboBox>

class NFSwitch; 

/**
 * Sidebar.h - 启动器左侧边栏
 *
 * 文档依据：11 UI设计文档 四、左栏
 *
 * @author NewFogL
 * @since 1.0.0
 */
class Sidebar : public QWidget {
    Q_OBJECT

public:
    explicit Sidebar(QWidget *parent = nullptr);

    /**
     * 设置当前实例名并更新 UI 显示
     *
     * @param instanceName 实例名，传入空字符串表示未选择
     */
    void setCurrentInstance(const QString& instanceName);

signals:
    void launchRequested(const QString& instanceName);
    void openInstanceSelect();
    void openInstanceSettings(const QString& instanceName);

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
    QPushButton *btnSetVer_;
    
    QString currentInstanceName_;
};