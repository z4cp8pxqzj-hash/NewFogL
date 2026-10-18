#include <QApplication>
#include <QtPlugin>
#include "ui/MainWindow.h"
#include <iostream>

// 静态 Qt 下插件不会自动注册，必须显式导入：
// 平台插件决定窗口能不能起来，样式插件决定 Widgets 用不用原生 Windows 外观
Q_IMPORT_PLUGIN(QWindowsIntegrationPlugin)
Q_IMPORT_PLUGIN(QModernWindowsStylePlugin)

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