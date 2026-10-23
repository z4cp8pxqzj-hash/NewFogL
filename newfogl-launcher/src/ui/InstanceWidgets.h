#pragma once

#include <QListWidget>
#include <QSlider>
#include <QWidget>
#include <QPainter>
#include <QMouseEvent>
#include <QStyleOptionSlider>
#include <QtGlobal>

#include "NFTheme.h"

/**
 * InstanceWidgets.h - 实例设置页专用的自绘控件
 *
 * 文档依据：UI 高度自定义规范
 *
 * 职责：
 *   · NavListWidget：左侧导航列表，选中底片可平滑滑动
 *   · GBSlider：内存滑块，点哪跳哪，拖动跟随指针
 *   · SystemBar：系统已用内存条
 *   · AllocBar：分配内存条
 *
 * 不负责：
 *   · 实例设置的业务逻辑（由 InstanceSettingsPage 负责）
 *   · 内存值的计算（由 InstanceSettingsPage 传入）
 *
 * 依赖：
 *   · NFTheme - 颜色
 *   · QtWidgets - 绘制与事件
 *
 * 被依赖：
 *   · InstanceSettingsPage
 *
 * 说明：
 *   · 四个类都不带 Q_OBJECT，不需要 MOC，全部定义在头文件内
 *
 * @author NewFogL
 * @since 1.0.0
 */

// 与 QSS 中 ::item 的 margin-bottom 保持一致，底片要扣掉这段间距
constexpr int kItemGap = 5;

/**
 * 左侧导航列表
 *
 * 选中背景不用样式表画，改为自绘，才能做位移动画
 */
class NavListWidget : public QListWidget {
public:
    explicit NavListWidget(QWidget* parent = nullptr) : QListWidget(parent) {}

    void setPillRow(qreal row) {
        pillRow_ = row;
        viewport()->update();
    }

    qreal pillRow() const { return pillRow_; }

protected:
    void paintEvent(QPaintEvent* event) override {
        const QRect pill = pillRect();
        if (pill.isValid()) {
            QPainter painter(viewport());
            painter.setRenderHint(QPainter::Antialiasing);
            painter.setPen(Qt::NoPen);
            painter.setBrush(QColor(NFTheme::kNavSelBg));
            painter.drawRoundedRect(pill, 6, 6);
        }
        QListWidget::paintEvent(event);
    }

private:
    QRect rowRect(int row) const {
        if (row < 0 || row >= count()) return QRect();
        return visualItemRect(item(row));
    }

    QRect pillRect() const {
        const int lower = qFloor(pillRow_);
        const QRect lowerRect = rowRect(lower);
        const QRect upperRect = rowRect(lower + 1);

        if (!lowerRect.isValid() && !upperRect.isValid()) return QRect();
        if (!lowerRect.isValid()) return upperRect.adjusted(0, 0, 0, -kItemGap);
        if (!upperRect.isValid()) return lowerRect.adjusted(0, 0, 0, -kItemGap);

        const qreal t = pillRow_ - lower;
        QRect pill = lowerRect;
        pill.moveTop(lowerRect.top() + qRound((upperRect.top() - lowerRect.top()) * t));
        return pill.adjusted(0, 0, 0, -kItemGap);
    }

    qreal pillRow_ = 0.0;
};

/**
 * GB 滑块
 *
 * 重写鼠标事件，使点击与拖动都按绝对位置定位，而不是 Qt 默认的步进式
 */
class GBSlider : public QSlider {
public:
    explicit GBSlider(QWidget* parent = nullptr)
        : QSlider(Qt::Horizontal, parent) {}

protected:
    void mousePressEvent(QMouseEvent* ev) override {
        if (ev->button() != Qt::LeftButton || !isEnabled()) {
            QSlider::mousePressEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(true);
        ev->accept();
    }

    void mouseMoveEvent(QMouseEvent* ev) override {
        if (!isSliderDown()) {
            QSlider::mouseMoveEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        ev->accept();
    }

    void mouseReleaseEvent(QMouseEvent* ev) override {
        if (ev->button() != Qt::LeftButton || !isSliderDown()) {
            QSlider::mouseReleaseEvent(ev);
            return;
        }

        setValue(pixelPosToValue(ev->pos()));
        setSliderDown(false);
        ev->accept();
    }

    int pixelPosToValue(const QPoint& pos) const {
        QStyleOptionSlider opt;
        initStyleOption(&opt);

        QRect groove = style()->subControlRect(
            QStyle::CC_Slider, &opt, QStyle::SC_SliderGroove, this);
        QRect handle = style()->subControlRect(
            QStyle::CC_Slider, &opt, QStyle::SC_SliderHandle, this);

        int left  = groove.x();
        int right = groove.right() - handle.width() + 1;
        int span  = right - left;
        if (span <= 0) return value();

        return QStyle::sliderValueFromPosition(
            minimum(), maximum(), pos.x() - left, span, opt.upsideDown);
    }
};

/**
 * 系统内存条
 *
 * 蓝色部分表示系统已用内存
 */
class SystemBar : public QWidget {
public:
    explicit SystemBar(QWidget* parent = nullptr) : QWidget(parent) {
        setFixedHeight(18);
    }

    void setValues(long long usedMB, long long totalMB) {
        usedMB_  = usedMB;
        totalMB_ = totalMB;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);

        int w = width();
        int h = height();
        if (totalMB_ <= 0) return;

        double scale = (double)w / totalMB_;
        int blueW = qBound(0, (int)(usedMB_ * scale), w);

        p.setPen(Qt::NoPen);
        p.setBrush(QColor(NFTheme::kAccent));
        if (blueW > 0)
            p.drawRoundedRect(QRect(w - blueW, 0, blueW, h), 4, 4);

        p.setPen(QColor(NFTheme::kTextPrimary));
        QFont f = p.font();
        f.setPixelSize(10);
        p.setFont(f);
        p.drawText(rect(), Qt::AlignCenter,
            QString("已用 %1 GB / 共 %2 GB")
                .arg(usedMB_ / 1024.0, 0, 'f', 1)
                .arg(totalMB_ / 1024.0, 0, 'f', 1));
    }

private:
    long long usedMB_  = 0;
    long long totalMB_ = 0;
};

/**
 * 分配内存条
 *
 * 橙色部分表示当前分配值
 */
class AllocBar : public QWidget {
public:
    explicit AllocBar(QWidget* parent = nullptr) : QWidget(parent) {
        setFixedHeight(22);
    }

    void setValues(long long allocMB, long long limitMB) {
        allocMB_ = allocMB;
        limitMB_ = limitMB;
        update();
    }

    void setAlloc(long long allocMB) {
        allocMB_ = allocMB;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);

        int w = width();
        int h = height();
        if (limitMB_ <= 0) return;

        double scale = (double)w / limitMB_;
        int orangeW = qBound(0, (int)(allocMB_ * scale), w);

        p.setPen(Qt::NoPen);
        p.setBrush(QColor(NFTheme::kIndustry));
        if (orangeW > 0)
            p.drawRoundedRect(QRect(0, 0, orangeW, h), 4, 4);

        p.setPen(QColor(NFTheme::kTextPrimary));
        QFont f = p.font();
        f.setPixelSize(11);
        p.setFont(f);
        p.drawText(rect(), Qt::AlignCenter,
            QString("分配 %1 GB / 可分配 %2 GB")
                .arg(allocMB_ / 1024.0, 0, 'f', 1)
                .arg(limitMB_ / 1024.0, 0, 'f', 1));
    }

private:
    long long allocMB_ = 0;
    long long limitMB_ = 0;
};