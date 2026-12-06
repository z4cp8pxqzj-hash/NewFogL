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

        // 先看整个包的加载器倾向：双清单 jar 跟着主加载器走，
        // 避免 Forge 包里的通用包被拆进 Fabric 房间
        LoaderTag preferred = detectPackPreference(jars);
        if (preferred != null) {
            logger.info(LogModule.Scanner, "模组包加载器倾向: " + preferred);
        }

        for (Path jar : jars) {
            try {
                List<ModDescriptor> parsed = parseAll(jar, preferred);
                for (ModDescriptor mod : parsed) {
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
     * 判断整个模组包以哪一家加载器为主
     *
     * 只统计单清单 jar，避免双清单包互相影响。主加载器明显占优时返回它，
     * 否则返回 null，交给 UniversalRoomChooser 按单个 jar 的证据判断。
     *
     * @param jars 模组 jar
     * @return 主加载器；无法判断返回 null
     */
    private static LoaderTag detectPackPreference(List<Path> jars) {
        int forge = 0;
        int neoForge = 0;
        int fabric = 0;

        for (Path jar : jars) {
            try {
                List<LoaderTag> tags = LoaderDetector.detectAll(jar);
                if (tags.size() != 1) {
                    continue;
                }
                switch (tags.get(0)) {
                    case FORGE:    forge++; break;
                    case NEOFORGE: neoForge++; break;
                    case FABRIC:   fabric++; break;
                    default:       break;
                }
            } catch (IOException e) {
                // 单个 jar 读失败由 parseAll 记录，这里跳过
            }
        }

        int forgeSide = forge + neoForge;
        if (forgeSide >= 5 && forgeSide >= fabric * 2) {
            return neoForge > forge ? LoaderTag.NEOFORGE : LoaderTag.FORGE;
        }
        if (fabric >= 5 && fabric >= forgeSide * 2) {
            return LoaderTag.FABRIC;
        }
        return null;
    }

    /**
     * 解析单个 jar 声明的全部加载器
     *
     * 通用包会返回多份描述，每一份对应一套清单；普通包只返回一份。
     *
     * @param jar       jar 文件
     * @param preferred 模组包的主要加载器，可为空
     * @return 描述列表；没有清单时为空
     * @throws IOException 解析失败
     */
    private List<ModDescriptor> parseAll(Path jar, LoaderTag preferred) throws IOException {
        List<LoaderTag> tags = LoaderDetector.detectAll(jar);
        if (tags.isEmpty()) {
            logger.warn(LogModule.Scanner, "无法判定加载器: " + jar.getFileName());
            return List.of();
        }

        LoaderTag chosen = tags.get(0);
        if (tags.size() > 1) {
            // 通用包只选一个房间：多份同时跑会各定义一份类、各跑一份静态状态，
            // 还会争用 config / resourcepacks / 按键 / 命令等全局资源
            UniversalRoomChooser.Decision decision =
                    UniversalRoomChooser.choose(jar, tags, preferred);
            chosen = decision.loader;
            logger.info(LogModule.Scanner, "通用 jar: " + jar.getFileName()
                    + " 声明 " + tags + "，选择 " + chosen + "（" + decision.reason + "）");
        }

        // 首选清单解析失败时按声明顺序回退，避免一个坏清单把整包丢掉
        List<LoaderTag> ordered = new ArrayList<>();
        ordered.add(chosen);
        for (LoaderTag tag : tags) {
            if (tag != chosen) {
                ordered.add(tag);
            }
        }
        IOException failure = null;
        for (LoaderTag tag : ordered) {
            try {
                ModDescriptor mod = parseAs(jar, tag);
                if (mod != null) {
                    if (tag != chosen) {
                        logger.warn(LogModule.Scanner, "通用 jar: " + jar.getFileName()
                                + " 的首选清单 " + chosen + " 解析失败，改用 " + tag);
                    }
                    return List.of(mod);
                }
            } catch (IOException e) {
                failure = e;
            }
        }
        if (failure != null) {
            throw failure;
        }
        return List.of();
    }

    /**
     * 按指定加载器解析 jar
     *
     * @param jar  jar 文件
     * @param load 加载器
     * @return 描述；该加载器不支持时返回 null
     * @throws IOException 解析失败
     */
    private ModDescriptor parseAs(Path jar, LoaderTag load) throws IOException {
        switch (load) {
            case FABRIC:
                return FabricParser.parse(jar);
            case FORGE:
                return ForgeParser.parse(jar, LoaderTag.FORGE);
            case NEOFORGE:
                return NeoForgeParser.parse(jar);
            default:
                return null;
        }
    }
}