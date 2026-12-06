#pragma once

#include <QWidget>
#include <QString>
#include <QPoint>
#include <QList>

class NFListWidget;
class NFButton;
class QLabel;
class QLineEdit;
class QListWidgetItem;
class QVBoxLayout;
class QDragEnterEvent;
class QDragMoveEvent;
class QDragLeaveEvent;
class QDropEvent;

/**
 * ModManagePage.h - 实例 Mod 管理页面
 *
 * 职责：
 *   · 扫描当前实例的 mods 目录，列出 jar（含 .jar.disabled 禁用态）与待下载占位项
 *   · 列表行两行呈现：显示名 + "modid · 版本 · 加载器 · 体积"；
 *     禁用行主文字加删除线并挂图标角标
 *   · 搜索过滤 + 状态过滤标签（全部 / 启用 / 禁用 / 待下载，带计数）
 *   · 加载器分类子页：所有 Mod / Forge Mod / Fabric Mod / NeoForge Mod，
 *     与搜索、状态过滤叠加
 *   · 点选即切换选中（PCL 式），Ctrl / Shift 加选与范围选，
 *     按住左键跨行滑动批量选
 *   · 选中非空时列表底部浮出操作条：启用 / 禁用 / 删除 / 取消选择
 *   · 每行悬停右侧浮出操作按钮：打开 / 启用|禁用|下载 / 删除
 *   · 接受拖入 jar 与「从文件安装」导入，重名自动追加序号
 *
 * 不负责：
 *   · 元数据解析细节（由 ModJarReader 负责）
 *   · 静态预检与红线拦截
 *   · 联网下载 Mod
 *
 * 依赖：
 *   · ModJarReader / PendingMod / PathResolver / FileUtil
 *   · NFListWidget / NFButton / NFDialog
 *
 * 被依赖：
 *   · InstanceSettingsPage - 作为"Mod 管理"子页面嵌入
 *
 * 说明：
 *   · 启用与禁用通过重命名实现：xxx.jar 与 xxx.jar.disabled 互相改名
 *   · 删除前弹 NFDialog 二次确认：本项目删除是永久删除，
 *     比 PCL 的"默认进回收站"策略更保守
 *   · 过滤标签与搜索可叠加；没有对应项的标签自动收起
 *
 * @author NewFogL
 * @since 1.0.0
 */
class ModManagePage : public QWidget {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param parent 父窗口指针
     */
    explicit ModManagePage(QWidget *parent = nullptr);

    /**
     * 切换到指定实例并重新扫描其 mods 目录
     *
     * @param instanceName 实例名
     */
    void setInstanceName(const QString& instanceName);

    /**
     * 重新扫描 mods 目录
     *
     * 供外层在下载页返回、或别处新增文件后调用
     */
    void reloadFromDisk();

signals:
    /**
     * 请求打开在线下载页
     *
     * 下载页在 InstanceSettingsPage 的页面栈里，本页不自己建窗口，
     * 只把请求抛给外层，由外层切换页面
     */
    void browseRequested();

public:

protected:
    void dragEnterEvent(QDragEnterEvent *event) override;
    void dragMoveEvent(QDragMoveEvent *event) override;
    void dragLeaveEvent(QDragLeaveEvent *event) override;
    void dropEvent(QDropEvent *event) override;
    void resizeEvent(QResizeEvent *event) override;

    /**
     * 监听列表 viewport 的鼠标事件：
     * 点选切换、空白清空、悬停操作按钮命中、按住左键跨行滑动批量选
     *
     * @param watched 被监听对象
     * @param event   事件
     * @return 事件已被消费返回 true
     */
    bool eventFilter(QObject *watched, QEvent *event) override;

private:
    // 加载器分类子页（与搜索、状态过滤叠加）
    enum class Category { All, Forge, Fabric, NeoForge };

    // 状态过滤（与搜索、分类可叠加）
    enum class Filter { All, Enabled, Disabled, Pending };

    /**
     * 初始化界面布局
     */
    void setupUi();

    /**
     * 加载本页通用 QSS
     */
    void setupStyle();

    /**
     * 扫描当前实例的 mods 目录并重建列表
     */
    void reloadMods();

    // ======================== 过滤与搜索 ========================

    /**
     * 按当前搜索词与过滤标签刷新列表显隐
     */
    void applyFilter();

    /**
     * 判断某项是否命中搜索词（显示名与 modid 都参与匹配）
     */
    bool matchesSearch(const QListWidgetItem* item, const QString& key) const;

    /**
     * 判断某项是否属于当前加载器分类
     */
    bool matchesCategory(const QListWidgetItem* item) const;

    /**
     * 判断某项是否符合当前过滤标签
     */
    bool matchesFilter(const QListWidgetItem* item) const;

    /**
     * 切换加载器分类子页，并清空上一页的选择
     */
    void switchCategory(Category category);

