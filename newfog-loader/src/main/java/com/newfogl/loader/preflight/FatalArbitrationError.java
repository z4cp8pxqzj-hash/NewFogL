package com.newfogl.loader.preflight;

import com.newfogl.loader.model.ModDescriptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * FatalArbitrationError - 致命仲裁错误
 *
 * 文档依据：03 号文档（mod加载器开发文档）7.8 节
 *
 * 职责：
 *   · 五道红线任意一条触发时抛出
 *   · 携带红线名称、涉及模组、用户提示、日志消息
 *   · 多版本冲突额外携带处理报告路径，供启动器展示选择框
 *
 * 抛出后行为：
 *   · 写入 ERROR 日志
 *   · 写入 [STATE] ABORT <原因>
 *   · 多版本冲突额外输出 [NEWFOG_MULTIVERSION] <报告路径>
 *   · 设置退出码为 1
 *   · 立即中止启动
 *
 * 被依赖：
 *   · 五道红线各 Checker
 *   · PreFlightChecker
 *   · Main（捕获后设置退出码）
 */
public class FatalArbitrationError extends RuntimeException {

    private final String redLine;
    private final List<String> affectedMods;
    private final String userMessage;
    private final String logMessage;
    private final String reportPath;

    public FatalArbitrationError(String redLine,
                                  String userMessage,
                                  List<String> affectedMods) {
        this(redLine, userMessage, affectedMods, null);
    }

    public FatalArbitrationError(String redLine,
                                  String userMessage,
                                  List<String> affectedMods,
                                  String reportPath) {
        super(userMessage);
        this.redLine = redLine;
        this.userMessage = userMessage;
        this.affectedMods = affectedMods == null
                ? new ArrayList<>()
                : new ArrayList<>(affectedMods);
        this.reportPath = reportPath;
        this.logMessage = buildLogMessage();
    }

    public String getRedLine() {
        return redLine;
    }

    public List<String> getAffectedMods() {
        return Collections.unmodifiableList(affectedMods);
    }

    public String getUserMessage() {
        return userMessage;
    }

    public String getLogMessage() {
        return logMessage;
    }

    /**
     * 多版本冲突处理报告路径
     *
     * @return 报告绝对路径；其他红线或写报告失败时为 null
     */
    public String getReportPath() {
        return reportPath;
    }

    /**
     * 构造日志消息
     * 格式：<红线名>: <用户提示>，涉及模组: <模组列表>
     */
    private String buildLogMessage() {
        StringBuilder sb = new StringBuilder();
        sb.append(redLine).append(": ").append(userMessage);
        if (!affectedMods.isEmpty()) {
            sb.append("，涉及模组: ");
            sb.append(String.join(", ", affectedMods));
        }
        return sb.toString();
    }
}