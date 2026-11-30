# 第三方组件与许可声明

本文件列出 NewFogL 所使用的第三方组件及其许可条款。

分发本项目或其编译产物时，请保留本文件与根目录的 `LICENSE`。

> 说明：本文件是项目内的合规备忘，不构成正式法律意见。正式发布或涉及商业化前，建议咨询专业人士。

---

## 一、Qt 6

- **组件**：Qt 6.12.0（本启动器使用 qtbase 模块中的 Qt Core、Qt Gui、Qt Widgets）
- **版权**：Copyright (C) The Qt Company Ltd. and contributors
- **许可**：GNU Lesser General Public License v3.0（LGPLv3）
- **源码获取**：
  - qtbase 单独源码包：https://download.qt.io/official_releases/qt/6.12/6.12.0/submodules/
  - 整套源码包：https://download.qt.io/official_releases/qt/6.12/6.12.0/single/
- **官方许可说明**：https://www.qt.io/licensing
- **LGPLv3 全文**：https://www.gnu.org/licenses/lgpl-3.0.html

### 本项目的授权衔接

NewFogL 自身以 **GNU Affero General Public License v3.0** 发布（见根目录 `LICENSE`），全部源码公开。

LGPLv3 对静态链接提出的核心义务是：让使用者能够替换 Qt 并重新链接（或按 Qt 官方建议，以 LGPL 提供应用程序源码）。对以 AGPL 全开源发布的项目，该义务由"公开本项目完整源码"直接满足；且 LGPL 允许转为 GPL（LGPL 第 2、3 节），AGPLv3 第 13 节允许与 GPLv3 结合，故该组合在授权上成立。

因此本项目可以以 **静态方式**链接 Qt。若将来本项目改为非开源授权分发，则静态链接不再成立——届时需改为动态链接，或采用 Qt 商业授权。

### 履行义务的清单

1. 保留 LGPLv3 全文。
2. 保留 Qt 的版权声明与许可声明（即本文件）。
3. 若修改过 Qt 源码，需一并公开修改部分——**本项目未修改 Qt 源码**。
4. 不得移除 Qt 源码包中自带的许可声明与 `LICENSES/` 目录。

---

## 二、Qt 附加模块的限制（重要）

Qt 的部分**附加模块**在开源授权下是 **GPLv3（不含 LGPL）**，例如 Qt Charts、Qt Data Visualization、Qt CoAP 等。

一旦本项目引入这类模块，**整个项目将受 GPLv3 约束**，不再只是"使用 LGPL 库"的关系。

**本项目当前仅使用 qtbase 中的 Qt Core、Qt Gui、Qt Widgets，三者均为 LGPLv3。**

后续如需引入任何附加模块，请先核对其授权条款，再在本文件中补充条目。

---

## 三、qtbase 内的第三方组件

qtbase 自身打包了若干第三方库，包括但不限于 zlib、libpng、libjpeg-turbo、FreeType、HarfBuzz、PCRE2、SQLite 等，各自采用宽松许可（zlib、MIT、BSD 类）。

它们的许可原文随 Qt 源码一同分发，位于源码包各模块的 `LICENSES/` 目录下，分发时请一并保留。

---

## 四、Minecraft 模组加载器（安装器，独立分发）

以下安装器文件**不内嵌进 exe**，作为独立离线文件分发（见 `docs/03mod加载器开发文档（NewFog）.txt` 第十一部分）。
本项目未修改这些文件：不重打包、不裁减、不替换签名。

### 4.1 Forge

- **组件**：forge-1.20.1-47.4.28-installer.jar
- **版权**：Copyright (C) MinecraftForge contributors
- **许可**：GNU Lesser General Public License v2.1（LGPL-2.1）
- **源码获取**：https://github.com/MinecraftForge/MinecraftForge
- **许可全文**：https://github.com/MinecraftForge/MinecraftForge/blob/1.20.x/LICENSE.txt

### 4.2 NeoForge

- **组件**：forge-1.20.1-47.1.106-installer.jar（NeoForge 1.20.1 使用 net.neoforged:forge 制品）
- **版权**：Copyright (C) NeoForged contributors
- **许可**：GNU Lesser General Public License v2.1（LGPL-2.1）
- **源码获取**：https://github.com/neoforged/NeoForge
- **许可全文**：https://github.com/neoforged/NeoForge/blob/1.20.x/LICENSE.txt

### 4.3 Fabric

- **组件**：fabric-installer-1.1.2.jar（通用安装器，目标版本由 `-mcversion 1.20.1` 指定）
- **Fabric Loader**：0.20.1（由安装器在安装时下载，不随本项目分发）
- **Fabric API**：不在当前分发范围内
- **版权**：Copyright (C) FabricMC contributors
- **许可**：Apache License 2.0
- **源码获取**：https://github.com/FabricMC/fabric-loader
- **许可全文**：https://www.apache.org/licenses/LICENSE-2.0

### 履行义务的清单

1. 随分发物保留 **LGPL-2.1** 与 **Apache-2.0** 的完整许可文本。
2. 保留上述组件的版权声明与名称，不得暗示与 Forge / NeoForge / Fabric 官方存在合作或授权关系。
3. 提供上表中的源码获取地址；本项目**未修改**这些组件，因此无需公开修改后的源码。
4. 注意 Forge / NeoForge 许可对 MCP 数据的再分发限制，不要单独拆出安装器数据再分发。

### 不在本文件范围内的内容

- **Minecraft 游戏本体（client.jar、version json）与 assets**：不随本项目分发，
  由启动器在创建实例或首次启动时从 Mojang 官方源（piston-meta.mojang.com、
  resources.download.minecraft.net）下载，适用 Minecraft 最终用户许可协议（EULA）。
- **Java 运行时**：jre-17.zip / jre-21.zip 由 jlink 生成并内嵌进 exe，许可随所采用的 OpenJDK 发行版而定（通常为 GPLv2 + Classpath Exception），发布时需补充对应说明与源码获取地址。

---

## 五、本项目自身

- **NewFogL**：GNU Affero General Public License v3.0，见根目录 `LICENSE`
- **官网／反馈**：xysxys1001@qq.com

---

## 六、随仓库分发的编译期依赖（JAR）

以下依赖位于 `newfog-loader/lib/`，用于加载器模块的编译与离线自检；
运行期由各加载器安装产物提供同族版本，不随本项目重新分发。

- 组件：SpongePowered Mixin 0.17.5（内含 Mixin 0.8.7）
- 版权：SpongePowered 及其贡献者
- 许可：MIT
- 源码 / 许可全文获取位置：https://github.com/SpongePowered/Mixin

- 组件：ASM 9.5（asm、asm-tree、asm-commons、asm-analysis、asm-util）
- 版权：OW2 及 ASM 贡献者
- 许可：BSD 3-Clause
- 源码 / 许可全文获取位置：https://gitlab.ow2.org/asm/asm

---

## 七、维护约定

新增任何第三方依赖（库、资源、字体、图标等）时，请在本文件中按同样格式补充：

```text
- 组件：名称与版本
- 版权：版权持有方
- 许可：许可名称
- 源码 / 许可全文获取位置：链接
```

并在必要时同步更新根目录 `LICENSE`。
