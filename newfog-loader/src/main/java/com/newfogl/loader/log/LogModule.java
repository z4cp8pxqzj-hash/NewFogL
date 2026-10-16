package com.newfogl.loader.log;

/**
 * LogModule - 日志模块名
 *
 * 文档依据：03 号文档（mod加载器开发文档）13.1 节
 *
 * 职责：
 *   · 定义日志输出的模块名
 *   · 用于控制台过滤（部分模块不输出到 stdout）
 *
 * 模块说明：
 *   · Scanner    - 扫描 mod 目录
 *   · PreFlight  - 静态预检
 *   · Resolver   - 依赖解析
 *   · Arbiter    - 仲裁决策
 *   · Deploy     - 部署与重命名
 *   · Launcher   - 启动脚本生成与游戏进程
 *   · Game       - 游戏进程输出
 */
public enum LogModule {

    Scanner("Scanner"),
    PreFlight("PreFlight"),
    Resolver("Resolver"),
    Arbiter("Arbiter"),
    Deploy("Deploy"),
    Launcher("Launcher"),
    Game("Game");

    private final String name;

    LogModule(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }
}