    /**
     * 刷新四个分类标签的计数文字与选中样式
     */
    void updateCategoryChips();

    /**
     * 刷新四个过滤标签的计数文字与显隐，并处理空状态提示
     */
    void updateFilterChips();

    /**
     * 设置标签文字并按文字宽度收紧按钮宽度
     */
    void setChip(NFButton* chip, const QString& text);

    // ======================== 选中与浮动操作条 ========================

    /**
     * 按当前选中状态刷新浮动操作条（显隐、按钮可用性）
     */
    void refreshSelectionUi();

    /**
     * 把浮动操作条定位到页面底部居中
     */
    void positionSelectBar();

    /**
     * 把空状态提示定位到列表中央区域
     */
    void positionEmptyLabel();

    /**
     * 全选或清空当前可见项
     */
    void selectAllVisible(bool on);

    /**
     * "全选"按钮的 toggle 语义：已全部选中则清空，否则全选
     */
    void toggleSelectAll();

    /**
     * 取出当前操作的目标项
     *
     * 取全部选中项并排除被搜索过滤隐藏的项；
     * 没有任何选中时退回当前项，保证单行流程照旧可用
     */
    QList<QListWidgetItem*> targetItems() const;

    // ======================== 操作 ========================

    /**
     * 批量启用 / 禁用（重命名实现），失败时弹提示
     */
    void applyEnable(const QList<QListWidgetItem*>& items, bool on);

    /**
     * 批量删除：先弹二次确认，再逐个删除
     */
    void doDelete(const QList<QListWidgetItem*>& items);

    /**
     * 打开待下载占位项的下载页
     */
    void openPendingUrl(const QListWidgetItem* item);

    /**
     * 在资源管理器中定位并选中某项的文件
     */
    void openLocation(const QListWidgetItem* item);

    /**
     * 处理行内悬停按钮点击
     */
    void handleRowAction(const QString& action, QListWidgetItem* item);

    // ======================== 导入 ========================

    /**
     * 把一组源文件复制进当前实例的 mods 目录
     *
     * 只收 jar，重名自动追加 (2)、(3) 之类的序号，真文件到位后清理同名占位项
     *
     * @param sources  源文件路径列表
     * @param imported 成功导入的文件名（输出）
     * @param skipped  非 jar 而跳过的文件名（输出）
     * @param failed   复制失败的文件名（输出）
     */
    void importJars(const QStringList& sources,
                    QStringList& imported,
                    QStringList& skipped,
                    QStringList& failed);

    /**
     * 导入结束后弹结果弹窗（三类都为空时不打扰）
     */
    void reportImport(const QStringList& imported,
                      const QStringList& skipped,
                      const QStringList& failed);

    /**
     * 推导当前实例的 mods 目录
     */
    QString modsDirPath() const;

    // ======================== 控件 ========================

    QLineEdit    *searchEdit_   = nullptr;
    NFButton     *btnOpenFolder_ = nullptr;
    NFButton     *btnInstall_   = nullptr;
    NFButton     *btnBrowse_    = nullptr;
    NFButton     *btnRefresh_   = nullptr;
    NFButton     *btnSelectAll_ = nullptr;

    NFButton     *catAll_      = nullptr;
    NFButton     *catForge_    = nullptr;
    NFButton     *catFabric_   = nullptr;
    NFButton     *catNeoForge_ = nullptr;

    NFButton     *chipAll_      = nullptr;
    NFButton     *chipEnabled_  = nullptr;
    NFButton     *chipDisabled_ = nullptr;
    NFButton     *chipPending_  = nullptr;

    NFListWidget *modList_      = nullptr;
    QLabel       *emptyLabel_   = nullptr;

    QWidget      *selectBar_    = nullptr;
    QLabel       *barLabel_     = nullptr;
    NFButton     *barEnable_    = nullptr;
    NFButton     *barDisable_   = nullptr;
    NFButton     *barDelete_    = nullptr;
    NFButton     *barClear_     = nullptr;

    QLabel       *dragOverlay_  = nullptr;

    // 页面主布局：底部边距随浮动操作条显隐调整
    QVBoxLayout *pageLayout_    = nullptr;

    // 按住左键跨行滑动批量选的状态
    bool   swipeActive_   = false;
    int    swipeAnchor_   = -1;   // 按下所在行
    int    swipeLast_     = -1;   // 最近一次滑动经过的行
    bool   swipeTarget_   = false; // 滑动要批量设置的目标选中态
    QPoint swipePressPos_;         // 按下时的视口坐标，超过容差才算滑动
    int    lastClickRow_  = -1;   // 最近一次普通单击的行，Shift 范围选的起点

    Filter  activeFilter_ = Filter::All;
    Category activeCategory_ = Category::All;
    QString instanceName_;
};
