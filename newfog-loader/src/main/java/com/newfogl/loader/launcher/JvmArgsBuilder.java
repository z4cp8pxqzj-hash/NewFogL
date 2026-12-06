package com.newfogl.loader.launcher;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * JvmArgsBuilder - JVM 参数组装器
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.2 节
 *
 * 职责：
 *   · 按固定顺序组装 JVM 参数
 *   · 内存 / GC / 编码 / 配置重定向 / 用户自定义
 *
 * 组装顺序：
 *   1. 内存：-Xmx、-Xms
 *   2. GC：-XX:+UseG1GC
 *   3. 编码：-Dfile.encoding=UTF-8
 *   4. 配置重定向：-Dfabric.config.dir 等
 *   5. 系统代理：-Djava.net.useSystemProxies=true
 *   6. 用户自定义：jvmArgs
 *
 * 被依赖：
 *   · ScriptGenerator - 生成脚本时写入
 *   · GameProcessLauncher - 拉起游戏时使用
 */
public class JvmArgsBuilder {

    /**
     * 组装 JVM 参数
     *
     * @param maxMemory 最大内存（如 "4G"），可为 null
     * @param minMemory 最小内存（如 "2G"），可为 null
     * @param configDir 配置目录，可为 null
     * @param userArgs  用户自定义参数，可为 null
     * @return JVM 参数列表
     */
    public static List<String> build(String maxMemory,
                                     String minMemory,
                                     Path configDir,
                                     List<String> userArgs) {
        List<String> args = new ArrayList<>();

        // 1. 内存
        if (maxMemory != null && !maxMemory.isEmpty()) {
            args.add("-Xmx" + maxMemory);
        }
        if (minMemory != null && !minMemory.isEmpty()) {
            args.add("-Xms" + minMemory);
        }

        // 2. GC
        args.add("-XX:+UseG1GC");

        // 3. 编码
        args.add("-Dfile.encoding=UTF-8");

        // 4. 配置重定向（三大加载器各自的属性名都写一遍）
        if (configDir != null) {
            String dir = configDir.toString();
            args.add("-Dfabric.config.dir=" + dir);
            args.add("-Dforge.config.dir=" + dir);
            args.add("-Dneoforge.config.dir=" + dir);
        }

        // 5. 系统代理：
        //    启动器把 Windows 代理以 -Dnewfogl.systemProxy=host:port 传进来。
        //    显式写 http/https 代理，避免 useSystemProxies 在部分网络下
        //    把 HTTP 代理当成 SOCKS，认证和皮肤请求会报 bad version
        String proxy = System.getProperty("newfogl.systemProxy", "").trim();
        int colon = proxy.lastIndexOf(':');
        if (colon > 0 && colon + 1 < proxy.length()) {
            String host = proxy.substring(0, colon);
            String port = proxy.substring(colon + 1);
            args.add("-Dhttp.proxyHost=" + host);
            args.add("-Dhttp.proxyPort=" + port);
            args.add("-Dhttps.proxyHost=" + host);
            args.add("-Dhttps.proxyPort=" + port);
            args.add("-Dhttp.nonProxyHosts=localhost|127.*|::1");
        } else {
            // 没有显式代理时保持系统代理开关，直连环境下等价于不启用
            args.add("-Djava.net.useSystemProxies=true");
        }

        // 6. 用户自定义
        if (userArgs != null) {
            args.addAll(userArgs);
        }

        return args;
    }
}