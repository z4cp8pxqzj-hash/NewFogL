#pragma once

#include <QWidget>
#include <QListWidget>
#include <QStackedWidget>
#include <QLabel>

class NFButton;

/**
 * InstanceSettingsPage.h - 实例设置页面
 *
 * 文档依据：PCL2 实例设置页面布局
 *
 * @author NewFogL
 * @since 1.0.0
 */
class InstanceSettingsPage : public QWidget {
    Q_OBJECT

public:
    explicit InstanceSettingsPage(QWidget *parent = nullptr);

    /**
     * 设置当前正在编辑的实例名
     *
     * @param instanceName 实例名
     */
    void setInstanceName(const QString& instanceName);

signals:
    void goBack();

    /**
     * 实例名修改完成时发射此信号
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

    QListWidget *navList_;
    QStackedWidget *pageStack_;
    
    QString currentInstanceName_ = "未选择实例";
    QLabel *nameLabel_; // 概览卡片顶部的名字，用于实时刷新
};