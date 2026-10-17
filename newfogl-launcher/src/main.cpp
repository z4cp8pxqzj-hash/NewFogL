#include <QApplication>
#include "ui/MainWindow.h"

int main(int argc, char *argv[]) {
    QApplication app(argc, argv);

    // 设置全局字体抗锯齿
    QFont font = app.font();
    font.setFamily("Microsoft YaHei");
    app.setFont(font);

    MainWindow window;
    window.show();

    return app.exec();
}