#pragma once

#include <QString>
#include <QColor>

/**
 * NFTheme.h - 全局配色中枢
 *
 * 职责：
 *   · 集中登记界面用到的全部颜色，任何一处改色只动本文件
 *   · 提供 styleSheet() 把 QSS 模板里的 @占位符换成真实色值
 *   · 提供 scrollbarHandle() 供自绘滚动条取带透明度的滑块色
 *
 * 不负责：
 *   · 不参与任何布局与控件创建
 *   · 不做主题切换（当前仅一套"轻度做旧"配色）
 *
 * 依赖：
 *   · QtGui（QString / QColor）—— 仅做字符串拼接与取色
 *
 * 被依赖：
 *   · src/ui 下的全部控件与页面
 *
 * 文档依据：05补充文档-0（命名规范）
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NFTheme {

// ======================== 主色系 ========================
inline constexpr const char* kAccent      = "#457AD5";  // 主色（品牌蓝做旧）
inline constexpr const char* kAccentHover = "#5084D9";  // 主色·悬停
inline constexpr const char* kAccentPress = "#3A6AB4";  // 主色·按下

// ======================== 警示 / 强调 ========================
inline constexpr const char* kDanger     = "#A8322B";  // 危险红
inline constexpr const char* kCloseHover = "#CF323F";  // 关闭钮悬停红
inline constexpr const char* kIndustry   = "#CF812F";  // 工业橙

// ======================== 声明 / 风险提示区域 ========================
inline constexpr const char* kWarnBg     = "#FBE9E5";  // 声明区底色（淡红）
inline constexpr const char* kWarnBorder = "#B03A2E";  // 声明区描边（警示红）
inline constexpr const char* kWarnText   = "#8E2318";  // 声明区标题（深红）

// ======================== 选中 / 提示 ========================
inline constexpr const char* kSelectBg  = "#E8EAEE";  // 列表选中底
inline constexpr const char* kNavSelBg  = "#EBEEF2";  // 导航选中底
inline constexpr const char* kTipBg     = "#F7F2EA";  // 提示条底
inline constexpr const char* kTipBorder = "#DFD2BC";  // 提示条描边

// ======================== 底色 ========================
inline constexpr const char* kBgPage            = "#F3F4F6";  // 页面底、动画幕布
inline constexpr const char* kBgPanel           = "#FFFFFF";  // 卡片、面板、顶栏
inline constexpr const char* kBgInput           = "#F8F9FA";  // 输入框、日志框
inline constexpr const char* kBgControl         = "#F5F5F5";  // 普通按钮底、列表悬停底
inline constexpr const char* kBgControlHover    = "#EDEDED";  // 按钮悬停底
inline constexpr const char* kBgControlPress    = "#E2E2E2";  // 按钮按下底
inline constexpr const char* kBgDisabled        = "#F7F7F7";  // 禁用底
inline constexpr const char* kBgPillIdle        = "#F0F0F0";  // 登录胶囊未选中底
inline constexpr const char* kBgDangerPress     = "#F2E3E3";  // 危险钮按下底
inline constexpr const char* kBgDangerHover     = "#F7EDED";  // 危险钮悬停底
inline constexpr const char* kBgDangerSoftPress = "#FFEBEB";  // 清除钮按下底
inline constexpr const char* kSidebarBg         = "rgba(255, 255, 255, 0.72)";  // 侧边栏半透明
inline constexpr const char* kLogBg             = "rgba(255, 255, 255, 0.60)";  // 日志面板半透明
inline constexpr const char* kLogAreaBg         = "rgba(255, 255, 255, 0.45)";  // 日志文本区更透
inline constexpr const char* kLaunchPanelBg     = "rgba(255, 255, 255, 0.50)";  // 启动状态条半透明
// ======================== 描边 ========================
inline constexpr const char* kBorderSoft         = "#EAEAEA";  // 面板、卡片、分隔线
inline constexpr const char* kBorderInput        = "#D0D0D0";  // 输入框边、主容器边
inline constexpr const char* kBorderControl      = "#9A9A9A";  // 普通按钮常态边
inline constexpr const char* kBorderControlHover = "#5A5A5A";  // 普通按钮悬停边
inline constexpr const char* kBorderOutline      = "#4A4A4A";  // 描边按钮常态边
inline constexpr const char* kBorderOutlineHover = "#2B2B2B";  // 描边按钮悬停边
inline constexpr const char* kBorderDisabled     = "#D5D5D5";  // 禁用态边
inline constexpr const char* kBorderDangerSoft   = "#DFB1B1";  // 危险悬停的淡红边
inline constexpr const char* kBorderSwitchOff    = "#D0D0D0";  // 开关关闭态胶囊

// ======================== 文字 ========================
inline constexpr const char* kTextPrimary   = "#333333";  // 正文、标题
inline constexpr const char* kTextStrong    = "#1F1F1F";  // 按钮文字、对话框正文
inline constexpr const char* kTextSecondary = "#666666";  // 描述文字、对话框标签
inline constexpr const char* kTextMuted     = "#999999";  // 次要说明、计数
inline constexpr const char* kTextDisabled  = "#A8A8A8";  // 禁用文字
inline constexpr const char* kTextOnAccent  = "#FFFFFF";  // 彩底上的白字

// ======================== 其它 ========================
inline constexpr const char* kScrollbarHandle      = "#B4B4B4";  // 滚动条滑块基色
inline constexpr int         kScrollbarHandleAlpha = 150;        // 滚动条滑块透明度
inline constexpr const char* kOverlayWhite = "rgba(255, 255, 255, 0.2)";  // 标题栏按钮悬停白罩
inline constexpr const char* kOverlayBlue  = "rgba(69, 122, 213, 0.10)";  // 拖拽提示层
inline constexpr const char* kTitleFrom    = "#CF812F";  // 标题栏渐变起点
inline constexpr const char* kTitleMid     = "#D56E4D";  // 标题栏渐变中点
inline constexpr const char* kTitleTo      = "#C5BB9A";  // 标题栏渐变终点

/**
 * styleSheet - 把 QSS 模板里的 @占位符替换成对应色值
 *
 * @param tmpl 含 @accent / @borderSoft 等占位符的 QSS 文本
 * @return 可直接 setStyleSheet 的成品
 */
QString styleSheet(QString tmpl);

/**
 * scrollbarHandle - 取得带透明度的滚动条滑块颜色
 *
 * @return 滑块色（基色 B4B4B4 + alpha 150）
 */
QColor scrollbarHandle();

}  // namespace NFTheme