package net.fabricmc.loader.api;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * FabricLoader - 加载器实例接口
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.FabricLoader 同名同签名
 *   · 提供模组最常用的一组只读查询：游戏目录、配置目录、已加载模组
 *   · 由 GameBootstrap 在发现阶段注入真实数据
 *
 * 不负责：
 *   · 模组发现与实例化（由 ModDiscovery 负责）
 *   · 模组解析、依赖树、Mixin 装载（沙盒模式不做）
 *
 * 为什么必须是 interface：
 *   · 官方 FabricLoader 是接口，模组字节码用 invokeinterface 调用
 *   · 如果替身是 class，JVM 会抛 IncompatibleClassChangeError
 *   · 房间类路径里可能带官方 fabric-loader，只有接口 + 父优先
 *     才能保证模组拿到的是注入了容器的这一个实现
 *
 * 说明：
 *   · 单例，getInstance 与官方行为一致
 *   · newfoglRegister 是内部扩展，官方接口没有，模组不会调用
 *
 * @author NewFogL
 * @since 1.0.0
 */
public interface FabricLoader {

    /**
     * 取单例
     *
     * @return 唯一实例
     */
    static FabricLoader getInstance() {
        return NewFogFabricLoader.INSTANCE;
    }

    /**
     * 游戏根目录
     *
     * @return 目录路径
     */
    Path getGameDir();

    /**
     * 游戏根目录（旧版接口，老模组还在用）
     *
     * @return 目录
     */
    File getGameDirAsFile();

    /**
     * 游戏根目录（官方 0.15+ 名字）
     *
     * @return 目录
     */
    File getGameDirectory();

    /**
     * 配置目录（官方 0.15+ 名字）
     *
     * @return 目录
     */
    File getConfigDirectory();

    /**
     * 原始游戏版本字符串
     *
     * @return 例如 1.20.1
     */
    String getRawGameVersion();

    /**
     * 原始启动参数
     *
     * 说明：沙盒路径不保存原始启动参数，返回空数组；
     * 这是明确的"没有"，不是猜出来的参数
     *
     * @param hideRealArgs 是否隐藏真实参数（官方语义）
     * @return 参数数组
     */
    String[] getLaunchArguments(boolean hideRealArgs);

    /**
     * 共享对象表
     *
     * @return 进程内共享表
     */
    ObjectShare getObjectShare();

    /**
     * 名字空间映射查询
     *
     * @return 映射查询器
     */
    MappingResolver getMappingResolver();

    /**
     * 配置目录
     *
     * @return {游戏根}/config
     */
    Path getConfigDir();

    /**
     * 运行环境类型
     *
     * @return 客户端固定返回 CLIENT
     */
    EnvType getEnvironmentType();

    /**
     * 是否开发环境
     *
     * @return 沙盒模式下恒为 false
     */
    boolean isDevelopmentEnvironment();

    /**
     * 模组是否已加载
     *
     * @param id 模组 id
     * @return 已加载返回 true
     */
    boolean isModLoaded(String id);

    /**
     * 取模组容器
     *
     * @param id 模组 id
     * @return 存在时返回 Optional 包装的容器
     */
    Optional<ModContainer> getModContainer(String id);

    /**
     * 取全部已加载模组
     *
     * @return 只读集合
     */
    Collection<ModContainer> getAllMods();

    /**
     * 取全部模组容器（列表形态）
     *
     * @return 容器列表副本
     */
    default List<ModContainer> getModContainers() {
        return new ArrayList<>(getAllMods());
    }

    /**
     * 取游戏实例
     *
     * @return 已创建的 Minecraft 实例；游戏尚未构造时返回 null
     *
     * 说明：
     *   · 官方接口允许在游戏初始化前返回 null
     *   · 这里通过反射查找客户端单例，拿到后缓存，不伪造对象
     */
    Object getGameInstance();

    /**
     * 取入口点容器
     *
     * @param key             入口键，例如 main / client
     * @param entrypointClass 入口接口
     * @param <T>             入口类型
     * @return 入口容器列表
     */
    <T> List<EntrypointContainer<T>> getEntrypointContainers(
            String key, Class<T> entrypointClass);

    /**
     * 取入口实例
     *
     * @param key             入口键，例如 main / client
     * @param entrypointClass 入口接口
     * @param <T>             入口类型
     * @return 入口实例列表
     */
    <T> List<T> getEntrypoints(String key, Class<T> entrypointClass);

    /**
     * 依次调用某个入口键的全部入口
     *
     * @param key             入口键
     * @param entrypointClass 入口接口
     * @param consumer        调用器
     * @param <T>             入口类型
     */
    <T> void invokeEntrypoints(String key, Class<T> entrypointClass,
                               Consumer<? super T> consumer);

    /**
     * 登记一条入口点
     *
     * 由 GameBootstrap 在模组初始化前调用；入口实例由 ModDiscovery 创建后
     * 通过 {@link #newfoglRegisterEntrypointInstance} 回填，保证模组通过
     * getEntrypoints 拿到的是同一个已初始化对象
     *
     * @param key       入口键
     * @param className 入口类名
     * @param loader    入口所属沙盒的类加载器
     * @param provider  提供入口的模组容器
     */
    void newfoglRegisterEntrypoint(String key, String className,
                                   ClassLoader loader, ModContainer provider);

    /**
     * 回填已创建的入口实例
     *
     * @param key       入口键
     * @param className 入口类名
     * @param instance  已初始化实例；null 时不记录
     */
    void newfoglRegisterEntrypointInstance(String key, String className,
                                           Object instance);

    /**
     * 发现阶段结束后注入真实数据
     *
     * 由 GameBootstrap 调用，必须在任何模组入口被实例化之前完成，
     * 否则模组在初始化阶段查不到自己的容器
     *
     * @param gameDir    游戏根目录
     * @param containers 已发现的模组容器
     */
    void newfoglRegister(Path gameDir, Collection<ModContainer> containers);

    /**
     * 全量注册入口（M07-009）
     *
     * 与两参版本一致，另注入沙盒计划声明的游戏版本；
     * gameVersion 为 null / 空时维持默认
     *
     * @param gameDir     游戏目录
     * @param containers  模组容器
     * @param gameVersion 游戏版本，可空
     */
    default void newfoglRegister(Path gameDir, Collection<ModContainer> containers,
                                 String gameVersion) {
        newfoglRegister(gameDir, containers);
    }

    /**
     * 安装名字空间映射查询器
     *
     * 由 GameBootstrap 在映射表载入后调用；未安装时查询器按
     * "运行时即官方名"处理类名，成员名查询会明确抛错
     *
     * @param resolver 映射查询器
     */
    void newfoglRegisterMappingResolver(MappingResolver resolver);
}
