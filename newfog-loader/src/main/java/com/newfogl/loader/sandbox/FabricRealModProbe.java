package com.newfogl.loader.sandbox;

import com.newfogl.loader.approval.NamespaceMapper;
import com.newfogl.loader.approval.PreTransformer;
import com.newfogl.loader.bootstrap.mapping.IntermediaryToOfficialMappings;
import com.newfogl.loader.bootstrap.mapping.NewFogClassRemapper;
import com.newfogl.loader.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * FabricRealModProbe - 用真实模组验证 Fabric 简单路线的类加载
 *
 * 文档依据：11 号文档 3.5 节（预转换）、3.8 节（命名空间统一）、
 *           03 号文档 10.2 节（共享父与环境加载器）
 *
 * 职责：
 *   · 用真实映射链把传入的模组 jar 预转换成 SRG
 *   · 建共享父（srg jar）+ 环境加载器（全部转换产物）
 *   · 逐个加载 fabric.mod.json 声明的入口类，统计成功/失败与原因
 *
 * 不负责：
 *   · 实例化入口（会触发注册与静态副作用）
 *   · 启动游戏
 *
 * 依赖：
 *   · IntermediaryToOfficialMappings / PreTransformer - 转换
 *   · NewFogSharedClassLoader / NewFogEnvironmentClassLoader - 加载
 *
 * 被依赖：
 *   · 无（离线诊断，由人工调用 main）
 *
 * 用法：
 *   java -cp "newfog-loader\build\classes" \
 *        com.newfogl.loader.sandbox.FabricRealModProbe \
 *        &lt;intermediary jar&gt; &lt;libraries 目录&gt; &lt;srg jar&gt; &lt;模组 jar...&gt;
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class FabricRealModProbe {

    private FabricRealModProbe() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.out.println("用法: FabricRealModProbe "
                    + "<intermediary jar> <libraries 目录> <srg jar> <模组 jar...>");
            System.exit(1);
        }
        Path intermediaryJar = Path.of(args[0]);
        Path librariesDir = Path.of(args[1]);
        Path srgJar = Path.of(args[2]);
        List<Path> mods = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            if (Files.isRegularFile(jar)) {
                mods.add(jar);
            }
        }

        IntermediaryToOfficialMappings chain =
                IntermediaryToOfficialMappings.load(intermediaryJar, librariesDir);
        NewFogClassRemapper remapper = new NewFogClassRemapper(chain);
        NamespaceMapper mapper = new NamespaceMapper(chain, null);

        Path temp = Files.createTempDirectory("newfog-probe-");
        try {
            List<Path> transformed = new ArrayList<>();
            int jars = 0;
            for (Path mod : mods) {
                Path out = temp.resolve(jars + "-" + mod.getFileName());
                try {
                    PreTransformer.transformJar(mod, out, remapper, mapper);
                    transformed.add(out);
                    jars++;
                } catch (IOException | RuntimeException e) {
                    System.out.println("[警告] 预转换失败: " + mod.getFileName()
                            + "，" + e.getMessage());
                }
            }
            System.out.println("[规模] 模组 " + mods.size() + " 个，成功转换 " + jars + " 个");

            NewFogSharedClassLoader shared = new NewFogSharedClassLoader(
                    "NewFogSharedClassLoader-Probe",
                    new java.net.URL[]{srgJar.toUri().toURL()},
                    FabricRealModProbe.class.getClassLoader(), null);
            java.net.URL[] urls = new java.net.URL[transformed.size()];
            for (int i = 0; i < transformed.size(); i++) {
                urls[i] = transformed.get(i).toUri().toURL();
            }
            NewFogEnvironmentClassLoader env = new NewFogEnvironmentClassLoader(
                    "NewFogSandboxClassLoader-Fabric-Probe", urls, shared, null);

            int withEntry = 0;
            int entryClasses = 0;
            int loaded = 0;
            List<String> failures = new ArrayList<>();
            for (Path mod : mods) {
                List<String> entries = readEntrypoints(mod);
                if (entries.isEmpty()) {
                    continue;
                }
                withEntry++;
                for (String name : entries) {
                    entryClasses++;
                    try {
                        env.loadClass(name);
                        loaded++;
                    } catch (Throwable t) {
                        if (failures.size() < 10) {
                            failures.add(mod.getFileName() + " → " + name
                                    + "：" + t.getClass().getSimpleName()
                                    + (t.getMessage() == null ? "" : "（" + t.getMessage() + "）"));
                        }
                    }
                }
            }

            System.out.println("[入口] 有入口的模组 " + withEntry + " 个，入口类 "
                    + entryClasses + " 个，加载成功 " + loaded + " 个，失败 "
                    + (entryClasses - loaded) + " 个");
            for (String failure : failures) {
                System.out.println("        失败: " + failure);
            }
        } finally {
            deleteTree(temp);
        }
    }

    /**
     * 读 fabric.mod.json 的 entrypoints
     *
     * @param jar 模组 jar
     * @return 入口类名列表
     */
    private static List<String> readEntrypoints(Path jar) {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("fabric.mod.json");
            if (entry == null) {
                return names;
            }
            String text;
            try (InputStream in = zip.getInputStream(entry)) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            Map<String, Object> root = Json.asObject(Json.parse(text));
            Map<String, Object> points = Json.object(root, "entrypoints");
            for (Map.Entry<String, Object> group : points.entrySet()) {
                // 只探测 NewFog 真正会执行的组：main / client / preLaunch。
                // modmenu / jade / jei 这类由对应前置模组自己加载，不能算失败
                String key = group.getKey().toLowerCase(java.util.Locale.ROOT);
                if (!"main".equals(key) && !"client".equals(key)
                        && !"prelaunch".equals(key)) {
                    continue;
                }
                Object value = group.getValue();
                if (!(value instanceof List)) {
                    continue;
                }
                for (Object item : (List<?>) value) {
                    String name = item instanceof String
                            ? (String) item
                            : Json.string(Json.asObject(item), "value", "");
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            // 清单坏了由扫描阶段负责，这里只跳过
        }
        return names;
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
