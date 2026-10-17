#pragma once

#include <QWidget>
#include <QListWidget>
#include <QSplitter>
#include <QPropertyAnimation>

class NFButton;
class NFListWidget;

/**
 * VersionSelectPage.h - 版本选择页面
 *
 * 文档依据：PCL2 版本选择页面布局、UI 高度自定义规范
 *
 * 职责：
 *   · 左侧展示真实的 .minecraft 目录列表
 *   · 右侧自动扫描并展示选中目录下 versions 文件夹内的真实游戏版本
 *   · 支持直接打开当前选中的文件夹目录
 *
 * @author NewFogL
 * @since 1.0.0
 */
class VersionSelectPage : public QWidget {
    Q_OBJECT

public:
    explicit VersionSelectPage(QWidget *parent = nullptr);
    void reload();

signals:
    void goBack();
    void instanceSelected(const QString& instanceName);

private:
    void setupUi();
    void setupStyle();
    void loadInstancesFromFolder(const QString& folderPath);

    QSplitter *splitter_;
    NFListWidget *folderList_;
    NFListWidget *instanceList_;
    
    NFButton *btnAddFolder_;
    NFButton *btnImport_;
    NFButton *btnOpenFolder_; // 新增：打开文件夹按钮
    NFButton *btnNewInstance_;
    NFButton *btnDeleteInstance_; 
    
    QString currentFolderPath_; // 记录当前正在查看的文件夹路径
};