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
 *   · 新建成功后通知主窗口启动游戏文件下载
 *
 * 不负责：
 *   · 游戏文件下载本身（由 resource/GameDownloader 负责）
 *   · 下载进度展示（由 MainWindow 与 LogPanel 负责）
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

    /**
     * 新建实例完成后发射，请求主窗口下载游戏文件
     *
     * @param instanceName 新实例名
     */
    void gameDownloadRequested(const QString& instanceName);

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
    NFButton *btnRemoveDir_;
    NFButton *btnDeleteInstance_;
    NFButton *btnImport_;
    NFButton *btnAddFolder_;

    QString currentFolderPath_;
};