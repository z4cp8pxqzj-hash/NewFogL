#pragma once

#include <QWidget>
#include <QString>
#include <QPoint>
#include <QList>

class NFListWidget;
class NFButton;
class NFSwitch;
class QLabel;
class QLineEdit;
class QTimer;
class QMimeData;
class QListWidgetItem;
class QDragEnterEvent;
class QDragMoveEvent;
class QDragLeaveEvent;
class QDropEvent;

/**
 * ModManagePage.h - 实例 Mod 管理页面
 *
 * 职责：
 *   · 用 QDir 扫描当前实例的 mods 目录，列出 jar 及其禁用态（.jar.disabled）
 *   · 用 ModJarReader 读出 modid、显示名与图标，列表按显示名与图标呈现
 *   · 提供搜索过滤、刷新、打开 mods 文件夹
 *   · 选中某个 Mod 后在详情区显示图标、文件名、体积与元数据，并提供启用开关与删除
 *   · 接受从资源管理器拖入的 jar，自动复制到当前实例的 mods 目录
 *   · 长按左键进入多选模式，启用与删除可批量作用于全部选中项
 *
 * 不负责：
 *   · 元数据解析细节（由 ModJarReader 负责）
 *   · 静态预检与红线拦截
 *   · 联网下载 Mod
 *
 * 依赖：
 *   · ModJarReader - 读取 modid、显示名与图标字节
 *   · PathResolver - 推导实例 mods 目录
 *   · FileUtil - 目录创建
 *   · NFListWidget / NFButton / NFSwitch / NFDialog - 自绘控件
 *
 * 被依赖：
 *   · InstanceSettingsPage - 作为"Mod 管理"子页面嵌入
 *
 * 说明：
 *   · 启用与禁用通过重命名实现：xxx.jar 与 xxx.jar.disabled 互相改名
 *   · 元数据缺失时优雅回退：显示名退回文件名
 *   · 拖入重名时不覆盖，改为追加 (2)、(3) 之类的序号
 *   · 长按判定放在本页的事件过滤器里，不改动共用的 NFListWidget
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

protected:
    /**
     * 拖动进入时判断是否为可导入的 jar，是则显示导入提示层
     *
     * @param event 拖拽事件
     */
    void dragEnterEvent(QDragEnterEvent *event) override;

    /**
     * 拖动移动中持续保持接受状态
     *
     * @param event 拖拽事件
     */
    void dragMoveEvent(QDragMoveEvent *event) override;

    /**
     * 拖动离开时收起提示层
     *
     * @param event 拖拽事件
     */
    void dragLeaveEvent(QDragLeaveEvent *event) override;

    /**
     * 松开鼠标时把 jar 复制到当前实例的 mods 目录
     *
     * @param event 拖拽事件
     */
    void dropEvent(QDropEvent *event) override;

    /**
     * 尺寸变化时让提示层铺满整页
     *
     * @param event 尺寸事件
     */
    void resizeEvent(QResizeEvent *event) override;

    /**
     * 监听列表 viewport 的鼠标事件，实现长按进入多选与单击切换选中
     *
     * @param watched 被监听对象
     * @param event   事件
     * @return 事件已被消费返回 true
     */
    bool eventFilter(QObject *watched, QEvent *event) override;

private:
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
     *
     * 每个 jar 都会读取一次元数据以取得显示名与图标
     */
    void reloadMods();

    /**
     * 按关键字过滤列表项（仅控制显隐，不重新扫描磁盘）
     *
     * @param keyword 关键字，为空则全部显示
     */
    void applyFilter(const QString& keyword);

    /**
     * 根据当前选中项刷新详情区
     *
     * 多选 2 项以上时改为显示选中数量与合计体积
     */
    void refreshDetail();

    /**
     * 刷新顶部计数文字
     */
    void updateCountLabel();

    /**
     * 进入多选模式
     */
    void enterMultiSelect();

    /**
     * 退出多选模式并清空选中
     */
    void exitMultiSelect();

    /**
     * 取出当前操作的目标项
     *
     * 多选模式取全部选中项，单选模式取当前项，均排除被搜索隐藏的项
     *
     * @return 目标项列表
     */
    QList<QListWidgetItem*> targetItems() const;

    /**
     * 推导当前实例的 mods 目录
     *
     * @return mods 目录路径；未选择实例时返回空字符串
     */
    QString modsDirPath() const;

    QLineEdit    *searchEdit_;
    NFListWidget *modList_;
    QLabel       *countLabel_;
    NFButton     *btnExitMulti_; // 仅多选模式可见

    QLabel   *detailIcon_;
    QLabel   *detailName_;
    QLabel   *detailMeta_;
    QLabel   *detailDesc_;
    QWidget  *actionBar_;   // 操作行容器，固定高度以稳定卡片高度
    QLabel   *enableLabel_; // 「启用」文字，与开关一同显隐
    NFSwitch *enableSwitch_;
    NFButton *btnOpenPage_; // 「打开下载页」，仅待下载占位项可见
    NFButton *btnDelete_;

    QLabel *dragOverlay_; // 拖拽悬停时的整页提示层，平时隐藏

    // 长按判定
    QTimer          *longPressTimer_;
    QListWidgetItem *pressItem_ = nullptr;
    QPoint           pressPos_;
    bool             multiSelectMode_ = false;

    QString instanceName_;
    bool    loading_ = false; // 程序化填充与回填期间置真，避免误触发启用逻辑
};