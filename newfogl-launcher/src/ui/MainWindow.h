#pragma once

#include "FramelessWindow.h"
#include <QLabel>
#include <QPushButton>

class MainWindow : public FramelessWindow {
    Q_OBJECT

public:
    explicit MainWindow(QWidget *parent = nullptr);

private:
    void setupUi();
    void setupStyle();

    QWidget *mainContainer_;
    QWidget *titleBar_;
    QWidget *contentArea_;

    QPushButton *btnClose_;
    QPushButton *btnMax_;
    QPushButton *btnMin_;
};