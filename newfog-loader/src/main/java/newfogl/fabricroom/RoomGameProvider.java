package newfogl.fabricroom;

import net.fabricmc.loader.impl.game.GameProvider;
import net.fabricmc.loader.impl.game.patch.GameTransformer;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.metadata.BuiltinModMetadata;
import net.fabricmc.loader.impl.util.Arguments;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * RoomGameProvider - 官方 fabric-loader 的 GameProvider 实现（只做转接）
 *
 * 文档依据：官方 fabric-loader 的 GameProvider 契约
 *
 * 职责：
 *   · 告诉官方加载器：游戏是谁、版本多少、启动目录在哪、内置模组有哪些
 *   · 告诉官方加载器：运行时命名空间是 SRG，模组分发命名空间也是 SRG
 *
 * 不负责：
 *   · 定位游戏 jar、替换主类、解锁类路径（游戏已经在共享父里，由 NewFog 自己拉起）
 *   · 任何模组发现与初始化（那是官方 FabricLoaderImpl 的职责）
 *
 * 说明：
 *   · locateGame 返回 true 表示"游戏已就绪"，官方加载器不需要再找 jar
 *   · getBuiltinTransforms 返回空集：游戏类由共享父按预转换产物的既有流程处理，
 *     不在这一步做官方那套内置改写
 *   · 运行时命名空间固定 SRG：模组在部署期已从 intermediary 预转换到 SRG，
 *     运行时不再做任何重映射
 *
 * @author NewFogL
 * @since 1.0.0
 */
final class RoomGameProvider implements GameProvider {

    private final Path gameDir;
    private final String gameVersion;
    private final String entrypoint;
    private final String[] launchArguments;
    private final Arguments arguments = new Arguments();

    RoomGameProvider(Path gameDir, String gameVersion, String entrypoint,
                     String[] launchArguments) {
        this.gameDir = gameDir;
        this.gameVersion = gameVersion;
        this.entrypoint = entrypoint;
        this.launchArguments = launchArguments == null ? new String[0] : launchArguments.clone();
        this.arguments.parse(this.launchArguments);
    }

    @Override
    public String getGameId() {
        return "minecraft";
    }

    @Override
    public String getGameName() {
        return "Minecraft";
    }

    @Override
    public String getRawGameVersion() {
        return gameVersion;
    }

    @Override
    public String getNormalizedGameVersion() {
        return gameVersion;
    }

    @Override
    public Collection<BuiltinMod> getBuiltinMods() {
        // 只报 minecraft：官方 ModDiscoverer 自己会生成 java 模组，
        // 这里再报一个就会撞 id（Mods share ID with builtin mod java）
        List<BuiltinMod> builtin = new ArrayList<>(1);
        builtin.add(new BuiltinMod(List.of(),
                new BuiltinModMetadata.Builder("minecraft", gameVersion)
                        .setName("Minecraft")
                        .build()));
        return builtin;
    }

    @Override
    public String getEntrypoint() {
        return entrypoint;
    }

    @Override
    public Path getLaunchDirectory() {
        return gameDir;
    }

    @Override
    public boolean requiresUrlClassLoader() {
        // 游戏类与模组类都由 NewFog 的类加载器树提供，不需要官方再建一层
        return false;
    }

    @Override
    public Set<BuiltinTransform> getBuiltinTransforms(String modId) {
        return Set.of();
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean locateGame(FabricLauncher launcher, String[] args) {
        // 游戏已经在共享父类路径上，位置不需要再找
        return true;
    }

    @Override
    public void initialize(FabricLauncher launcher) {
        // 不替换主类入口，也不做官方那套参数解析
    }

    @Override
    public GameTransformer getEntrypointTransformer() {
        // 没有要改的主类入口
        return null;
    }

    @Override
    public void unlockClassPath(FabricLauncher launcher) {
        // 类路径由房间类加载器管理，没有需要打开的门
    }

    @Override
    public void launch(ClassLoader loader) {
        // 游戏由 NewFog 的 GameBootstrap 拉起，这里不重复启动
    }

    @Override
    public Arguments getArguments() {
        return arguments;
    }

    @Override
    public String[] getLaunchArguments(boolean hideRealArgs) {
        return launchArguments.clone();
    }

    @Override
    public String getRuntimeNamespace(String defaultNamespace) {
        return "srg";
    }

    @Override
    public String getDefaultModDistributionNamespace(String defaultNamespace) {
        // 落盘的模组已经是 SRG，和运行时命名空间一致
        return "srg";
    }

    @Override
    public boolean displayCrash(Throwable exception, String context) {
        return false;
    }

    @Override
    public boolean canOpenErrorGui() {
        // 游戏窗口由原版创建，错误弹窗会抢主线程
        return false;
    }

    @Override
    public boolean hasAwtSupport() {
        return true;
    }
}
