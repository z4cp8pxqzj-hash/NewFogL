package com.newfogl.loader.scanner;

import com.newfogl.loader.log.NewFogLogger;
import com.newfogl.loader.model.Dependency;
import com.newfogl.loader.model.LoaderTag;
import com.newfogl.loader.model.ModDescriptor;
import com.newfogl.loader.preflight.CrossLoaderChecker;
import com.newfogl.loader.preflight.DependencyChecker;
import com.newfogl.loader.preflight.DuplicateChecker;
import com.newfogl.loader.preflight.FatalArbitrationError;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * UniversalJarSelfTest - 通用包"只进一个房间"的离线自检
 *
 * 文档依据：11 号文档 3.11 节（入口按最大兼容性）、03 号文档 6.2 节
 *
 * 职责：
 *   · 验证多清单 jar 只产出一份描述（不会同时进三家房间）
 *   · 验证选择顺序：Fabric 入口 > Fabric 依赖 > forge/neoforge 依赖 > 默认宿主
 *   · 验证不同 jar 的同 modId 跨加载器仍然按红线拦截
 *
 * 不负责：
 *   · 真正部署与启动
 *
 * 依赖：
 *   · LoaderDetector / UniversalRoomChooser / MetadataScanner - 被测对象
 *   · DuplicateChecker - 验证重复规则
 *
 * 被依赖：
 *   · 无（离线自检，由人工或 CI 调用 main）
 *
 * 用法：
 *   java -cp newfog-loader\build\classes \
 *        com.newfogl.loader.scanner.UniversalJarSelfTest
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class UniversalJarSelfTest {

    private static int passed;
    private static int failed;

    private UniversalJarSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("newfog-universal-");
        try {
            Path mods = temp.resolve("mods");
            Files.createDirectories(mods);

            Path withEntry = mods.resolve("i18nupdatemod.jar");
            // 入口类必须真的在 jar 里，否则选择器会判定 Fabric 清单不可用
            writeJar(withEntry,
                    "fabric.mod.json", "{\"id\":\"i18nupdatemod\",\"version\":\"1.0.0\","
                            + "\"entrypoints\":{\"main\":[\"a.b.Entry\"]}}",
                    "a/b/Entry.class", "stub",
                    "META-INF/mods.toml", forgeManifest("i18nupdatemod", "forge"));

            check("多清单被识别", LoaderDetector.detectAll(withEntry).size() == 2);
            UniversalRoomChooser.Decision entryChoice =
                    UniversalRoomChooser.choose(withEntry, LoaderDetector.detectAll(withEntry));
            check("有 Fabric 入口时选 FABRIC",
                    entryChoice.loader == LoaderTag.FABRIC);

            Path noSignal = temp.resolve("no-signal.jar");
            writeJar(noSignal,
                    "fabric.mod.json", "{\"id\":\"x\",\"version\":\"1.0.0\"}",
                    "META-INF/mods.toml", forgeManifest("x", null));
            UniversalRoomChooser.Decision fallback =
                    UniversalRoomChooser.choose(noSignal, LoaderDetector.detectAll(noSignal));
            // 双清单但 Fabric 入口不可用：优先 Forge 原生房间，避免塞进 Fabric
            check("双清单无 Fabric 入口时落到 FORGE",
                    fallback.loader == LoaderTag.FORGE);

            Path forgeDep = temp.resolve("forge-dep.jar");
            writeJar(forgeDep,
                    "fabric.mod.json", "{\"id\":\"y\",\"version\":\"1.0.0\"}",
                    "META-INF/mods.toml", forgeManifest("y", "forge"));
            UniversalRoomChooser.Decision forgeChoice =
                    UniversalRoomChooser.choose(forgeDep, LoaderDetector.detectAll(forgeDep));
            check("依赖 forge 时选 FORGE", forgeChoice.loader == LoaderTag.FORGE);

            // NeoForge 专属清单：绝不能被降级成 Forge
            Path neoMeta = temp.resolve("neo-meta.jar");
            writeJar(neoMeta,
                    "META-INF/neoforge.mods.toml",
                    forgeManifest("neomod", "neoforge"));
            check("neoforge.mods.toml 判为 NEOFORGE",
                    LoaderDetector.detect(neoMeta) == LoaderTag.NEOFORGE);
            check("NeoForge jar 不会被同时标成 FORGE",
                    !LoaderDetector.detectAll(neoMeta).contains(LoaderTag.FORGE));

            // 只有普通 mods.toml 时，靠 modId="neoforge" 这个特征识别
            Path neoDep = temp.resolve("neo-dep.jar");
            writeJar(neoDep,
                    "META-INF/mods.toml",
                    forgeManifest("neomod2", "neoforge"));
            check("mods.toml 声明 neoforge 时判为 NEOFORGE",
                    LoaderDetector.detect(neoDep) == LoaderTag.NEOFORGE);

            // 纯 Forge 前置塞给 NeoForge 模组 → 红线拦截
            ModDescriptor neoMod = new ModDescriptor();
            neoMod.setJarFileName("neo-mod.jar");
            neoMod.setModId("neomod");
            neoMod.setLoaderType(LoaderTag.NEOFORGE);
            neoMod.getHardDeps().add(
                    new Dependency("forge", "[47,)", true, "BOTH"));

            ModDescriptor forgeLib = new ModDescriptor();
            forgeLib.setJarFileName("forge-lib.jar");
            forgeLib.setModId("forge");
            forgeLib.setLoaderType(LoaderTag.FORGE);

            NewFogLogger crossLogger = new NewFogLogger(temp.resolve("cross.log"));
            boolean crossBlocked = false;
            try {
                CrossLoaderChecker.check(List.of(neoMod, forgeLib), crossLogger);
            } catch (FatalArbitrationError e) {
                crossBlocked = true;
            } finally {
                crossLogger.close();
            }
            check("NeoForge 模组依赖 Forge 前置被红线拦截", crossBlocked);

            NewFogLogger logger = new NewFogLogger(temp.resolve("scan.log"));
            List<ModDescriptor> scanned = new MetadataScanner(logger).scan(mods);
            logger.close();
            check("多清单 jar 只产出一份描述", scanned.size() == 1);
            check("唯一描述属于 FABRIC",
                    scanned.size() == 1 && scanned.get(0).getLoaderType() == LoaderTag.FABRIC);

            Path forgeOnly = temp.resolve("forge-clone.jar");
            writeJar(forgeOnly,
                    "fabric.mod.json", "{\"id\":\"i18nupdatemod\",\"version\":\"1.0.0\"}",
                    "META-INF/mods.toml", forgeManifest("i18nupdatemod", "forge"));
            NewFogLogger logger2 = new NewFogLogger(temp.resolve("scan2.log"));
            List<ModDescriptor> second = new MetadataScanner(logger2).scan(temp);
            logger2.close();
            boolean threw = false;
            try {
                DuplicateChecker.check(second);
            } catch (FatalArbitrationError e) {
                threw = true;
            }
            check("不同 jar 跨加载器同 modId 仍被拦截", threw);

            // 兼容别名回归：Forge 模组可声明多个 [[mods]] 块，
            // 第二块是别名（如 polymorph_plus 提供 polymorph），依赖别名的模组应能匹配
            Path aliasDir = temp.resolve("alias-mods");
            Files.createDirectories(aliasDir);
            Path aliasJar = aliasDir.resolve("polymorph_plus.jar");
            writeJar(aliasJar, "META-INF/mods.toml",
                    "modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n"
                            + "[[mods]]\nmodId=\"polymorph_plus\"\nversion=\"1.5.0+1.20.1\"\n"
                            + "[[mods]]\nmodId=\"polymorph\"\nversion=\"0.49.99+1.20.1\"\n");
            Path aliasDep = aliasDir.resolve("polymorphic_delight.jar");
            writeJar(aliasDep, "META-INF/mods.toml",
                    "modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n"
                            + "[[mods]]\nmodId=\"polymorphic_delight\"\nversion=\"1.0.2\"\n"
                            + "[[dependencies.polymorphic_delight]]\n"
                            + "modId=\"polymorph\"\nmandatory=true\nversionRange=\"[0.49.10,)\"\n");

            NewFogLogger aliasLogger = new NewFogLogger(temp.resolve("alias.log"));
            List<ModDescriptor> aliasMods = new MetadataScanner(aliasLogger).scan(aliasDir);
            aliasLogger.close();
            ModDescriptor plus = aliasMods.stream()
                    .filter(m -> "polymorph_plus".equals(m.getModId()))
                    .findFirst()
                    .orElse(null);
            check("多 [[mods]] 块的第二块登记为别名",
                    plus != null && plus.getAliasModIds().contains("polymorph"));

            NewFogLogger aliasCheckLogger = new NewFogLogger(temp.resolve("alias-check.log"));
            boolean aliasBlocked = false;
            try {
                DependencyChecker.check(aliasMods, aliasCheckLogger);
            } catch (Exception e) {
                aliasBlocked = true;
            } finally {
                aliasCheckLogger.close();
            }
            check("依赖兼容别名的模组不再被误拦", !aliasBlocked);
        } finally {
            deleteTree(temp);
        }

        System.out.println(failed == 0
                ? "[结论] 通过（" + passed + " 项）"
                : "[结论] 失败（通过 " + passed + "，失败 " + failed + "）");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 生成 mods.toml 内容
     *
     * @param modId  模组 id
     * @param depId  要声明的依赖 id，可为空
     * @return toml 文本
     */
    private static String forgeManifest(String modId, String depId) {
        StringBuilder sb = new StringBuilder();
        sb.append("modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n");
        sb.append("[[mods]]\nmodId=\"").append(modId).append("\"\nversion=\"1.0.0\"\n");
        if (depId != null) {
            sb.append("[[dependencies.").append(modId).append("]]\n")
                    .append("modId=\"").append(depId).append("\"\n")
                    .append("mandatory=true\nversionRange=\"[47,)\"\n");
        }
        return sb.toString();
    }

    /**
     * 写一个 jar
     *
     * @param jar  目标文件
     * @param pairs 条目名、内容交替
     * @throws IOException 写入失败
     */
    private static void writeJar(Path jar, String... pairs) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                out.putNextEntry(new ZipEntry(pairs[i]));
                out.write(pairs[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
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
