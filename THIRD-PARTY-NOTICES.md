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

## 四、本项目自身

- **NewFogL**：GNU Affero General Public License v3.0，见根目录 `LICENSE`
- **官网／反馈**：xysxys1001@qq.com

---

## 五、维护约定

新增任何第三方依赖（库、资源、字体、图标等）时，请在本文件中按同样格式补充：

```text
- 组件：名称与版本
- 版权：版权持有方
- 许可：许可名称
- 源码 / 许可全文获取位置：链接
```

并在必要时同步更新根目录 `LICENSE`。
