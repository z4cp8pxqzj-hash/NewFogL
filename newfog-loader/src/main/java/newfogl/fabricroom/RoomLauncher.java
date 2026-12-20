package newfogl.fabricroom;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.launch.MappingConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * RoomLauncher - 官方 fabric-loader 的 FabricLauncher 实现（只做转接）
 *
 * 文档依据：官方 fabric-loader 的 FabricLauncher 契约（14 个方法）
 *
 * 职责：
 *   · 把"官方加载器要问的问题"转成"NewFog 房间类加载器能回答的答案"：
 *     目标类加载器、类路径、类字节、资源流、清单、映射配置
 *   · addToClassPath 落到房间加载器：引导型模组（如 CustomSkinLoader）
 *     会把公共 jar 释放到磁盘再登记，官方 Fabric 由 Knot 完成这一步
 *
 * 不负责：
 *   · 模组发现、依赖解析、入口实例化（全部由官方 FabricLoaderImpl 负责）
 *   · 游戏主类替换（游戏由 GameBootstrap 拉起）
 *
 * 说明：
 *   · 继承 FabricLauncherBase：父类构造器会把自己登记为全局 launcher，
 *     官方 FabricLoaderImpl 的 getEnvironmentType 等都要用它
 *   · 只返回"加载器库"作为类路径：官方 production 模式下模组只从 mods 目录发现，
 *     类路径扫描只用来认出 fabric-loader 自身，避免同一个模组被发现两次
 *   · getRuntimeNamespace 的答案来自 RoomGameProvider（固定 srg）
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class RoomLauncher extends FabricLauncherBase {

    /** 原版主类；官方加载器只把它当字符串用，不自己加载 */
    private final String entrypoint;

    /** 房间类加载器：模组类、加载器库都由它提供 */
    private final ClassLoader roomEnv;

    /** 加载器库路径（不含模组），供官方类路径扫描 */
    private final List<Path> classPath;

    /** 官方映射配置实例，运行命名空间固定 srg */
    private final MappingConfiguration mappingConfiguration = new MappingConfiguration();

    RoomLauncher(ClassLoader roomEnv, List<Path> classPath, String entrypoint) {
        this.roomEnv = roomEnv;
        // 可变列表：addToClassPath 运行期加入的 jar 必须并入，
        // 否则官方按 getClassPath 做资源枚举时会漏认（M07-014）
        this.classPath = classPath == null ? new ArrayList<>() : new ArrayList<>(classPath);
        this.entrypoint = entrypoint;
    }

    @Override
    public MappingConfiguration getMappingConfiguration() {
        return mappingConfiguration;
    }

    @Override
    public void addToClassPath(Path path, String... allowedPrefixes) {
        if (path == null) {
            return;
        }
        // 已经在房间类路径上的 jar 不重复登记：官方会把每个模组的
        // code source 都调一遍，重复 addURL 只会让资源被搜两遍
        if (classPath.contains(path)) {
            return;
        }
        String name = "addRuntimeJar";
        try {
            Method method = roomEnv.getClass().getMethod(name, Path.class);
            method.invoke(roomEnv, path);
            classPath.add(path);
            return;
        } catch (NoSuchMethodException ignored) {
            // 不是 NewFog 房间加载器：退回标准 URLClassLoader 行为
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("运行期加入类路径失败: " + path, e);
        }
        if (roomEnv instanceof URLClassLoader) {
            // URLClassLoader.addURL 是 protected，只能反射调用
            try {
                Method addUrl = URLClassLoader.class.getDeclaredMethod("addURL", URL.class);
                addUrl.setAccessible(true);
                addUrl.invoke(roomEnv, path.toUri().toURL());
                classPath.add(path);
            } catch (ReflectiveOperationException | IOException e) {
                throw new IllegalStateException("运行期加入类路径失败: " + path, e);
            }
        }
    }

    @Override
    public void setAllowedPrefixes(Path path, String... prefixes) {
        // 官方 Knot 用它限制包访问；房间加载器按自己的白名单运行
    }

    @Override
    public void setValidParentClassPath(Collection<Path> paths) {
        // 父类路径由 NewFog 的共享父固定
    }

    @Override
    public EnvType getEnvironmentType() {
        // M07-006：当前仅支持客户端；服务端房间出现前恒为 CLIENT。
        // 未来支持专用服务端时改由计划环境字段注入
        return EnvType.CLIENT;
    }

    @Override
    public boolean isClassLoaded(String name) {
        // 房间加载器没有暴露"是否已定义"的查询；官方仅在 Knot 内部使用
        return false;
    }

    @Override
    public Class<?> loadIntoTarget(String name) throws ClassNotFoundException {
        return Class.forName(name, false, roomEnv);
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        return roomEnv.getResourceAsStream(name);
    }

    @Override
    public ClassLoader getTargetClassLoader() {
        return roomEnv;
    }

    @Override
    public byte[] getClassByteArray(String name, boolean allowFromParent)
            throws IOException {
        String entry = name.replace('.', '/') + ".class";
        try (InputStream in = roomEnv.getResourceAsStream(entry)) {
            if (in == null) {
                throw new IOException("房间类路径里没有 " + entry);
            }
            return in.readAllBytes();
        }
    }

    @Override
    public Manifest getManifest(Path origin) {
        if (origin == null || !Files.isRegularFile(origin)) {
            return null;
        }
        try (ZipFile zip = new ZipFile(origin.toFile())) {
            ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return new Manifest(in);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取清单失败: " + origin, e);
        }
    }

    @Override
    public String getEntrypoint() {
        return entrypoint;
    }

    @Override
    public List<Path> getClassPath() {
        return new ArrayList<>(classPath);
    }

    @Override
    public String toString() {
        return "NewFogFabricRoomLauncher[" + roomEnv + "]";
    }
}
