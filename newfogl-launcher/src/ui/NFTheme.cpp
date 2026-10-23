#include "NFTheme.h"

/**
 * NFTheme.cpp - 配色中枢的占位符替换实现
 *
 * 职责：
 *   · 按"长名字优先"的顺序替换 QSS 模板里的占位符
 *   · 提供滚动条滑块的带透明度取色
 *
 * 说明：
 *   · @bgControl 是 @bgControlHover / @bgControlPress 的前缀，
 *     @borderControl 是 @borderControlHover 的前缀……
 *     所以务必长名字先替换，否则短名字会把长名字咬掉半截
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NFTheme {

QString styleSheet(QString tmpl) {
    // ---- 主色（长名优先）----
    tmpl.replace("@accentHover", kAccentHover);
    tmpl.replace("@accentPress", kAccentPress);
    tmpl.replace("@accent",      kAccent);

    // ---- 警示 / 强调 ----
    tmpl.replace("@closeHover", kCloseHover);
    tmpl.replace("@industry",   kIndustry);
    tmpl.replace("@danger",     kDanger);

    // ---- 声明 / 风险提示（长名优先）----
    tmpl.replace("@warnBorder", kWarnBorder);
    tmpl.replace("@warnBg",     kWarnBg);
    tmpl.replace("@warnText",   kWarnText);

    // ---- 选中 / 提示 ----
    tmpl.replace("@navSelBg",  kNavSelBg);
    tmpl.replace("@selectBg",  kSelectBg);
    tmpl.replace("@tipBorder", kTipBorder);
    tmpl.replace("@tipBg",     kTipBg);

    // ---- 底色（长名优先）----
    tmpl.replace("@bgControlHover",    kBgControlHover);
    tmpl.replace("@bgControlPress",    kBgControlPress);
    tmpl.replace("@bgControl",         kBgControl);
    tmpl.replace("@bgDangerSoftPress", kBgDangerSoftPress);
    tmpl.replace("@bgDangerHover",     kBgDangerHover);
    tmpl.replace("@bgDangerPress",     kBgDangerPress);
    tmpl.replace("@bgPillIdle",        kBgPillIdle);
    tmpl.replace("@bgDisabled",        kBgDisabled);
    tmpl.replace("@bgPanel",           kBgPanel);
    tmpl.replace("@sidebarBg",         kSidebarBg);
    tmpl.replace("@logBg",             kLogBg);
    tmpl.replace("@logAreaBg",         kLogAreaBg);
    tmpl.replace("@launchPanelBg",     kLaunchPanelBg);
    tmpl.replace("@bgInput",           kBgInput);
    tmpl.replace("@bgPage",            kBgPage);

    // ---- 描边（长名优先）----
    tmpl.replace("@borderControlHover", kBorderControlHover);
    tmpl.replace("@borderControl",      kBorderControl);
    tmpl.replace("@borderOutlineHover", kBorderOutlineHover);
    tmpl.replace("@borderOutline",      kBorderOutline);
    tmpl.replace("@borderDangerSoft",   kBorderDangerSoft);
    tmpl.replace("@borderSwitchOff",    kBorderSwitchOff);
    tmpl.replace("@borderDisabled",     kBorderDisabled);
    tmpl.replace("@borderInput",        kBorderInput);
    tmpl.replace("@borderSoft",         kBorderSoft);

    // ---- 文字 ----
    tmpl.replace("@textSecondary", kTextSecondary);
    tmpl.replace("@textPrimary",   kTextPrimary);
    tmpl.replace("@textOnAccent",  kTextOnAccent);
    tmpl.replace("@textDisabled",  kTextDisabled);
    tmpl.replace("@textStrong",    kTextStrong);
    tmpl.replace("@textMuted",     kTextMuted);

    // ---- 其它 ----
    tmpl.replace("@overlayWhite", kOverlayWhite);
    tmpl.replace("@overlayBlue",  kOverlayBlue);
    tmpl.replace("@titleFrom",    kTitleFrom);
    tmpl.replace("@titleMid",     kTitleMid);
    tmpl.replace("@titleTo",      kTitleTo);
    tmpl.replace("@sidebarBg", kSidebarBg);
    tmpl.replace("@logBg",     kLogBg);
    tmpl.replace("@logAreaBg", kLogAreaBg);

    return tmpl;
}

QColor scrollbarHandle() {
    QColor color(kScrollbarHandle);
    color.setAlpha(kScrollbarHandleAlpha);
    return color;
}

}  // namespace NFTheme