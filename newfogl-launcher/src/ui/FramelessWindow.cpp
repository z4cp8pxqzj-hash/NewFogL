#include "FramelessWindow.h"
#include <QMouseEvent>

FramelessWindow::FramelessWindow(QWidget *parent)
    : QWidget(parent), dragging_(false) {
    
    // 1. 去掉系统边框
    setWindowFlags(Qt::FramelessWindowHint | Qt::WindowMinMaxButtonsHint);
    
    // 2. 允许背景透明（为了画圆角）
    setAttribute(Qt::WA_TranslucentBackground);
}

void FramelessWindow::mousePressEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        dragging_ = true;
        dragPosition_ = event->globalPos() - frameGeometry().topLeft();
        event->accept();
    }
}

void FramelessWindow::mouseMoveEvent(QMouseEvent *event) {
    if (dragging_ && (event->buttons() & Qt::LeftButton)) {
        move(event->globalPos() - dragPosition_);
        event->accept();
    }
}

void FramelessWindow::mouseReleaseEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        dragging_ = false;
        event->accept();
    }
}