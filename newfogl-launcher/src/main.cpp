#include <QApplication>
#include "ui/MainWindow.h"
#include <iostream>
int main(int argc, char *argv[]) {
        std::cout << "=== 正在加载设置页面！当前源文件路径: " << __FILE__ << " ===" << std::endl;
    QApplication app(argc, argv);

    // 设置全局字体抗锯齿
    QFont font = app.font();
    font.setFamily("Microsoft YaHei");
    app.setFont(font);

    MainWindow window;
    window.show();

    return app.exec();
}