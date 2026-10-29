#pragma once

#include <QColor>
#include <QSize>
#include <QString>

class QPainter;
class QWidget;

/**
 * NFDialogShell.h - 弹窗外壳与尺寸约束
 *
 * 文档依据：04 号文档 13.9 节
 *
 * 职责：
 *   · 统一全部自绘弹窗的外框、圆角、标题位置与字号
 *   · 把弹窗尺寸限制在父窗口（启动器）以内，并居中显示
 *   · 提供普通与警示两套配色，几何规则完全一致
 *
 * 不负责：
 *   · 不创建任何控件，也不管理弹窗内部布局
 *   · 不决定弹窗的业务尺寸，只负责上限与居中
 *
 * 依赖：
 *   · NFTheme - 取全部颜色
 *
 * 被依赖：
 *   · NFDialog / MultiVersionDialog / LoginDialog / DisclaimerDialog
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NFDialogShell {

// ======================== 统一几何规则 ========================
inline constexpr int kInset           = 5;    // 外框相对窗口的内缩量
inline constexpr int kRadius          = 8;    // 外框圆角半径
inline constexpr int kTitleLeft       = 24;   // 标题左边距
inline constexpr int kTitleTop        = 20;   // 标题上边距
inline constexpr int kTitleHeight     = 30;   // 标题区域高度
inline constexpr int kTitlePixelSize  = 16;   // 标题字号
inline constexpr int kParentMargin    = 16;   // 弹窗与父窗口四边的安全距离

/**
 * 外框配色
 *
 * 普通弹窗与警示弹窗只有颜色和描边宽度不同，几何规则共用一套。
 */
struct Chrome {
    QColor background;
    QColor border;
    QColor title;
    int    borderWidth = 1;
};

/**
 * 普通弹窗配色（白底、浅灰描边、深色标题）
 */
Chrome standardChrome();

/**
 * 警示弹窗配色（淡红底、红色描边、深红标题）
 */
Chrome warningChrome();

/**
 * 绘制统一外框与标题
 *
 * @param painter 绘制器
 * @param dialog  目标弹窗，用于取宽高
 * @param title   标题文字
 * @param chrome  配色方案
 */
void paint(QPainter& painter,
           const QWidget& dialog,
           const QString& title,
           const Chrome& chrome);

/**
 * 计算弹窗允许的最大尺寸
 *
 * 有父窗口时取父窗口尺寸，否则取屏幕可用区域；两者都会再减掉
 * 四边安全距离。父窗口比屏幕还大时，以屏幕可用区域为准。
 *
 * @param dialog 目标弹窗
 * @return 允许的最大尺寸，宽高至少为 1
 */
QSize maxSizeFor(const QWidget* dialog);

/**
 * 按首选尺寸放置弹窗，并限制在父窗口以内
 *
 * 宽度和高度分别取首选值与上限的较小者，然后设为固定尺寸。
 *
 * @param dialog    目标弹窗
 * @param preferred 业务需要的首选尺寸
 */
void fit(QWidget* dialog, const QSize& preferred);

/**
 * 把弹窗移到父窗口中央
 *
 * 有父窗口时保证弹窗始终落在父窗口内；没有父窗口时按屏幕可用
 * 区域居中，并夹到屏幕范围内。
 *
 * @param dialog 目标弹窗
 */
void center(QWidget* dialog);

}  // namespace NFDialogShell
