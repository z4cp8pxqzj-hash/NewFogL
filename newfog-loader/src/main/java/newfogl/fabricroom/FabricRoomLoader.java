package newfogl.fabricroom;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.util.log.Log;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FabricRoomLoader - 用官方 fabric-loader 驱动 Fabric 房间
 *
 * 文档依据：官方 fabric-loader 的 Knot 启动顺序
 *
 * 职责：
 *   · 把官方 FabricLoaderImpl 装进 Fabric 房间：设置 GameProvider 与 FabricLauncher
 *   · 调官方 load()：官方自己扫描模组、解析依赖、建容器、准备入口点
 *   · 调官方 freeze()：官方自己把模组 jar 登记进类路径、初始化语言适配器与入口表
 *   · 用官方 invokeEntrypoints 依次跑 preLaunch / main / client
 *
 * 不负责：
 *   · 类加载与 Mixin（由 NewFog 的房间类加载器与 Mixin 引擎负责）
 *   · 游戏主类（由 GameBootstrap 拉起）
 *
 * 为什么单独放一个包：
 *   · 本类直接引用 net.fabricmc.loader.impl.*，必须由"能看到 fabric-loader 的子加载器"
 *     定义；放到 newfogl.fabricroom 这种共享父不接管的前缀下，
 *     房间类加载器不会替系统类加载器定义它
 *
 * 说明：
 *   · 所有模组数量、依赖解析结果、入口点顺序都来自官方实现，不再自写
 *   · 没有官方映射文件时官方会打印 "Mappings not present!"，这只影响
 *     MappingResolver 的查询，不影响模组加载与入口调用
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricRoomLoader {

    /** 参数键：游戏目录 */
    public static final String GAME_DIR = "gameDir";
    /** 参数键：本房间模组目录（官方从这里发现模组） */
    public static final String MODS_DIR = "modsDir";
    /** 参数键：加载器库路径列表（官方类路径扫描用） */
    public static final String LIBS = "libs";
    /** 参数键：intermediary→srg 映射文件；没有则传 null */
    public static final String MAPPING_PATH = "mappingPath";
    /** 参数键：游戏参数 */
    public static final String ARGS = "args";
    /** 参数键：原版主类 */
    public static final String ENTRYPOINT = "entrypoint";
    /** 参数键：游戏版本 */
    public static final String GAME_VERSION = "gameVersion";

    private static final String PREFIX = "[NewFog/Fabric] ";

    private FabricRoomLoader() {
    }

    /**
     * 装好官方加载器并完成发现、解析与冻结
     *
     * @param params 参数表，见本类常量
     */
    public static void prepare(Map<String, Object> params) {
        Log.init(new StdoutLogHandler());

        Path gameDir = Path.of(require(params, GAME_DIR));
        Path modsDir = Path.of(require(params, MODS_DIR));
        String entrypoint = require(params, ENTRYPOINT);
        String gameVersion = (String) params.get(GAME_VERSION);

        if (!Files.isDirectory(modsDir)) {
            throw new IllegalStateException("Fabric 房间模组目录不存在: " + modsDir);
        }

        // 官方加载器只认这两个系统属性：模组目录与运行时命名空间。
        // M07-011：系统属性是进程级全局，先记下旧值，prepare 失败时回滚，
        // 不留"房间 A 的路径还挂在进程上"的污染（11 号文档 2.7 硬标准 4）。
        // 成功路径不回滚：官方 FabricLoaderImpl 按进程单例读这些属性，
        // 入口阶段还要用，回滚会让官方链读不到
        Object mappingPathValue = params.get(MAPPING_PATH);
        String mappingPath = mappingPathValue instanceof String
                && Files.isRegularFile(Path.of((String) mappingPathValue))
                ? (String) mappingPathValue : null;
        Map<String, String> previousProperties = snapshotFabricProperties();
        try {
            System.setProperty("fabric.modsFolder", modsDir.toAbsolutePath().toString());
            System.setProperty("fabric.runtimeMappingNamespace", "srg");
            if (mappingPath != null) {
                System.setProperty("fabric.mappingPath", mappingPath);
            }
        } catch (RuntimeException e) {
            restoreFabricProperties(previousProperties);
            throw e;
        }

        List<Path> libs = toPaths(params.get(LIBS));
        String[] args = params.get(ARGS) instanceof String[]
                ? (String[]) params.get(ARGS) : new String[0];

        // 转接层本身由本类的父加载器（房间加载器）提供父链
        ClassLoader roomEnv = FabricRoomLoader.class.getClassLoader().getParent();
        RoomLauncher launcher = new RoomLauncher(roomEnv, libs, entrypoint);

        FabricLoaderImpl impl = FabricLoaderImpl.INSTANCE;
        try {
            impl.setGameProvider(new RoomGameProvider(gameDir, gameVersion, entrypoint, args));

            // 先按官方方式读一次映射元数据：文件格式不对会在这里直接暴露，
            // 而不是等模组查名字时才炸
            System.out.println(PREFIX + "映射命名空间: " + launcher.getMappingConfiguration().getNamespaces()
                    + "，运行时命名空间: " + launcher.getMappingConfiguration().getRuntimeNamespace());

            long startedAt = System.nanoTime();
            // 官方发现 + 依赖解析 + 容器建立
            impl.load();
            // 官方冻结：登记模组类路径、语言适配器、入口表
            impl.freeze();
            long millis = (System.nanoTime() - startedAt) / 1_000_000L;

            System.out.println(PREFIX + "官方加载器 " + FabricLoaderImpl.VERSION
                    + " 已就绪：模组 " + impl.getAllMods().size()
                    + " 个，耗时 " + millis + " ms（目标加载器 " + launcher.getTargetClassLoader() + "）");
            for (ModContainer container : impl.getAllMods()) {
                System.out.println(PREFIX + "  模组 " + container.getMetadata().getId()
                        + " " + container.getMetadata().getVersion()
                        + (container.getMetadata().getType().equals("builtin") ? "（内置）" : ""));
            }
        } catch (RuntimeException | Error e) {
            // 发现 / 解析 / 冻结失败：本房间没建立起来，属性必须退回旧值，
            // 否则后续链路读到的是这个失败房间的路径与命名空间
            restoreFabricProperties(previousProperties);
            throw e;
        }
    }

    /**
     * 记下官方 Fabric 系统属性的当前值
     *
     * @return 属性名到旧值（未设置时为 null）
     */
    private static Map<String, String> snapshotFabricProperties() {
        Map<String, String> previous = new LinkedHashMap<>();
        previous.put("fabric.modsFolder", System.getProperty("fabric.modsFolder"));
        previous.put("fabric.runtimeMappingNamespace",
                System.getProperty("fabric.runtimeMappingNamespace"));
        previous.put("fabric.mappingPath", System.getProperty("fabric.mappingPath"));
        return previous;
    }

    /**
     * 把官方 Fabric 系统属性退回快照值
     *
     * @param previous 快照
     */
    private static void restoreFabricProperties(Map<String, String> previous) {
        int restored = 0;
        for (Map.Entry<String, String> entry : previous.entrySet()) {
            if (entry.getValue() == null) {
                System.clearProperty(entry.getKey());
            } else {
                System.setProperty(entry.getKey(), entry.getValue());
            }
            restored++;
        }
        System.out.println(PREFIX + "官方 Fabric 系统属性已回滚 " + restored + " 项（准备失败）");
    }

    /**
     * 跑一个入口阶段
     *
     * @param phase preLaunch / main / client
     */
    public static void invoke(String phase) {
        FabricLoaderImpl impl = FabricLoaderImpl.INSTANCE;
        long startedAt = System.nanoTime();
        switch (phase) {
            case "preLaunch":
                impl.invokeEntrypoints("preLaunch", PreLaunchEntrypoint.class,
                        PreLaunchEntrypoint::onPreLaunch);
                break;
            case "main":
                impl.invokeEntrypoints("main", ModInitializer.class,
                        ModInitializer::onInitialize);
                break;
            case "client":
                impl.invokeEntrypoints("client", ClientModInitializer.class,
                        ClientModInitializer::onInitializeClient);
                break;
            default:
                throw new IllegalArgumentException("未知入口阶段: " + phase);
        }
        long millis = (System.nanoTime() - startedAt) / 1_000_000L;
        System.out.println(PREFIX + "入口阶段 " + phase + " 完成，耗时 " + millis + " ms");
    }

    private static String require(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (!(value instanceof String)) {
            throw new IllegalStateException("Fabric 房间参数缺失: " + key);
        }
        return (String) value;
    }

    private static List<Path> toPaths(Object value) {
        List<Path> paths = new ArrayList<>();
        if (value instanceof List<?>) {
            for (Object item : (List<?>) value) {
                if (item instanceof String) {
                    paths.add(Path.of((String) item));
                }
            }
        }
        return paths;
    }
}
