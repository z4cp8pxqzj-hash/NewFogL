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

    /**
     * 输出进度行
     *
     * 文档依据：02 号接口文档 4.4 节（状态行协议扩展）
     *
     * @param stage   阶段描述，例如 SCAN / PRETRANSFORM
     * @param current 当前进度，从 1 开始
     * @param total   总数；小于等于 0 表示未知
     */
    public static void progress(String stage, int current, int total) {
        int safeTotal = Math.max(total, 0);
        int safeCurrent = Math.max(current, 0);
        System.out.println("[STATE] PROGRESS " + stage + ' '
                + safeCurrent + '/' + safeTotal);
        System.out.flush();
    }

    /**
     * 输出预计剩余时间
     *
     * 文档依据：02 号接口文档 4.4 节（状态行协议扩展）
     *
     * @param seconds 预计剩余秒数
     */
    public static void estimate(int seconds) {
        System.out.println("[STATE] ESTIMATE " + Math.max(seconds, 0));
        System.out.flush();
    }
}