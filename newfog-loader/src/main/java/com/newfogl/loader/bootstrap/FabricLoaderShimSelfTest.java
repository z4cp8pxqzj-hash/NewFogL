package com.newfogl.loader.bootstrap;

import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * FabricLoaderShimSelfTest - FabricLoader 替身的离线自检
 *
 * 职责：
 *   · 验证 getGameDir / getConfigDir 指向实例工作目录
 *   · 验证 getModContainer 返回带真实 jar 根的容器，findPath 能读 jar 内资源
 *   · 验证 fabricloader 版本伪装
 *   · 验证入口点登记、实例回填与重复查询返回同一对象
 *
 * 不负责：
 *   · 真正启动游戏
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.bootstrap.FabricLoaderShimSelfTest
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricLoaderShimSelfTest {

    private static int passed;
    private static int failed;

    private FabricLoaderShimSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("newfog-fabric-shim-");
        try {
            Path gameDir = temp.resolve("versions").resolve("ShimTest");
            Files.createDirectories(gameDir);

            Path jar = temp.resolve("shimprobe.jar");
            writeProbeJar(jar);

            ModContainer probe = ShimMods.container(
                    "shimprobe", "1.0.0", "Shim Probe", jar);
            ModContainer loader = ShimMods.container(
                    "fabricloader", "0.20.1", "Fabric Loader", null);

            FabricLoader loaderApi = FabricLoader.getInstance();
            loaderApi.newfoglRegister(gameDir, List.of(probe, loader));

            check("getGameDir 指向实例目录",
                    loaderApi.getGameDir().equals(gameDir.toAbsolutePath().normalize()));
            check("getConfigDir 指向实例 config 且已创建",
                    loaderApi.getConfigDir().equals(
                            gameDir.toAbsolutePath().normalize().resolve("config"))
                            && Files.isDirectory(loaderApi.getConfigDir()));

            Optional<ModContainer> found = loaderApi.getModContainer("shimprobe");
            check("getModContainer 返回容器", found.isPresent());
            check("容器根路径是沙盒内的真实 jar",
                    found.isPresent()
                            && found.get().getRootPaths().size() == 1
                            && found.get().getRootPaths().get(0).equals(
                                    jar.toAbsolutePath().normalize()));
            check("findPath 能读到 jar 内资源",
                    found.isPresent()
                            && found.get().findPath("assets/shimprobe.txt").isPresent());

            check("fabricloader 版本伪装为 0.20.1",
                    loaderApi.isModLoaded("fabricloader")
                            && "0.20.1".equals(loaderApi
                                    .getModContainer("fabricloader").get()
                                    .getMetadata().getVersion().getFriendlyString()));

            loaderApi.newfoglRegisterEntrypoint(
                    "main", ProbeEntrypoint.class.getName(),
                    FabricLoaderShimSelfTest.class.getClassLoader(), probe);

            List<EntrypointContainer<Runnable>> containers =
                    loaderApi.getEntrypointContainers("main", Runnable.class);
            check("getEntrypointContainers 路由到已登记入口",
                    containers.size() == 1
                            && containers.get(0).getProvider() == probe);

            Runnable first = loaderApi.getEntrypoints("main", Runnable.class).get(0);
            Runnable second = loaderApi.getEntrypoints("main", Runnable.class).get(0);
            check("重复查询返回同一个入口实例", first == second);

            ProbeEntrypoint injected = new ProbeEntrypoint();
            loaderApi.newfoglRegisterEntrypointInstance(
                    "main", ProbeEntrypoint.class.getName(), injected);
            check("已初始化实例会回填到入口容器",
                    loaderApi.getEntrypoints("main", Runnable.class).get(0) == injected);

            boolean gameInstanceSafe;
            try {
                gameInstanceSafe = loaderApi.getGameInstance() == null;
            } catch (Throwable t) {
                gameInstanceSafe = false;
            }
            check("无游戏类时 getGameInstance 安全返回 null", gameInstanceSafe);
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 测试入口：只需要能被实例化并当作 Runnable
     */
    public static final class ProbeEntrypoint implements Runnable {

        @Override
        public void run() {
            // 自检不执行初始化逻辑
        }
    }

    /**
     * 写一个带资源的测试 jar
     *
     * @param jar 目标文件
     * @throws IOException 写入失败
     */
    private static void writeProbeJar(Path jar) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("assets/shimprobe.txt"));
            out.write("probe".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    /**
     * 记录一条断言
     *
     * @param message 描述
     * @param ok      是否通过
     */
    private static void check(String message, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[通过] " + message);
        } else {
            failed++;
            System.out.println("[失败] " + message);
        }
    }

    /**
     * 删除临时目录
     *
     * @param dir 目录
     */
    private static void deleteTree(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响结论
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }
}
