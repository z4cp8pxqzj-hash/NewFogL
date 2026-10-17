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
 * @author NewFogL
 * @since 1.0.0
 */
class NFListWidget : public QListWidget {
    Q_OBJECT

public:
    explicit NFListWidget(QWidget *parent = nullptr);

protected:
    void enterEvent(QEnterEvent *event) override;
    void leaveEvent(QEvent *event) override;
};