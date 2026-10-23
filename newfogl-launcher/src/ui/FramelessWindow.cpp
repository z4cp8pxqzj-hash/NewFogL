#include "FramelessWindow.h"

#include <QMouseEvent>

#include <windows.h>
#include <windowsx.h>

/**
 * FramelessWindow.cpp - 无边框窗口基础行为实现
 *
 * 说明：
 *   · WM_NCHITTEST 是唯一可靠的缩放入口：无边框窗口没有系统绘制的边框，
 *     只能主动告诉系统"这一块属于左边框/右下角"，系统才会接管缩放
 *   · 最大化状态下不参与边缘命中，否则最大化窗口仍能拖出缩放边框
 *
 * @author NewFogL
 * @since 1.0.0
 */
FramelessWindow::FramelessWindow(QWidget *parent)
    : QWidget(parent), dragging_(false) {

    // 1. 去掉系统边框
    setWindowFlags(Qt::FramelessWindowHint | Qt::WindowMinMaxButtonsHint);

    // 2. 允许背景透明（为了画圆角）
    setAttribute(Qt::WA_TranslucentBackground);
}

void FramelessWindow::mousePressEvent(QMouseEvent *event) {
    if (event->button() != Qt::LeftButton) {
        QWidget::mousePressEvent(event);
        return;
    }

    const QPoint pos = event->position().toPoint();

    // 最大化时只有按住标题栏才恢复并转为拖拽，避免点页面内容把窗口恢复
    if (isMaximized()) {
        if (pos.y() > kTitleBarHeight) {
            event->ignore();
            return;
        }

        const QPoint global = event->globalPosition().toPoint();
        showNormal();
        move(global.x() - width() / 2, global.y() - kTitleBarHeight / 2);
        dragOffset_ = QPoint(width() / 2, kTitleBarHeight / 2);
        dragging_ = true;
        event->accept();
        return;
    }

    dragOffset_ = event->globalPosition().toPoint() - frameGeometry().topLeft();
    dragging_ = true;
    event->accept();
}

void FramelessWindow::mouseMoveEvent(QMouseEvent *event) {
    if (dragging_ && (event->buttons() & Qt::LeftButton)) {
        move(event->globalPosition().toPoint() - dragOffset_);
        event->accept();
        return;
    }
    QWidget::mouseMoveEvent(event);
}

void FramelessWindow::mouseReleaseEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton && dragging_) {
        dragging_ = false;
        event->accept();
        return;
    }
    QWidget::mouseReleaseEvent(event);
}

void FramelessWindow::mouseDoubleClickEvent(QMouseEvent *event) {
    // 只认标题栏区域的左键双击，页面内部双击不改变窗口状态
    if (event->button() == Qt::LeftButton
        && event->position().toPoint().y() <= kTitleBarHeight) {
        if (isMaximized()) showNormal();
        else showMaximized();
        event->accept();
        return;
    }
    QWidget::mouseDoubleClickEvent(event);
}

bool FramelessWindow::nativeEvent(const QByteArray &eventType, void *message, qintptr *result) {
    // 只有 Windows 原生消息才需要处理，其它平台原样交回基类
    if (eventType != "windows_generic_MSG" || !result) {
        return QWidget::nativeEvent(eventType, message, result);
    }

    MSG *msg = static_cast<MSG *>(message);
    if (msg->message != WM_NCHITTEST) {
        return QWidget::nativeEvent(eventType, message, result);
    }

    // 最大化 / 全屏时交给系统，避免出现"最大化还能拖边"的怪状态
    if (isMaximized() || isFullScreen()) {
        return QWidget::nativeEvent(eventType, message, result);
    }

    const int x = GET_X_LPARAM(msg->lParam);
    const int y = GET_Y_LPARAM(msg->lParam);
    const QRect frame = frameGeometry();

    const bool onLeft   = x >= frame.left() && x < frame.left() + kResizeBorder;
    const bool onRight  = x <= frame.right() && x > frame.right() - kResizeBorder;
    const bool onTop    = y >= frame.top() && y < frame.top() + kResizeBorder;
    const bool onBottom = y <= frame.bottom() && y > frame.bottom() - kResizeBorder;

    if (onTop && onLeft)      { *result = HTTOPLEFT;     return true; }
    if (onTop && onRight)     { *result = HTTOPRIGHT;    return true; }
    if (onBottom && onLeft)   { *result = HTBOTTOMLEFT;  return true; }
    if (onBottom && onRight)  { *result = HTBOTTOMRIGHT; return true; }
    if (onLeft)               { *result = HTLEFT;        return true; }
    if (onRight)              { *result = HTRIGHT;       return true; }
    if (onTop)                { *result = HTTOP;         return true; }
    if (onBottom)             { *result = HTBOTTOM;      return true; }

    return QWidget::nativeEvent(eventType, message, result);
}