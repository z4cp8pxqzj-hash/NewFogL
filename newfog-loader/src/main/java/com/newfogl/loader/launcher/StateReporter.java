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
     * M04-020 修复：param 内的换行 / 回车 / 制表符统一替换为字面转义，
     * 保证一行 [STATE] 永远只占一行——启动器按行解析，param 带换行
     * 会伪造出第二行假状态
     *
     * @param state 阶段名，如 SCAN_START
     * @param param 结果或参数，可为空
     */
    public static void state(String state, String param) {
        StringBuilder line = new StringBuilder("[STATE] ").append(state);
        if (param != null && !param.isEmpty()) {
            line.append(' ').append(sanitizeParam(param));
        }
        System.out.println(line);
        System.out.flush();
    }

    /**
     * 状态行参数清洗（M04-020）
     *
     * \n → 字面 \n，\r → 字面 \r，\t → 字面 \t；
     * 信息不丢但不再折行
     */
    private static String sanitizeParam(String param) {
        StringBuilder sb = new StringBuilder(param.length());
        for (int i = 0; i < param.length(); i++) {
            char c = param.charAt(i);
            switch (c) {
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    sb.append(c);
            }
        }
        return sb.toString();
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