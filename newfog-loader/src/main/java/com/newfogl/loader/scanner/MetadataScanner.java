package com.newfogl.loader.scanner;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * MetadataScanner - 模组元数据扫描器
 *
 * 文档依据：03 号文档（mod加载器开发文档）6.1 节
 *
 * 职责：
 *   · 递归遍历 mods 目录
 *   · 过滤 .jar 文件，排除 .disabled
 *   · 调用 LoaderDetector 判定加载器，调用对应 Parser 解析
 *   · 封装成 ModDescriptor 列表返回
 *
 * 不负责：
 *   · 分配短编号（由后续模块负责）
 *   · 校验冲突（由 PreFlightChecker 负责）
 *
 * 被依赖：
 *   · Main - 启动流程阶段1调用 scan()
 */
public class MetadataScanner {

    private final NewFogLogger logger;

    public MetadataScanner(NewFogLogger logger) {
        this.logger = logger;
    }

    /**
     * 扫描 mods 目录下所有 jar
     *
     * @param modsDir mod 源目录
     * @return ModDescriptor 列表
     */
    public List<ModDescriptor> scan(Path modsDir) {
        List<ModDescriptor> result = new ArrayList<>();

        logger.info(LogModule.Scanner, "开始扫描: " + modsDir);

        if (!Files.exists(modsDir) || !Files.isDirectory(modsDir)) {
            logger.warn(LogModule.Scanner, "目录不存在或不是目录: " + modsDir);
            return result;
        }

        List<Path> jars = listJarFiles(modsDir);
        logger.info(LogModule.Scanner, "发现 " + jars.size() + " 个 jar 文件");

        for (Path jar : jars) {
            try {
                ModDescriptor mod = parseOne(jar);
                if (mod != null) {
                    mod.setJarPath(jar);
                    result.add(mod);
                    logger.debug(LogModule.Scanner,
                            "解析: " + jar.getFileName() + " → modid=" + mod.getModId()
                                    + " loader=" + mod.getLoaderType().name());
                }
            } catch (IOException e) {
                logger.warn(LogModule.Scanner,
                        "跳过 " + jar.getFileName() + ": " + e.getMessage());
            }
        }

        logger.info(LogModule.Scanner, "解析完成，" + result.size() + " 个 ModDescriptor");
        return result;
    }

    /**
     * 递归列出目录下所有 .jar 文件，排除 .disabled
     */
    private List<Path> listJarFiles(Path dir) {
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile)
                  .filter(p -> {
                      String name = p.getFileName().toString().toLowerCase();
                      return name.endsWith(".jar") && !name.endsWith(".disabled");
                  })
                  .forEach(jars::add);
        } catch (IOException e) {
            logger.error(LogModule.Scanner, "遍历目录失败: " + e.getMessage());
        }
        return jars;
    }

    /**
     * 解析单个 jar
     */
    private ModDescriptor parseOne(Path jar) throws IOException {
        LoaderTag loader = LoaderDetector.detect(jar);

        switch (loader) {
            case FABRIC:
                return FabricParser.parse(jar);
            case FORGE:
                return ForgeParser.parse(jar, LoaderTag.FORGE);
            case NEOFORGE:
                return NeoForgeParser.parse(jar);
            case UNKNOWN:
            default:
                logger.warn(LogModule.Scanner, "无法判定加载器: " + jar.getFileName());
                return null;
        }
    }
}