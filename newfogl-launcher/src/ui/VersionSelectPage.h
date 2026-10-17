#pragma once

#include <QWidget>
#include <QListWidget>
#include <QSplitter>
#include <QPropertyAnimation>

class NFButton;
class NFListWidget;

/**
 * VersionSelectPage.h - 版本选择页面（全自绘）
 *
 * 文档依据：PCL2 版本选择页面布局、UI 高度自定义规范
 *
 * 职责：
 *   · 左侧 1/3 显示文件夹列表
 *   · 右侧 2/3 显示实例列表，顶部带新建和删除实例按钮
 *   · 选中实例时发出信号，供外部同步状态
 *
 * @author NewFogL
 * @since 1.0.0
 */
class VersionSelectPage : public QWidget {
    Q_OBJECT

public:
    explicit VersionSelectPage(QWidget *parent = nullptr);

signals:
    void goBack();
    
    /**
     * 当用户选中了某个实例时触发
     *
     * @param instanceName 选中的实例名
     */
    void instanceSelected(const QString& instanceName);

private:
    void setupUi();
    void setupStyle();

    QSplitter *splitter_;
    NFListWidget *folderList_;
    NFListWidget *instanceList_;
    
    NFButton *btnAddFolder_;
    NFButton *btnImport_;
    NFButton *btnNewInstance_;
    NFButton *btnDeleteInstance_; 
    
    QPropertyAnimation *bounceAnim_; 
};