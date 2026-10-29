#include "NFDialogShell.h"

#include <QFont>
#include <QGuiApplication>
#include <QPainter>
#include <QRect>
#include <QScreen>
#include <QWidget>

#include "NFTheme.h"

/**
 * NFDialogShell.cpp - 弹窗外壳与尺寸约束实现
 *
 * 说明：
 *   · 全部几何常量在头文件公开，四个弹窗共用同一套规则
 *   · 尺寸上限只依赖父窗口与屏幕，不读取业务配置
 *   · 不放宽父窗口限制：父窗口小于首选尺寸时按父窗口收缩
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace {

/**
 * 取弹窗所在屏幕
 *
 * 优先跟随父窗口所在屏幕，其次用弹窗自身屏幕，最后退回主屏。
 */
QScreen* screenFor(const QWidget* dialog) {
    if (dialog != nullptr) {
        const QWidget* host = dialog->parentWidget();
        if (host != nullptr) {
            const QWidget* top = host->window();
            if (top != nullptr) {
                const QRect frame = top->frameGeometry();
                if (frame.isValid() && !frame.isEmpty()) {
                    if (QScreen* screen = QGuiApplication::screenAt(frame.center())) {
                        return screen;
                    }
                }
            }
        }
        if (QScreen* screen = dialog->screen()) {
            return screen;
        }
    }
    return QGuiApplication::primaryScreen();
}

}  // namespace

namespace NFDialogShell {

Chrome standardChrome() {
    return Chrome{QColor(NFTheme::kBgPanel),
                  QColor(NFTheme::kBorderSoft),
                  QColor(NFTheme::kTextStrong),
                  1};
}

Chrome warningChrome() {
    return Chrome{QColor(NFTheme::kWarnBg),
                  QColor(NFTheme::kWarnBorder),
                  QColor(NFTheme::kWarnText),
                  2};
}

void paint(QPainter& painter,
           const QWidget& dialog,
           const QString& title,
           const Chrome& chrome) {
    painter.save();
    painter.setRenderHint(QPainter::Antialiasing);

    // 1. 外框：全部弹窗统一内缩 5px、圆角 8px
    const QRect rect = dialog.rect().adjusted(kInset, kInset, -kInset, -kInset);
    painter.setPen(QPen(chrome.border, chrome.borderWidth));
    painter.setBrush(chrome.background);
    painter.drawRoundedRect(rect, kRadius, kRadius);

    // 2. 标题：统一从 (24, 20) 起，16px 粗体
    painter.setPen(chrome.title);
    QFont font = painter.font();
    font.setPixelSize(kTitlePixelSize);
    font.setBold(true);
    painter.setFont(font);

    painter.drawText(QRect(kTitleLeft,
                           kTitleTop,
                           qMax(0, dialog.width() - kTitleLeft * 2),
                           kTitleHeight),
                     Qt::AlignLeft | Qt::AlignVCenter,
                     title);
    painter.restore();
}

QSize maxSizeFor(const QWidget* dialog) {
    QSize limit;

    // 1. 有父窗口时先取父窗口尺寸，保证弹窗不超出启动器
    if (dialog != nullptr) {
        if (const QWidget* host = dialog->parentWidget()) {
            limit = host->window()->size();
        }
    }

    // 2. 没有父窗口时退回屏幕可用区域
    if (limit.width() <= 0 || limit.height() <= 0) {
        if (QScreen* screen = screenFor(dialog)) {
            limit = screen->availableGeometry().size();
        }
    }

    // 3. 父窗口比屏幕还大时，仍然限制在屏幕内
    if (QScreen* screen = screenFor(dialog)) {
        const QSize screenSize = screen->availableGeometry().size();
        if (limit.width() > screenSize.width() || limit.height() > screenSize.height()) {
            limit = limit.boundedTo(screenSize);
        }
    }

    // 4. 四边留出安全距离
    limit -= QSize(kParentMargin * 2, kParentMargin * 2);
    return QSize(qMax(1, limit.width()), qMax(1, limit.height()));
}

void fit(QWidget* dialog, const QSize& preferred) {
    if (dialog == nullptr) {
        return;
    }

    const QSize limit = maxSizeFor(dialog);
    const int width = qBound(1, preferred.width(), limit.width());
    const int height = qBound(1, preferred.height(), limit.height());
    dialog->setFixedSize(width, height);
}

void center(QWidget* dialog) {
    if (dialog == nullptr) {
        return;
    }

    QScreen* screen = screenFor(dialog);
    QRect area;
    const bool hasParent = dialog->parentWidget() != nullptr;

    // 1. 优先在父窗口内居中；父窗口即使部分移出屏幕也不改变这个基准
    if (hasParent) {
        area = dialog->parentWidget()->window()->frameGeometry();
    }

    // 2. 没有父窗口时按屏幕可用区域居中
    if (!area.isValid() || area.isEmpty()) {
        if (screen != nullptr) {
            area = screen->availableGeometry();
        }
    }
    if (!area.isValid() || area.isEmpty()) {
        return;
    }

    QPoint topLeft(area.x() + (area.width() - dialog->width()) / 2,
                   area.y() + (area.height() - dialog->height()) / 2);

    // 3. 只有无父窗口时才夹回屏幕；有父窗口时保证弹窗始终在启动器内
    if (!hasParent && screen != nullptr) {
        const QRect available = screen->availableGeometry();
        const int maxX = qMax(available.left(), available.right() - dialog->width() + 1);
        const int maxY = qMax(available.top(), available.bottom() - dialog->height() + 1);
        topLeft.setX(qBound(available.left(), topLeft.x(), maxX));
        topLeft.setY(qBound(available.top(), topLeft.y(), maxY));
    }

    dialog->move(topLeft);
}

}  // namespace NFDialogShell
