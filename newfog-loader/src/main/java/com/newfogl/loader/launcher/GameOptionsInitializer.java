package com.newfogl.loader.launcher;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GameOptionsInitializer - 游戏选项初始化
 *
 * 文档依据：03 号文档（mod加载器开发文档）12.3 节补充
 *
 * 职责：
 *   · 启动前写入 gameDir/options.txt
 *   · 支持设置全屏、语言
 *   · 保留用户已有的其他选项
 *
 * 不负责：
 *   · 游戏内选项 UI
 *   · 其他游戏内设置
 *
 * 被依赖：
 *   · GameProcessLauncher - 启动前调用
 */
public class GameOptionsInitializer {

    private static final String OPTIONS_FILE = "options.txt";

    /**
     * 写入或更新 options.txt
     *
     * @param gameDir      游戏目录
     * @param fullscreen   是否全屏
     * @param language     语言代码（小写，如 zh_cn / en_us），null 表示不改
     * @param logger       日志
     */
    public static void apply(Path gameDir,
                             boolean fullscreen,
                             String language,
                             NewFogLogger logger) {

        if (gameDir == null) {
            return;
        }

        try {
            Files.createDirectories(gameDir);
            Path optionsPath = gameDir.resolve(OPTIONS_FILE);

            // 1. 读旧内容（不存在则空）
            Map<String, String> map = new LinkedHashMap<>();
            if (Files.exists(optionsPath)) {
                List<String> lines = Files.readAllLines(optionsPath, StandardCharsets.UTF_8);
                for (String line : lines) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        map.put(line.substring(0, colon), line.substring(colon + 1));
                    }
                }
            }

            // 2. 覆盖/新增关键字段
            map.put("fullscreen", fullscreen ? "true" : "false");
            if (language != null && !language.isEmpty()) {
                // MC 只认小写语言代码（zh_cn / en_us / ja_jp ...）
                map.put("lang", language.toLowerCase());
            }

            // 3. 写回（M04-005：options.txt 是用户设置文件，原子写避免
            // 截断吞掉既有设置）
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, String> e : map.entrySet()) {
                out.add(e.getKey() + ":" + e.getValue());
            }
            com.newfogl.loader.util.AtomicFiles.writeString(optionsPath,
                    String.join("\n", out) + "\n", StandardCharsets.UTF_8);

            logger.info(LogModule.Game,
                    "已写入 options.txt: fullscreen=" + fullscreen
                    + ", lang=" + (language == null ? "(不变)" : language));

        } catch (IOException e) {
            logger.warn(LogModule.Game, "写 options.txt 失败: " + e.getMessage());
        }
    }
}