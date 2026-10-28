package net.fabricmc.loader.api;

import net.fabricmc.api.EnvType;

import java.io.File;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * FabricLoader - 加载器实例
 *
 * 文档依据：03 号文档（mod加载器开发文档）11.2 节
 *
 * 职责：
 *   · 与 fabric-loader 的 net.fabricmc.loader.api.FabricLoader 同名同入口
 *   · 提供模组最常用的一组只读查询：游戏目录、配置目录、已加载模组
 *   · 由 GameBootstrap 在发现阶段注入真实数据
 *
 * 不负责：
 *   · 模组发现与实例化（由 ModDiscovery 负责）
 *   · 模组解析、依赖树、Mixin 装载（沙盒模式不做）
 *
 * 说明：
 *   · 单例，getInstance 与官方行为一致
 *   · 只补齐常用方法，缺失的方法在模组调用时会抛 NoSuchMethodError，
 *     这类失败会被 ModDiscovery 捕获并写进日志，不会拖垮游戏进程
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricLoader {

    private static final FabricLoader INSTANCE = new FabricLoader();

    /** modId → 模组容器，注入后只读 */
    private final Map<String, ModContainer> mods = new LinkedHashMap<>();

    private Path gameDir = Path.of(".");
    private EnvType envType = EnvType.CLIENT;

    private FabricLoader() {
    }

    /**
     * 取单例
     *
     * @return 唯一实例
     */
    public static FabricLoader getInstance() {
        return INSTANCE;
    }

    /**
     * 游戏根目录
     *
     * @return 目录路径
     */
    public Path getGameDir() {
        return gameDir;
    }

    /**
     * 游戏根目录（旧版接口，老模组还在用）
     *
     * @return 目录
     */
    public File getGameDirAsFile() {
        return gameDir.toFile();
    }

    /**
     * 配置目录
     *
     * @return {游戏根}/config
     */
    public Path getConfigDir() {
        return gameDir.resolve("config");
    }

    /**
     * 运行环境类型
     *
     * @return 客户端固定返回 CLIENT
     */
    public EnvType getEnvironmentType() {
        return envType;
    }

    /**
     * 是否开发环境
     *
     * @return 沙盒模式下恒为 false
     */
    public boolean isDevelopmentEnvironment() {
        return false;
    }

    /**
     * 模组是否已加载
     *
     * @param id 模组 id
     * @return 已加载返回 true
     */
    public boolean isModLoaded(String id) {
        return id != null && mods.containsKey(id);
    }

    /**
     * 取模组容器
     *
     * @param id 模组 id
     * @return 存在时返回 Optional 包装的容器
     */
    public Optional<ModContainer> getModContainer(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mods.get(id));
    }

    /**
     * 取全部已加载模组
     *
     * @return 只读集合
     */
    public Collection<ModContainer> getAllMods() {
        return Collections.unmodifiableCollection(mods.values());
    }

    /**
     * 发现阶段结束后注入真实数据
     *
     * 由 GameBootstrap 调用，必须在任何模组入口被实例化之前完成，
     * 否则模组在初始化阶段查不到自己的容器
     *
     * @param gameDir    游戏根目录
     * @param containers 已发现的模组容器
     */
    public synchronized void newfoglRegister(Path gameDir, Collection<ModContainer> containers) {
        if (gameDir != null) {
            this.gameDir = gameDir;
        }
        if (containers == null) {
            return;
        }
        for (ModContainer container : containers) {
            String id = container.getMetadata().getId();
            if (id != null && !id.isEmpty()) {
                mods.put(id, container);
            }
        }
    }
}
