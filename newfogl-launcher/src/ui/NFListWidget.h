#pragma once

#include <QListWidget>
#include <QPainter>
#include <QStyledItemDelegate>
#include <QScrollBar>
#include <QMouseEvent>
#include <QLatin1String>

class NFListDelegate;

/**
 * NFListWidget.h - 纯自绘列表及列表项
 *
 * 文档依据：UI 高度自定义规范
 *
 * 职责：
 *   · 彻底抛弃 QSS，使用 QStyledItemDelegate 纯手绘列表项
 *   · 手绘极简风格的滚动条
 *   · 解决原生控件导致的重绘崩溃
 *
 * 说明：
 *   · 列表项设了 kRoleSubText 后会变成两行：主文字在上，灰色小字在下，行高自动增高
 *   · 不设置该角色的列表项保持原来的单行样式
 *   · 设了 kRoleWarn 的列表项整行标红并在左侧画红杠，用于"待下载"这类需要用户处理的行
 *   · 设了 kRoleDisabled 的列表项主文字加删除线、图标右下角挂灰色"禁用"角标
 *   · 调用 setRowActionsEnabled(true) 后，鼠标悬停某行时行右侧浮出一排
 *     操作按钮（打开 / 启用|禁用|下载 / 删除），用 actionButtonAt() 做命中检测；
 *     动作标识见 kAction* 常量。默认关闭，避免其它列表页面误出按钮
 *
 * @author NewFogL
 * @since 1.0.0
 */
class NFListWidget : public QListWidget {
    Q_OBJECT

public:
    /**
     * 列表项第二行（灰色小字）所用的数据角色
     *
     * 用法：item->setData(NFListWidget::kRoleSubText, "完整路径");
     */
    static constexpr int kRoleSubText = Qt::UserRole + 10;

    /**
     * 列表项警示态所用的数据角色
     *
     * 用法：item->setData(NFListWidget::kRoleWarn, true);
     * 期望效果：整行文字变红并在左侧画一条红杠
     */
    static constexpr int kRoleWarn = Qt::UserRole + 11;

    /**
     * 列表项禁用态所用的数据角色
     *
     * 用法：item->setData(NFListWidget::kRoleDisabled, true);
     * 期望效果：主文字加删除线、图标右下角挂灰色"禁用"角标
     */
    static constexpr int kRoleDisabled = Qt::UserRole + 12;

    // ======================== 行内悬停操作按钮 ========================
    // 动作标识，actionButtonAt() 命中时返回其中之一
    static const QLatin1String kActionOpen;      // 打开所在文件夹
    static const QLatin1String kActionEnable;    // 启用
    static const QLatin1String kActionDisable;   // 禁用
    static const QLatin1String kActionDelete;    // 删除
    static const QLatin1String kActionDownload;  // 打开下载页（占位项行内「下载」按钮）

    explicit NFListWidget(QWidget *parent = nullptr);

    /**
     * 开关：是否在该列表启用行内悬停操作按钮
     *
     * 默认关闭。绘制代理是控件级共享的，不开关的话所有用 NFListWidget
     * 的页面（如版本选择页）悬停时都会冒出一排无关按钮。
     *
     * @param on true 时绘制并响应行内按钮
     */
    void setRowActionsEnabled(bool on);

    /**
     * 行内悬停操作按钮是否已启用
     *
     * @return 启用状态
     */
    bool rowActionsEnabled() const;

    /**
     * 判断视口坐标是否落在某行的悬停操作按钮上
     *
     * 仅在行内按钮启用时生效；与绘制共用同一份几何计算，
     * 保证"看到的"和"点得到的"是同一个按钮。
     *
     * @param viewportPos 相对列表 viewport 的坐标
     * @return 命中按钮的动作标识；未命中或功能未启用返回空串
     */
    QString actionButtonAt(const QPoint& viewportPos) const;

protected:
    void enterEvent(QEnterEvent *event) override;
    void leaveEvent(QEvent *event) override;

private:
    bool        rowActionsEnabled_ = false; // 行内按钮开关，默认关
    NFListDelegate *delegate_      = nullptr;
};
