package newfogl.forge.adapter;

import net.minecraftforge.fml.loading.ModDirTransformerDiscoverer;
import net.minecraftforge.fml.loading.moddiscovery.AbstractJarFileModLocator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * NewFogDeployLocator - Forge 房间部署区模组定位器
 *
 * 缺陷依据：audit/08-Forge与NeoForge房间.md M08-007（--modsFolder 是官方
 * 参数链上无人消费的键：ModsFolderLocator.initArguments 为空方法、
 * 固定扫 gameDir/mods，MavenDirectoryLocator 只认 maven 坐标）
 *
 * 职责：
 *   · 以官方 IModLocator 的身份，把 NewFog 的 Forge 部署区
 *     （mods-deployed/forge，经系统属性 newfog.forge.modsFolder
 *     传入）登记进官方发现链：ModDiscoverer 从 SERVICE 层经
 *     ServiceLoader.load(ModuleLayer, IModLocator.class) 聚合定位器，
 *     SERVICE 层的父层即 NewFog 自建 BOOT 层（modlauncher-10.0.9 的
 *     TransformationServicesHandler.discoverServices 建层、
 *     ModuleLayerHandler 构造器把 BOOT 层记作自身所在层——均经
 *     javap 反汇编核对），本类随 newfog-forge-adapter.jar 进 BOOT
 *     模块层后即可被聚合到，与 fmlloader 自带 5 个定位器同链
 *   · 只提供候选路径：路径到 ModFile 的全部工序（SecureJar 包装、
 *     ModFileFactory 构建、mods.toml 校验、JarInJar、依赖解析、
 *     唯一列表与排序）由官方后续流程完成，本类不做任何校验
 *
 * 与官方的关系（全部 javap 反汇编核对）：
 *   · 继承官方模板类 AbstractJarFileModLocator（ModsFolderLocator 的
 *     同款基类）：scanMods 的模板工序由官方完成，子类只实现
 *     scanCandidates，与官方实现方式完全一致
 *   · 候选 jar 一样过 ModDirTransformerDiscoverer.allExcluded()
 *     排除表：被 coremod 声明排除的 jar 不作为候选（官方目录口径）
 *   · 官方 ModsFolderLocator 仍在链上、会扫 gameDir/mods：实例根
 *     目录下不得出现杂散 mods 目录，否则会被官方链拉进来（注记）
 *
 * 说明：
 *   · 本 jar（newfog-forge-adapter.jar）只进 Forge 房间的 BOOT 模块层，
 *     绝不能进应用 -cp：NewFogDeployLocator 若被系统类加载器再定义
 *     一份，运行期就会出现类双身份（11 号文档 S1 待定级问题域）
 *   · 部署目录缺失按"空部署区"处理（返回空流并打印一行日志）：
 *     Forge 房间允许没有模组，这不是错误；目录存在但读取失败按
 *     内部错误上抛（L4，不吞、不降级）
 *   · initArguments 为空实现：官方参数表（mods/modLists/mavenRoots）
 *     是 maven 坐标通道，与本类无关，部署目录经系统属性传递，
 *     对称 Fabric 房间使用官方 fabric.modsFolder 属性的做法
 *
 * @author NewFogL
 * @since 1.1.0
 */
public final class NewFogDeployLocator extends AbstractJarFileModLocator {

    /** 部署目录的系统属性（由 ForgeRoomLoader.prepareRoom 设置，两边各自定义、不共享类） */
    public static final String MODS_FOLDER_PROPERTY = "newfog.forge.modsFolder";

    private static final String PREFIX = "[NewFog/Forge] ";

    @Override
    public Stream<Path> scanCandidates() {
        String dir = System.getProperty(MODS_FOLDER_PROPERTY, "");
        if (dir.isEmpty()) {
            System.out.println(PREFIX + "部署定位器未收到 " + MODS_FOLDER_PROPERTY
                    + "，Forge 部署区不参与扫描（0 候选）");
            return Stream.empty();
        }
        Path folder = Path.of(dir).toAbsolutePath().normalize();
        if (!Files.isDirectory(folder)) {
            System.out.println(PREFIX + "Forge 部署区目录不存在，按空部署区处理: " + folder);
            return Stream.empty();
        }
        List<Path> excluded = ModDirTransformerDiscoverer.allExcluded();
        try (Stream<Path> stream = Files.find(folder, 1,
                NewFogDeployLocator::isRegularJarFile)) {
            List<Path> candidates = stream
                    .filter(path -> !excluded.contains(path))
                    .sorted(Comparator.comparing(Path::getFileName))
                    .toList();
            System.out.println(PREFIX + "部署定位器 " + name() + " 扫描 " + folder
                    + "，候选 " + candidates.size() + " 个（已剔除 coremod 排除表）");
            return candidates.stream();
        } catch (IOException e) {
            // 部署目录存在但扫描失败：接线或磁盘问题，L4 上抛保留异常链
            throw new IllegalStateException("Forge 部署区扫描失败: " + folder, e);
        }
    }

    /** 常规 .jar 文件判断（与官方 ModsFolderLocator 的目录口径一致：平铺一层） */
    private static boolean isRegularJarFile(Path path, BasicFileAttributes attrs) {
        return attrs.isRegularFile()
                && path.getFileName().toString().endsWith(".jar");
    }

    @Override
    public String name() {
        return "newfog-deployed";
    }

    @Override
    public void initArguments(Map<String, ?> arguments) {
        // 官方参数表是 maven 坐标通道（mods/modLists/mavenRoots），与本类无关：
        // 部署目录经 newfog.forge.modsFolder 系统属性传递
    }
}
