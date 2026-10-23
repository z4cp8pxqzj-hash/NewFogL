package com.newfogl.loader.launcher;

import com.newfogl.loader.log.NewFogLogger;

/**
 * LoaderContext - 加载器上下文
 *
 * 文档依据：03 号文档 14.1 节
 *
 * 职责：
 *   · 在一次加载过程中传递命令行参数、路径集合与日志器
 *   · 让五个阶段类的方法签名保持简短
 *
 * 不负责：
 *   · 修改参数或路径（构造时已定）
 *   · 保存阶段中间结果（由各阶段返回）
 */
public final class LoaderContext {

    /** 解析后的命令行参数 */
    public final LaunchArguments arguments;
    /** 由参数推导出的全部路径 */
    public final LoaderPaths paths;
    /** 日志器（同时写文件与 stdout） */
    public final NewFogLogger logger;

    /**
     * 构造函数
     *
     * @param arguments 命令行参数
     * @param paths     路径集合
     * @param logger    日志器
     */
    public LoaderContext(LaunchArguments arguments, LoaderPaths paths, NewFogLogger logger) {
        this.arguments = arguments;
        this.paths = paths;
        this.logger = logger;
    }
}