package com.newfogl.loader.launcher;

/**
 * StateReporter - [STATE] 行输出
 *
 * 文档依据：02 号接口文档 4.4 / 4.5 节
 *
 * 职责：
 *   · 按 "[STATE] <阶段> [<结果>]" 格式输出状态行
 *   · 立即 flush，保证启动器能实时收到
 *
 * 不负责：
 *   · 阶段推进逻辑（由 LoaderPipeline 负责）
 *   · 普通日志输出（由 NewFogLogger 负责）
 *
 * 说明：
 *   · 只走 stdout，不写日志文件；启动器按行首 "[STATE]" 识别
 */
public final class StateReporter {

    private StateReporter() {
    }

    /**
     * 输出一条状态行
     *
     * @param state 阶段名，如 SCAN_START
     * @param param 结果或参数，可为空
     */
    public static void state(String state, String param) {
        StringBuilder line = new StringBuilder("[STATE] ").append(state);
        if (param != null && !param.isEmpty()) {
            line.append(' ').append(param);
        }
        System.out.println(line);
        System.out.flush();
    }
}