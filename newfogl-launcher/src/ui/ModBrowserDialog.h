#pragma once

#include <QDialog>
#include <QString>
#include <QVector>

#include <vector>

#include "mod/AddonTypes.h"

class QLineEdit;
class QLabel;
class NFButton;
class NFListWidget;
class QListWidgetItem;

/**
 * ModBrowserDialog.h - Mod 在线下载对话框
 *
 * 文档依据：04 号文档（启动器开发文档）13 节
 *
 * 职责：
 *   · 按当前实例的游戏版本与加载器搜索 Modrinth
 *   · 点选项目后列出可用版本，选中版本后下载主文件到实例 mods 目录
 *   · 网络请求放在后台线程，结果回主线程刷新界面
 *
 * 不负责：
 *   · 具体 API 调用与 JSON 解析（由 AddonService 负责）
 *   · 下载落盘与校验（由 AddonService + FileDownloader 负责）
 *   · 装进实例后的启用/禁用（由 ModManagePage 负责）
 *
 * 依赖：
 *   · AddonService
 *   · NFListWidget / NFButton
 *   · instance/InstanceManager（读取实例加载器）
 *   · core/PathResolver（读取实例 mods 目录）
 *
 * 被依赖：
 *   · ModManagePage - 工具栏「浏览下载」按钮
 *
 * 说明：
 *   · Modrinth 无需 API key，本对话框不涉及任何密钥
 *   · 下载前按 Modrinth 提供的 SHA-1 校验，失败会删除半成品
 *
 * @author NewFogL
 * @since 1.0.0
 */
class ModBrowserDialog : public QDialog {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param instanceName 当前实例名
     * @param parent       父窗口
     */
    explicit ModBrowserDialog(const QString& instanceName, QWidget* parent = nullptr);

signals:
    /**
     * 有 Mod 下载完成
     *
     * ModManagePage 连接后重新扫描 mods 目录
     */
    void modDownloaded();

private:
    /**
     * 初始化界面
     */
    void setupUi();

    /**
     * 应用本对话框的 QSS
     */
    void setupStyle();

    /**
     * 发起搜索
     */
    void startSearch();

    /**
     * 搜索结束后填充结果列表
     *
     * @param results 搜索结果
     */
    void applyResults(const NewFogL::Addons::Results& results);

    /**
     * 加载某个项目的版本列表
     *
     * @param projectId 项目 id
     * @param title     项目标题，仅用于状态提示
     */
    void loadVersions(const QString& projectId, const QString& title);

    /**
     * 版本列表加载完成
     *
     * @param versions 版本列表
     */
    void applyVersions(const NewFogL::Addons::Versions& versions);

    /**
     * 下载当前选中版本
     */
    void downloadSelected();

    /**
     * 设置状态文字
     *
     * @param text 文字
     * @param warn 是否用警示色
     */
    void setStatus(const QString& text, bool warn = false);

    // ======================== 控件 ========================
    QLineEdit    *searchEdit_   = nullptr;
    NFButton     *btnSearch_    = nullptr;
    NFButton     *btnDownload_  = nullptr;
    NFButton     *btnClose_     = nullptr;
    NFListWidget *resultList_   = nullptr;
    NFListWidget *versionList_  = nullptr;
    QLabel       *statusLabel_  = nullptr;

    // ======================== 数据 ========================
    QString instanceName_;
    QString gameVersion_;
    QString loader_;
    QString currentProjectId_;
    QString currentTitle_;

    std::vector<NewFogL::Addons::Hit>     hits_;
    std::vector<NewFogL::Addons::Version> versions_;

    /** 是否有后台请求正在进行，避免重复点击并发请求 */
    bool busy_ = false;

    /** 请求代次：切换来源或重新搜索后，旧回调的结果要丢弃 */
    int requestSerial_ = 0;
};
