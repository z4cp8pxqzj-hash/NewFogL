package com.newfogl.loader.model;

/**
 * RoomRequirements - 一个房间的模组要求哪些能力
 *
 * 文档依据：11 号文档 3.1 节（房间与共享层）、03 号文档 10.1 节（沙盒规划）
 *
 * 职责：
 *   · 按各家加载器的公开规范，从 jar 内容判断这个房间需要什么能力
 *   · 只回答"需要什么"，不回答"我们支持不支持"（那是 LoaderProfile 的事）
 *
 * 不负责：
 *   · 判断当前运行时是否具备这些能力（LoaderProfile.canRunInSandbox）
 *   · 加载或改写类（bootstrap 与 sandbox 包负责）
 *
 * 判断依据全部是规范里明写的声明，不猜文件名、不看具体模组：
 *   · mixin：jar 里有 *.mixins.json / *.mixin.json，
 *     或 fabric.mod.json / quilt.mod.json 声明了 "mixins"
 *   · coremod：jar 里有 META-INF/coremods.json
 *   · 注解入口：jar 里有 META-INF/mods.toml 或 META-INF/neoforge.mods.toml
 *     （Forge / NeoForge 靠 @Mod 注解，入口不在清单里）
 *
 * @author NewFogL
 * @since 1.0.0
 */
public final class RoomRequirements {

    /** 需要 Mixin 转换 */
    public final boolean mixin;
    /** 需要 coremod 转换 */
    public final boolean coremod;
    /** 需要按注解找入口（Forge / NeoForge 的 @Mod） */
    public final boolean annotationEntry;

    private RoomRequirements(boolean mixin, boolean coremod, boolean annotationEntry) {
        this.mixin = mixin;
        this.coremod = coremod;
        this.annotationEntry = annotationEntry;
    }

    /**
     * 空要求：没有模组，或者模组都是普通 Fabric 风格入口
     */
    public static final RoomRequirements NONE = new RoomRequirements(false, false, false);

    /**
     * 合并两个要求
     *
     * @param other 另一个要求
     * @return 合并结果（任一为真即为真）
     */
    public RoomRequirements merge(RoomRequirements other) {
        if (other == null) {
            return this;
        }
        return new RoomRequirements(mixin || other.mixin,
                coremod || other.coremod,
                annotationEntry || other.annotationEntry);
    }

    /**
     * 是否需要任何我们尚未具备的转换能力
     *
     * @return 需要 mixin 或 coremod 时返回 true
     */
    public boolean needsTransformation() {
        return mixin || coremod;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (mixin) {
            sb.append("mixin ");
        }
        if (coremod) {
            sb.append("coremod ");
        }
        if (annotationEntry) {
            sb.append("注解入口 ");
        }
        return sb.length() == 0 ? "无特殊要求" : sb.toString().trim();
    }

    /**
     * 扫描一个房间目录，汇总结论
     *
     * @param roomDir 房间目录（mods-deployed\{加载器}）
     * @return 汇总后的要求；目录不存在返回空要求
     */
    public static RoomRequirements scan(java.nio.file.Path roomDir) {
        if (roomDir == null || !java.nio.file.Files.isDirectory(roomDir)) {
            return NONE;
        }

        RoomRequirements total = NONE;
        try (java.util.stream.Stream<java.nio.file.Path> stream =
                     java.nio.file.Files.list(roomDir)) {
            java.util.List<java.nio.file.Path> jars = stream
                    .filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                            .endsWith(".jar"))
                    .collect(java.util.stream.Collectors.toList());
            for (java.nio.file.Path jar : jars) {
                total = total.merge(scanJar(jar));
            }
        } catch (java.io.IOException e) {
            return total;
        }
        return total;
    }

    /**
     * 扫描单个模组 jar
     *
     * @param jar 模组 jar
     * @return 这个模组提出的要求
     */
    private static RoomRequirements scanJar(java.nio.file.Path jar) {
        boolean mixin = false;
        boolean coremod = false;
        boolean annotationEntry = false;

        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.endsWith(".mixins.json") || name.endsWith(".mixin.json")) {
                    mixin = true;
                } else if ("META-INF/coremods.json".equals(name)) {
                    coremod = true;
                } else if ("META-INF/mods.toml".equals(name)
                        || "META-INF/neoforge.mods.toml".equals(name)) {
                    annotationEntry = true;
                }
            }

            // Fabric / Quilt 把 mixin 配置写在清单字段里，配置文件可能任意命名
            mixin |= declaresMixinField(zip, "fabric.mod.json");
            mixin |= declaresMixinField(zip, "quilt.mod.json");

            // 内嵌 jar 同样是这个房间的要求来源：fabric-api 的混入配置
            // 全在 META-INF/jars 的子模块里，只看外层会误判成"不需要 mixin"
            try {
                com.newfogl.loader.jij.NestedJars.Result nested =
                        com.newfogl.loader.jij.NestedJars.load(zip);
                for (com.newfogl.loader.jij.NestedJars.NestedJar child : nested.jars) {
                    for (String name : child.entries.keySet()) {
                        if (name.endsWith(".mixins.json") || name.endsWith(".mixin.json")) {
                            mixin = true;
                        } else if ("META-INF/coremods.json".equals(name)) {
                            coremod = true;
                        } else if ("META-INF/mods.toml".equals(name)
                                || "META-INF/neoforge.mods.toml".equals(name)) {
                            annotationEntry = true;
                        }
                    }
                    byte[] manifest = child.entries.get("fabric.mod.json");
                    if (manifest != null && new String(manifest,
                            java.nio.charset.StandardCharsets.UTF_8).contains("\"mixins\"")) {
                        mixin = true;
                    }
                }
            } catch (java.io.IOException e) {
                // 内嵌 jar 读不开只影响内嵌部分，外层已经识别出的要求必须保留
            }

        } catch (java.io.IOException e) {
            return NONE;
        }

        return new RoomRequirements(mixin, coremod, annotationEntry);
    }

    /**
     * 判断清单里有没有 mixins 字段
     *
     * @param zip  已打开的 jar
     * @param entry 清单条目名
     * @return 声明了返回 true
     */
    private static boolean declaresMixinField(java.util.zip.ZipFile zip, String entry) {
        java.util.zip.ZipEntry manifest = zip.getEntry(entry);
        if (manifest == null) {
            return false;
        }
        try (java.io.InputStream in = zip.getInputStream(manifest)) {
            String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return text.contains("\"mixins\"");
        } catch (java.io.IOException e) {
            return false;
        }
    }
}
