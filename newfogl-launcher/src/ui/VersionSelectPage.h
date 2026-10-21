#pragma once

#include <QWidget>
#include <QListWidget>
#include <QSplitter>

class NFButton;
class NFListWidget;

/**
 * VersionSelectPage.h - 实例选择页（双栏布局）
 *
 * 职责：
 *   · 左栏展示游戏目录，右栏展示该目录下的实例
 *   · 新建实例前检查登录态，未登录时引导登录
 *
 * 依赖：
 *   · NFButton / NFListWidget / NFDialog / LoginDialog
 *
 * 被依赖：
 *   · MainWindow
 *
 * @author NewFogL
 * @since 1.0.0
 */
class VersionSelectPage : public QWidget {
    Q_OBJECT

public:
    explicit VersionSelectPage(QWidget *parent = nullptr);

    /**
     * 刷新当前目录的实例列表
     */
    void reload();

signals:
    void instanceSelected(const QString& instanceName);
    void goBack();

    /**
     * 登录成功或登录态变化时发射，供主窗口刷新侧边栏
     */
    void loginStateChanged();

private:
    void setupUi();
    void setupStyle();

    /**
     * 从指定目录加载实例列表
     *
     * @param folderPath versions 所在目录
     */
    void loadInstancesFromFolder(const QString& folderPath);

    NFListWidget *folderList_;
    NFListWidget *instanceList_;
    QSplitter    *splitter_;

    NFButton *btnOpenFolder_;
    NFButton *btnNewInstance_;
    NFButton *btnDeleteInstance_;
    NFButton *btnImport_;
    NFButton *btnAddFolder_;

    QString currentFolderPath_;
};