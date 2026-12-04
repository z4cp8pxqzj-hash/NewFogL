package com.newfogl.loader.scanner;

import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * ForbiddenCompatSelfTest - 缝合怪检测的离线自检
 *
 * 文档依据：03 号文档 6.5 节（ForbiddenCompatChecker 规则）
 *
 * 职责：
 *   · 验证信雅互联（Sinytra Connector）的五种写法都会被写死拦截
 *   · 验证原有的 fabric-api / forge 跨加载器规则仍然生效
 *
 * 不负责：
 *   · 真实模组扫描（由 MetadataScanner 负责）
 *   · 红线抛错流程（由 CrossLoaderChecker 负责）
 *
 * 依赖：
 *   · ForbiddenCompatChecker - 被测对象
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.scanner.ForbiddenCompatSelfTest
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class ForbiddenCompatSelfTest {

    private static int passed;
    private static int failed;

    private ForbiddenCompatSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("newfog-compat-");
        try {
            checkConnector(temp);
            checkCrossLoaderRule();
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 信雅互联的五种命中方式
     *
     * @param temp 临时目录
     * @throws IOException 写测试 jar 失败
     */
    private static void checkConnector(Path temp) throws IOException {
        check("modId 是 sinytra_connector",
                blocked(mod("sinytra_connector", "normal.jar")));
        check("文件名含 sinytra",
                blocked(mod("my_mod", "sinytra-connector-1.0.jar")));
        check("jiJ 内置 forgified-fabric-api",
                blocked(mod("my_mod", "normal.jar", Set.of("forgified-fabric-api"))));
        check("依赖 connector",
                blocked(modWithDep("my_mod", "normal.jar", "connector", LoaderTag.FABRIC)));

        Path jar = temp.resolve("bundled-connector.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("org/sinytra/connector/Connector.class"));
            out.write(new byte[]{0});
            out.closeEntry();
        }
        ModDescriptor withClass = mod("my_mod", "bundled-connector.jar");
        withClass.setJarPath(jar);
        check("jar 内含 org/sinytra 类", blocked(withClass));

        check("普通模组放行", !blocked(mod("sodium", "sodium.jar")));

        // 常见打包方式一律放行：META-INF 下的资源与内嵌 jar 不是 Connector
        check("Fabric 清单 + META-INF/services + 内嵌 jar 放行",
                !blocked(jarWith(temp, "fabric-pack.jar", "fabric.mod.json",
                        "META-INF/MANIFEST.MF", "META-INF/services/java.sql.Driver",
                        "META-INF/jars/lib.jar")));
        check("Forge 清单 + META-INF 资源放行",
                !blocked(jarWith(temp, "forge-pack.jar", "META-INF/mods.toml",
                        "META-INF/MANIFEST.MF", "META-INF/accesstransformer.cfg")));
        check("Forge jarjar 内嵌打包放行",
                !blocked(jarWith(temp, "jarjar-pack.jar", "META-INF/mods.toml",
                        "META-INF/jarjar/metadata.json", "META-INF/jarjar/lib.jar")));
        check("只有 META-INF 的库 jar 放行",
                !blocked(jarWith(temp, "library.jar", "META-INF/MANIFEST.MF",
                        "META-INF/services/x.Y")));
    }

    /**
     * 构造一个指定目录结构的 jar，并把路径挂到模组上
     *
     * @param temp    临时目录
     * @param name    jar 文件名
     * @param entries 条目名
     * @return 模组描述
     * @throws IOException 写 jar 失败
     */
    private static ModDescriptor jarWith(Path temp, String name, String... entries)
            throws IOException {
        Path jar = temp.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String entry : entries) {
                out.putNextEntry(new ZipEntry(entry));
                out.write(new byte[]{0});
                out.closeEntry();
            }
        }
        ModDescriptor mod = mod("pack_" + name.replace('.', '_'), name);
        mod.setJarPath(jar);
        return mod;
    }

    /**
     * 原有的跨加载器规则
     */
    private static void checkCrossLoaderRule() {
        check("Forge 模组依赖 fabric-api",
                blocked(modWithDep("create", "create.jar", "fabric-api", LoaderTag.FORGE)));
        check("Fabric 模组依赖 forge",
                blocked(modWithDep("mod", "mod.jar", "forge", LoaderTag.FABRIC)));
    }

    /**
     * 构造一个模组
     *
     * @param modId    模组 id
     * @param fileName 文件名
     * @return 描述
     */
    private static ModDescriptor mod(String modId, String fileName) {
        return mod(modId, fileName, Set.of());
    }

    /**
     * 构造一个带 jiJ 模组的模组
     *
     * @param modId    模组 id
     * @param fileName 文件名
     * @param bundled  内置 modId
     * @return 描述
     */
    private static ModDescriptor mod(String modId, String fileName, Set<String> bundled) {
        ModDescriptor mod = new ModDescriptor();
        mod.setModId(modId);
        mod.setJarFileName(fileName);
        mod.setLoaderType(LoaderTag.FABRIC);
        mod.setBundledModIds(bundled);
        return mod;
    }

    /**
     * 构造一个带硬依赖的模组
     *
     * @param modId    模组 id
     * @param fileName 文件名
     * @param depId    依赖 id
     * @param loader   加载器
     * @return 描述
     */
    private static ModDescriptor modWithDep(String modId, String fileName,
                                            String depId, LoaderTag loader) {
        ModDescriptor mod = new ModDescriptor();
        mod.setModId(modId);
        mod.setJarFileName(fileName);
        mod.setLoaderType(loader);
        mod.setBundledModIds(Set.of());
        mod.setHardDeps(List.of(new Dependency(depId, "*", true, "BOTH")));
        mod.setSoftDeps(List.of());
        return mod;
    }

    /**
     * 是否被拦截
     *
     * @param mod 模组
     * @return 有原因返回 true
     */
    private static boolean blocked(ModDescriptor mod) {
        return ForbiddenCompatChecker.check(mod) != null;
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
        try (Stream<Path> stream = Files.walk(dir)) {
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
