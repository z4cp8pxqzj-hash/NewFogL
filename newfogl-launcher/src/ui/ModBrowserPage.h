#pragma once

#include <QWidget>
#include <QString>

#include <vector>

#include "mod/AddonTypes.h"

class QLabel;
class QLineEdit;
class NFButton;
class NFListWidget;

/**
 * ModBrowserPage.h - 在线下载页（实例设置内的自绘页面）
 *
 * 文档依据：04 号文档（启动器开发文档）13 节、UI 高度自定义规范
 *
 * 职责：
 *   · 以页面形式嵌在「实例设置 → 下载 Mod」里，不自建窗口
 *   · 背景与卡片由 paintEvent 自绘，控件样式取 NFTheme 色板
 *   · 按 1.20.1 搜索 Modrinth；共存模式下不按加载器过滤
 *   · 选中项目 → 列出可用版本 → 下载主文件到实例 mods 目录
 *   · 网络请求放后台线程，结果回主线程刷新
 *
 * 不负责：
 *   · API 调用与 JSON 解析（由 AddonService / ModrinthClient 负责）
 *   · 下载落盘与校验（由 AddonService + FileDownloader 负责）
 *   · 装进实例后的启用/禁用（由 ModManagePage 负责）
 *
 * 依赖：
 *   · AddonService、NFTheme、NFButton、NFListWidget
 *   · core/PathResolver（取实例 mods 目录）
 *
 * 被依赖：
 *   · InstanceSettingsPage - 放进自己的页面栈，接 browseRequested 切过来
 *
 * 说明：
 *   · 页面切换由外层负责：本页只发 backRequested，不自己 setCurrentIndex
 *   · 搜索结果列表用 NFListWidget 的双行样式（标题 + 副标题）
 *
 * @author NewFogL
 * @since 1.0.0
 */
class ModBrowserPage : public QWidget {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父控件
     */
    explicit ModBrowserPage(QWidget* parent = nullptr);

    /**
     * 切换实例
     *
     * 会清掉上一实例的结果并按新实例重新搜索
     *
     * @param instanceName 实例名
     */
    void setInstanceName(const QString& instanceName);

signals:
    /**
     * 用户点了返回，外层负责切回 Mod 管理页
     */
    void backRequested();

    /**
     * 有文件下载完成，外层负责让 ModManagePage 重新扫描
     */
    void modDownloaded();

protected:
    /**
     * 自绘页面底与内容卡片
     *
     * @param event 绘制事件
     */
    void paintEvent(QPaintEvent* event) override;

private:
    /**
     * 初始化界面
     */
    void setupUi();

    /**
     * 应用本页 QSS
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
    QLineEdit    *searchEdit_  = nullptr;
    NFButton     *btnSearch_   = nullptr;
    NFButton     *btnBack_     = nullptr;
    NFButton     *btnDownload_ = nullptr;
    NFListWidget *resultList_  = nullptr;
    NFListWidget *versionList_ = nullptr;
    QLabel       *statusLabel_ = nullptr;

    // ======================== 数据 ========================
    QString instanceName_;
    QString gameVersion_;
    QString currentProjectId_;
    QString currentTitle_;

    std::vector<NewFogL::Addons::Hit>     hits_;
    std::vector<NewFogL::Addons::Version> versions_;

    /** 是否有后台请求正在进行，避免重复点击并发请求 */
    bool busy_ = false;

    /** 请求代次：重新搜索后，旧回调的结果要丢弃 */
    int requestSerial_ = 0;
};
