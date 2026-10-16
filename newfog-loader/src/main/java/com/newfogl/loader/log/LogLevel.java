package com.newfogl.loader.log;

/**
 * LogLevel - 日志级别
 *
 * 文档依据：03 号文档（mod加载器开发文档）13.1 节
 *
 * 职责：
 *   · 定义日志的五个级别
 *   · 每个级别带一个整数优先级，方便比较
 *
 * 级别说明：
 *   · DEBUG - 调试细节，默认开启
 *   · INFO  - 正常流程节点
 *   · WARN  - 可恢复的异常
 *   · ERROR - 红线拦截、崩溃
 *   · FATAL - 启动中止
 */
public enum LogLevel {

    DEBUG(0),
    INFO(1),
    WARN(2),
    ERROR(3),
    FATAL(4);

    private final int priority;

    LogLevel(int priority) {
        this.priority = priority;
    }

    public int getPriority() {
        return priority;
    }
}