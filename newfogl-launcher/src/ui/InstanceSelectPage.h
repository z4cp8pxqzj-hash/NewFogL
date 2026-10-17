#pragma once

#include <QWidget>
#include <QLabel>
#include <QPushButton>
#include <QScrollArea>

/**
 * InstanceSelectPage.h - 版本选择页面
 *
 * 文档依据：11 UI设计文档 四、左栏（实例选择）
 *
 * 职责：
 *   · 占用整个窗口作为独立页面存在
 *   · 顶部包含返回按钮和页面标题
 *   · 展示真实的 .minecraft 路径及其下的实例列表
 *
 * @author NewFogL
 * @since 1.0.0
 */
class InstanceSelectPage : public QWidget {
    Q_OBJECT

public:
    explicit InstanceSelectPage(QWidget *parent = nullptr);

signals:
    /**
     * 请求返回主页面
     */
    void goBack();

private:
    void setupUi();
    void setupStyle();
    
    QWidget* createFolderGroup(const QString& folderName, 
                               const QString& folderPath, 
                               const QStringList& instances);

    QScrollArea *scrollArea_;
};