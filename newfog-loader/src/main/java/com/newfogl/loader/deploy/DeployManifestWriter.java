package com.newfogl.loader.deploy;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * DeployManifestWriter - 部署清单写入器
 *
 * 文档依据：03 号文档（mod加载器开发文档）9.5 节
 *
 * 职责：
 *   · 把 ModDeployer 的部署映射写成 JSON
 *   · 输出到 {cacheDir}/deploy-manifest.json
 *
 * 不负责：
 *   · 生成部署映射（由 ModDeployer 负责）
 *   · 读取清单（由启动器侧按需读取）
 *
 * 输出结构：
 *   {
 *     "mappings": [
 *       {
 *         "source": "...",
 *         "target": "...",
 *         "loader": "FORGE",
 *         "shortId": "F-001",
 *         "modId": "jei",
 *         "hash": "b2c4f1..."
 *       }
 *     ]
 *   }
 *
 * 被依赖：
 *   · Main - 阶段7 部署后调用
 */
public class DeployManifestWriter {

    /** 部署清单文件名（public：DeployStage 的 M04-026 存在性复查共用，避免文件名双定义漂移） */
    public static final String MANIFEST_FILE = "deploy-manifest.json";

    /**
     * 写入清单
     *
     * @param cacheDir 缓存目录
     * @param mappings 部署映射列表
     * @param logger   日志
     */
    public static void write(Path cacheDir, List<ModDeployer.Mapping> mappings,
                             NewFogLogger logger) {
        if (cacheDir == null || mappings == null) {
            return;
        }

        try {
            if (!Files.exists(cacheDir)) {
                Files.createDirectories(cacheDir);
            }

            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"mappings\": [\n");

            for (int i = 0; i < mappings.size(); i++) {
                ModDeployer.Mapping m = mappings.get(i);

                sb.append("    {\n");
                sb.append("      \"source\": \"").append(escape(m.getSource())).append("\",\n");
                sb.append("      \"target\": \"").append(escape(m.getTarget())).append("\",\n");
                sb.append("      \"loader\": \"").append(escape(m.getLoader())).append("\",\n");
                sb.append("      \"shortId\": \"").append(escape(m.getShortId())).append("\",\n");
                sb.append("      \"modId\": \"").append(escape(m.getModId())).append("\",\n");
                sb.append("      \"hash\": \"").append(escape(m.getHash())).append("\"\n");
                sb.append("    }");

                if (i < mappings.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }

            sb.append("  ]\n");
            sb.append("}\n");

            Path manifestPath = cacheDir.resolve(MANIFEST_FILE);
            // M04-005：部署清单改原子写，避免截断清单被当空清单处理
            com.newfogl.loader.util.AtomicFiles.writeString(manifestPath, sb.toString(),
                    StandardCharsets.UTF_8);

            logger.info(LogModule.Deploy,
                    "清单已写入: " + manifestPath.getFileName()
                    + " (" + mappings.size() + " 条)");

        } catch (IOException e) {
            logger.error(LogModule.Deploy, "清单写入失败: " + e.getMessage());
        }
    }

    /**
     * JSON 字符串转义
     *   · " → \"
     *   · \ → \\
     *   · 换行 → \n
     *   · 制表 → \t
     *   · 回车 → \r
     */
    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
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
                    // M04-016 修复：其余 C0 控制字符统一转义为反斜杠 u 加 4 位十六进制，
                    // 保证清单 JSON 一定合法（模组名/路径可能携带控制字符）
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}