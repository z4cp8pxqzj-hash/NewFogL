#pragma once

#include <QListWidget>
#include <QPainter>
#include <QStyledItemDelegate>
#include <QScrollBar>
#include <QMouseEvent>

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

    explicit NFListWidget(QWidget *parent = nullptr);

protected:
    void enterEvent(QEnterEvent *event) override;
    void leaveEvent(QEvent *event) override;
};