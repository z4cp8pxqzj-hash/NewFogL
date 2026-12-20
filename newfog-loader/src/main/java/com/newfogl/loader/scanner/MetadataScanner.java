package com.newfogl.loader.scanner;

import com.newfogl.loader.log.LogModule;
import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        // M02-013 修复：倾向探测阶段已经打开过每个 jar，这里顺手缓存
        // detectAll 的结果，解析阶段直接复用，同一 jar 不再被打开两次
        Map<Path, List<LoaderTag>> tagsCache = new LinkedHashMap<>();
        LoaderTag preferred = detectPackPreference(jars, tagsCache);
        if (preferred != null) {
            logger.info(LogModule.Scanner, "模组包加载器倾向: " + preferred);
        }

        // M02-001 修复：降级必须计数并给出前 5 条样例（docs/12 第五部分）
        int skipped = 0;
        List<String> skipSamples = new ArrayList<>();

        for (Path jar : jars) {
            try {
                List<ModDescriptor> parsed = parseAll(jar, preferred, tagsCache);
                for (ModDescriptor mod : parsed) {
                    mod.setJarPath(jar);
                    result.add(mod);
                    logger.debug(LogModule.Scanner,
                            "解析: " + jar.getFileName() + " → modid=" + mod.getModId()
                                    + " loader=" + mod.getLoaderType().name());
                }
            } catch (IOException e) {
                // 单个 jar 损坏 / 打不开按 L2 跳过，但必须留痕计数
                skipped++;
                if (skipSamples.size() < 5) {
                    skipSamples.add(jar.getFileName() + "（"
                            + e.getClass().getSimpleName() + ": " + e.getMessage() + "）");
                }
                logger.warn(LogModule.Scanner,
                        "跳过 " + jar.getFileName() + ": " + e.getMessage());
            }
        }

        if (skipped > 0) {
            logger.warn(LogModule.Scanner,
                    "扫描降级汇总：共跳过 " + skipped + " 个 jar（样例: "
                            + String.join("; ", skipSamples) + "）");
        }

        logger.info(LogModule.Scanner, "解析完成，" + result.size() + " 个 ModDescriptor");
        return result;
    }

    /**
     * 递归列出目录下所有 .jar 文件，排除 .disabled
     *
     * M02-001 修复：目录读取权限不足按 03 号文档 6.1 记 ERROR 并中止，
     * 不再吞掉后带着残缺清单继续跑
     */
    private List<Path> listJarFiles(Path dir) {
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile)
                  .filter(p -> {
                      String name = p.getFileName().toString().toLowerCase();
                      // M02-012 口径：禁用命名约定是 .jar.disabled（.disabled 必须在
                      // 文件名末尾），依据 03 号文档 6.1 节。foo.disabled.jar 是文件名
                      // 里带 disabled 的正常 jar，照常扫描；foo.jar.disabled 被排除
                      return name.endsWith(".jar") && !name.endsWith(".disabled");
                  })
                  .forEach(jars::add);
        } catch (java.nio.file.AccessDeniedException e) {
            logger.error(LogModule.Scanner,
                    "读取权限不足: " + e.getFile() + "，扫描中止");
            throw new RuntimeException("扫描目录读取权限不足: " + e.getFile(), e);
        } catch (IOException e) {
            logger.error(LogModule.Scanner, "遍历目录失败: " + e.getMessage());
            throw new RuntimeException("扫描目录遍历失败: " + dir, e);
        }
        return jars;
    }

    /**
     * 判断整个模组包以哪一家加载器为主
     *
     * 只统计单清单 jar，避免双清单包互相影响。主加载器明显占优时返回它，
     * 否则返回 null，交给 UniversalRoomChooser 按单个 jar 的证据判断。
     *
     * @param jars      模组 jar
     * @param tagsCache 输出参数：每个 jar 的 detectAll 结果，供解析阶段复用
     *                  （M02-013）；读取失败的 jar 不入缓存，由 parseAll 重试并计数
     * @return 主加载器；无法判断返回 null
     */
    private static LoaderTag detectPackPreference(List<Path> jars,
                                                  Map<Path, List<LoaderTag>> tagsCache) {
        int forge = 0;
        int neoForge = 0;
        int fabric = 0;

        for (Path jar : jars) {
            try {
                List<LoaderTag> tags = LoaderDetector.detectAll(jar);
                tagsCache.put(jar, tags);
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
     * @param tagsCache 倾向探测阶段的 detectAll 缓存，命中则直接复用（M02-013）
     * @return 描述列表；没有清单时为空
     * @throws IOException 解析失败
     */
    private List<ModDescriptor> parseAll(Path jar, LoaderTag preferred,
                                         Map<Path, List<LoaderTag>> tagsCache) throws IOException {
        // 倾向阶段读失败过（缓存里没有）才重新打开，正常 jar 不再二次 IO
        List<LoaderTag> tags = tagsCache.containsKey(jar)
                ? tagsCache.get(jar)
                : LoaderDetector.detectAll(jar);
        if (tags.isEmpty()) {
            // M02-001 修复：无法判定的 jar 不再被丢弃——按 03 号文档 6.1
            // 产出 UNKNOWN 描述符，让清单里可见、拿 U 前缀短编号、
            // 部署时进 newfog 隔离目录，交给红线 3 与依赖检查按既有口径判定
            logger.warn(LogModule.Scanner,
                    "无法判定加载器，标记为 UNKNOWN: " + jar.getFileName());
            ModDescriptor unknown = new ModDescriptor();
            unknown.setModId(fileNameFallbackId(jar));
            unknown.setJarFileName(jar.getFileName().toString());
            return List.of(unknown);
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

    /**
     * UNKNOWN 描述符的 modId 兜底（M02-001）
     *
     * 用文件名去掉 .jar 后缀充当 modId，只用于日志与清单可见性，
     * 不参与路径构造（部署名另有 M04-025 清洗）
     */
    private static String fileNameFallbackId(Path jar) {
        String name = jar.getFileName().toString();
        if (name.toLowerCase().endsWith(".jar")) {
            name = name.substring(0, name.length() - 4);
        }
        return name.isEmpty() ? "unknown" : name;
    }
}