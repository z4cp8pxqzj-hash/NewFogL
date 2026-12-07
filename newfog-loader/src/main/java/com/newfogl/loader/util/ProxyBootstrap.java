package com.newfogl.loader.util;

/**
 * ProxyBootstrap - 加载器进程的代理引导
 *
 * 职责：
 *   · 把启动器从 Windows 系统代理读到的 host:port 转成 JVM 标准代理属性
 *   · 让加载器自身的 HttpURLConnection 下载（映射表、库、安装器）统一走代理
 *
 * 不负责：
 *   · 读取注册表（由 C++ 启动器负责）
 *   · 解释 PAC 脚本（Java 标准库不提供 PAC 求值）
 *
 * 说明：
 *   · 启动器通过 -Dnewfogl.systemProxy=host:port 传入
 *   · 没有该属性时退回已有的 http.proxyHost/http.proxyPort
 *   · 参数非法时保持原样，不设置半套代理
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ProxyBootstrap {

    private ProxyBootstrap() {
    }

    /**
     * 应用代理设置
     *
     * 幂等：多次调用结果一致。
     */
    public static void apply() {
        String proxy = System.getProperty("newfogl.systemProxy", "").trim();
        if (proxy.isEmpty()) {
            final String host = System.getProperty("http.proxyHost", "").trim();
            final String port = System.getProperty("http.proxyPort", "").trim();
            if (host.isEmpty() || port.isEmpty()) {
                return;
            }
            proxy = host + ":" + port;
        }

        final int colon = proxy.lastIndexOf(':');
        if (colon <= 0 || colon + 1 >= proxy.length()) {
            return;
        }

        final String host = proxy.substring(0, colon).trim();
        final String portText = proxy.substring(colon + 1).trim();
        if (host.isEmpty()) {
            return;
        }

        final int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            return;
        }
        if (port <= 0 || port > 65535) {
            return;
        }

        System.setProperty("http.proxyHost", host);
        System.setProperty("http.proxyPort", String.valueOf(port));
        System.setProperty("https.proxyHost", host);
        System.setProperty("https.proxyPort", String.valueOf(port));
        // 显式代理已经给出，关闭系统代理探测，避免把 HTTP 代理误当 SOCKS
        System.setProperty("java.net.useSystemProxies", "false");
        System.setProperty("http.nonProxyHosts", "localhost|127.*|::1");
    }
}
