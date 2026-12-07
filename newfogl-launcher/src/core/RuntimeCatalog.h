#pragma once

#include <string>

/**
 * RuntimeCatalog.h - 运行时版本清单（C++ 侧读取层）
 *
 * 文档依据：05 号文档（命名规范）、04 号文档 13 节
 *
 * 职责：
 *   · 从 {mcDir}\NewFogL\newfogl-runtime.json 读取游戏版本、Java 主版本、三家加载器版本
 *   · 配置缺失或非法时回退到内置默认值，并记录原因
 *
 * 不负责：
 *   · 修改 Constants.h 的现有常量（本层只读，不改变现有行为）
 *   · 下载或安装加载器（由 Java 加载器负责）
 *
 * 说明：
 *   · 默认值与 Constants.h、Java RuntimeCatalog 保持一致
 *   · 读取失败不阻断启动，只在日志里写原因
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

struct RuntimeCatalog {
    std::string gameVersion = "1.20.1";
    int loaderJava = 21;
    int gameJava = 17;
    int installerJava = 21;
    std::string forgeVersion = "47.4.28";
    std::string neoforgeVersion = "47.1.106";
    std::string fabricVersion = "0.20.1";
    bool loaded = false;
    std::string note;

    /**
     * 从 .minecraft 根读取配置
     *
     * @param mcDir .minecraft 根
     * @return 清单，永不为空；失败时 loaded=false 并填 note
     */
    static RuntimeCatalog load(const std::string& mcDir);

    /**
     * 单行摘要，供启动日志核对
     *
     * @return 形如 1.20.1 / Java 21+17+21 / forge 47.4.28 ...
     */
    std::string summary() const;
};

}
