#include "NFListWidget.h"
#include "NFTheme.h"
#include <QFontMetrics>

namespace {

constexpr int kRowHeight      = 40;  // 单行列表项高度
constexpr int kRowPadding     = 8;   // 两行项的上下留白
constexpr int kMainLineHeight = 18;  // 第一行（主文字）的行高
constexpr int kSubLineHeight  = 15;  // 第二行小字单行的高度
constexpr int kLineGap        = 2;   // 第一行与第二行之间的间距
constexpr int kSubFontSize    = 11;  // 第二行小字的字号

// 悬停操作按钮的几何参数
constexpr int kActionFontSize    = 11;  // 按钮字号
constexpr int kActionBtnHeight   = 24;  // 按钮高度
constexpr int kActionBtnGap      = 6;   // 按钮之间的间距
constexpr int kActionPadX        = 8;   // 按钮左右内边距
constexpr int kActionRightMargin = 8;   // 按钮组距行右缘的距离

// 待下载占位项的角色，与 ModManagePage 的 kRolePending 保持一致
constexpr int kRolePending = Qt::UserRole + 5;

struct ActionButton {
    QLatin1String id;
    QString       label;
    QRect         rect;
};

/**
 * 计算一行右侧悬停操作按钮的位置
 *
 * 绘制（NFListDelegate::paint）与命中检测（NFListWidget::actionButtonAt）
 * 必须共用这一份几何，保证"看到的"和"点得到的"是同一个按钮
 *
 * @param index   行数据索引
 * @param rowRect 行矩形（与 paint 里的 option.rect 相同口径）
 * @param fm      按钮字体度量
 */
QVector<ActionButton> rowActionButtons(const QModelIndex& index,
                                       const QRect& rowRect,
                                       const QFontMetrics& fm) {
    const bool pending  = index.data(kRolePending).toBool();
    const bool disabled = index.data(NFListWidget::kRoleDisabled).toBool();

    struct Def { QLatin1String id; const char* label; };
    // 不用条件表达式构造整个数组：MSVC 不接受 Def[3]{...} 这种写法
    const Def defs[3] = {
        {NFListWidget::kActionOpen, "打开"},
        {pending ? NFListWidget::kActionDownload
                 : (disabled ? NFListWidget::kActionEnable : NFListWidget::kActionDisable),
         pending ? "下载" : (disabled ? "启用" : "禁用")},
        {NFListWidget::kActionDelete, "删除"}
    };

    QVector<ActionButton> out;
    int right = rowRect.right() - kActionRightMargin;
    const int y = rowRect.center().y() - kActionBtnHeight / 2;
    for (int i = 2; i >= 0; --i) {
        const int w = fm.horizontalAdvance(defs[i].label) + kActionPadX * 2;
        const QRect r(right - w, y, w, kActionBtnHeight);
        out.prepend(ActionButton{defs[i].id, QString::fromUtf8(defs[i].label), r});
        right = r.left() - kActionBtnGap;
    }
    return out;
}

} // namespace

/**
 * NFListDelegate - 列表项绘制代理
 *
 * 在原有"背景 + 指示条 + 图标 + 单/双行文字"基础上扩展：
 *   · kRoleDisabled：主文字加删除线、图标右下角挂灰色"禁用"角标
 *   · 行内按钮开关打开后，悬停时行右侧浮出操作按钮，主文字宽度为其让位
 *
 * 开关放在代理上（控件级共享代理），由 NFListWidget::setRowActionsEnabled
 * 同步进来，避免所有用 NFListWidget 的页面都冒出无关按钮
 */
class NFListDelegate : public QStyledItemDelegate {
public:
    using QStyledItemDelegate::QStyledItemDelegate;

    void setRowActionsEnabled(bool on) {
        if (rowActionsEnabled_ == on) return;
        rowActionsEnabled_ = on;
        // 开关变化后整列重画，让按钮出现或消失
        if (auto* v = qobject_cast<QAbstractItemView*>(parent())) {
            v->viewport()->update();
        }
    }

    void paint(QPainter *painter, const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        painter->save();
        painter->setRenderHint(QPainter::Antialiasing);

        QRect rect = option.rect.adjusted(2, 2, -2, -2); // 留点边距

        // 获取当前项状态
        const bool isSelected = option.state & QStyle::State_Selected;
        const bool isHovered  = option.state & QStyle::State_MouseOver;
        const bool isWarn     = index.data(NFListWidget::kRoleWarn).toBool();
        const bool isDisabled = index.data(NFListWidget::kRoleDisabled).toBool();

        // 1. 绘制背景
        QColor bgColor = Qt::transparent;
        if (isSelected) {
            bgColor = QColor(NFTheme::kSelectBg); // 选中淡底
        } else if (isHovered) {
            bgColor = QColor(NFTheme::kBgControl); // 悬停浅灰底
        }

        if (bgColor != Qt::transparent) {
            painter->setPen(Qt::NoPen);
            painter->setBrush(bgColor);
            painter->drawRoundedRect(rect, 6, 6);
        }

        // 2. 绘制左侧指示条：警示态常显红条，其余仅在选中时显示主色条
        if (isSelected || isWarn) {
            painter->setPen(Qt::NoPen);
            painter->setBrush(QColor(isWarn ? NFTheme::kDanger : NFTheme::kAccent));
            QRect indicator(rect.left(), rect.top() + 4, 3, rect.height() - 8);
            painter->drawRoundedRect(indicator, 1.5, 1.5);
        }

        // 3. 绘制图标（禁用项在图标右下角挂角标）
        int textLeft = 15;
        const QIcon icon = index.data(Qt::DecorationRole).value<QIcon>();
        if (!icon.isNull()) {
            const int iconSize = 24;
            const QRect iconRect(rect.left() + 12,
                                  rect.top() + (rect.height() - iconSize) / 2,
                                  iconSize, iconSize);
            icon.paint(painter, iconRect, Qt::AlignCenter, QIcon::Normal, QIcon::Off);

            if (isDisabled && !isWarn) {
                const QRect badge(iconRect.right() - 14, iconRect.bottom() - 8, 26, 15);
                painter->setPen(Qt::NoPen);
                painter->setBrush(QColor(NFTheme::kTextMuted));
                painter->drawRoundedRect(badge, 7, 7);

                QFont badgeFont = painter->font();
                badgeFont.setPixelSize(9);
                painter->setFont(badgeFont);
                painter->setPen(QColor(NFTheme::kTextOnAccent));
                painter->drawText(badge, Qt::AlignCenter, QStringLiteral("禁用"));
            }
            textLeft = 12 + iconSize + 10;
        }

        // 4. 悬停操作按钮先量出来，主文字宽度要为它让位（仅开关打开时）
        QVector<ActionButton> actions;
        int actionsWidth = 0;
        QFont actionFont = painter->font();
        actionFont.setPixelSize(kActionFontSize);
        if (isHovered && rowActionsEnabled_) {
            actions = rowActionButtons(index, rect, QFontMetrics(actionFont));
            for (const ActionButton& a : actions)
                actionsWidth += a.rect.width() + kActionBtnGap;
        }

        // 5. 绘制文字
        const QString text    = index.data(Qt::DisplayRole).toString();
        const QString subText = index.data(NFListWidget::kRoleSubText).toString();
        const int textWidth = qMax(0, rect.width() - textLeft - 10 - actionsWidth);

        // 主文字颜色：警示红 > 禁用灰 > 选中主色 > 正文色
        const QColor mainColor = isWarn
            ? QColor(NFTheme::kDanger)
            : (isDisabled ? QColor(NFTheme::kTextMuted)
                          : (isSelected ? QColor(NFTheme::kAccent) : QColor(NFTheme::kTextPrimary)));
        // 第二行颜色：警示态同样标红，正常态保持灰色
        const QColor subColor = isWarn
            ? QColor(NFTheme::kDanger)
            : QColor(NFTheme::kTextMuted);

        QFont mainFont = painter->font();
        mainFont.setPixelSize(14);
        if (isDisabled && !isWarn) mainFont.setStrikeOut(true);

        if (subText.isEmpty()) {
            // 单行：主文字垂直居中，与原来的表现一致
            painter->setFont(mainFont);
            painter->setPen(mainColor);

            const QRect textRect(rect.left() + textLeft, rect.top(), textWidth, rect.height());
            painter->drawText(textRect, Qt::AlignVCenter | Qt::AlignLeft, text);
        } else {
            // 两行：主文字一行，小字按宽度自动换行
            QFont subFont = painter->font();
            subFont.setPixelSize(kSubFontSize);
            const int subHeight = measureSubHeight(subFont, subText, textWidth);

            const int contentHeight = kMainLineHeight + kLineGap + subHeight;
            const int top = rect.top() + qMax(0, (rect.height() - contentHeight) / 2);

            // 第一行：主文字
            painter->setFont(mainFont);
            painter->setPen(mainColor);
            painter->drawText(QRect(rect.left() + textLeft, top, textWidth, kMainLineHeight),
                              Qt::AlignVCenter | Qt::AlignLeft, text);

            // 第二行：小字，任意处断行（路径里没有空格，按词换行对它无效）
            painter->setFont(subFont);
            painter->setPen(subColor);
            painter->drawText(QRect(rect.left() + textLeft,
                                    top + kMainLineHeight + kLineGap,
                                    textWidth, subHeight),
                              Qt::AlignLeft | Qt::AlignTop | Qt::TextWrapAnywhere, subText);
        }

        // 6. 最后画悬停操作按钮，盖在文字上层
        for (const ActionButton& a : actions) {
            const bool danger = (a.id == NFListWidget::kActionDelete);
            painter->setPen(QPen(QColor(danger ? NFTheme::kDanger : NFTheme::kBorderControl), 1));
            painter->setBrush(QColor(NFTheme::kBgPanel));
            painter->drawRoundedRect(a.rect, 6, 6);
            painter->setPen(QColor(danger ? NFTheme::kDanger : NFTheme::kTextStrong));
            painter->setFont(actionFont);
            painter->drawText(a.rect, Qt::AlignCenter, a.label);
        }

        painter->restore();
    }

    QSize sizeHint(const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        const QString subText = index.data(NFListWidget::kRoleSubText).toString();
        if (subText.isEmpty()) {
            return QSize(option.rect.width(), kRowHeight);
        }

        // 文字左边界与 paint 保持一致（带图标的项要让出 24px 图标与两侧间距）
        int textLeft = 15;
        const QIcon icon = index.data(Qt::DecorationRole).value<QIcon>();
        if (!icon.isNull()) textLeft = 12 + 24 + 10;

        // 减去 paint 里 rect.adjusted(2, 2, -2, -2) 吃掉的那 4px，量出来的宽度才对得上
        const int textWidth = qMax(0, option.rect.width() - 4 - textLeft - 10);

        QFont subFont = option.font;
        subFont.setPixelSize(kSubFontSize);
        const int subHeight = measureSubHeight(subFont, subText, textWidth);

        return QSize(option.rect.width(),
                     kMainLineHeight + kLineGap + subHeight + kRowPadding * 2);
    }

private:
    /**
     * 量出第二行灰色小字换行后实际需要的高度
     *
     * 画与量行高必须共用这一套算法，否则会出现"画了三行、行高只留两行"的裁字
     *
     * @param subFont   第二行使用的字体
     * @param subText   第二行文字
     * @param textWidth 可用的文字宽度
     * @return 该文字占用的高度
     */
    static int measureSubHeight(const QFont& subFont, const QString& subText, int textWidth) {
        if (subText.isEmpty()) return 0;
        // 宽度未知时按一行估算，避免被算成天文数字把列表撑爆
        if (textWidth <= 0) return kSubLineHeight;

        const QFontMetrics metrics(subFont);
        const QRect bound = metrics.boundingRect(
            QRect(0, 0, textWidth, 10000),
            Qt::AlignLeft | Qt::TextWrapAnywhere, subText);

        return qMax(kSubLineHeight, bound.height());
    }

    bool rowActionsEnabled_ = false; // 行内按钮开关
};

// ======================== 动作标识常量 ========================

const QLatin1String NFListWidget::kActionOpen("open");
const QLatin1String NFListWidget::kActionEnable("enable");
const QLatin1String NFListWidget::kActionDisable("disable");
const QLatin1String NFListWidget::kActionDelete("delete");
const QLatin1String NFListWidget::kActionDownload("download");

/**
 * NFScrollBar - 内部极简滚动条
 */
class NFScrollBar : public QScrollBar {
public:
    NFScrollBar(Qt::Orientation orientation, QWidget *parent = nullptr) 
        : QScrollBar(orientation, parent) {
        setFixedWidth(8); // 极细
        setStyleSheet("QScrollBar:vertical { background: transparent; } QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical { height: 0; } QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical { background: transparent; }");
    }
protected:
    void paintEvent(QPaintEvent *event) override {
        Q_UNUSED(event);
        QPainter painter(this);
        painter.setRenderHint(QPainter::Antialiasing);
        
        // 只有内容超出时才画滚动条
        if (maximum() > minimum()) {
            QRect rect = this->rect().adjusted(2, 0, -2, 0);
            painter.setPen(Qt::NoPen);
            painter.setBrush(NFTheme::scrollbarHandle()); // 半透明滑块
            
            // 计算滑块位置
            qreal ratio = qreal(value() - minimum()) / (maximum() - minimum());
            int handleHeight = qMax(20, int(height() * (pageStep() / qreal(maximum() - minimum() + pageStep()))));
            int handleTop = int(ratio * (height() - handleHeight));
            
            QRect handleRect(rect.left(), handleTop, rect.width(), handleHeight);
            painter.drawRoundedRect(handleRect, 2, 2);
        }
    }
};

/**
 * NFListWidget 实现
 */
NFListWidget::NFListWidget(QWidget *parent) : QListWidget(parent) {
    // 1. 设置手绘代理（行内按钮默认关闭，由使用方按需打开）
    delegate_ = new NFListDelegate(this);
    setItemDelegate(delegate_);
    
    // 2. 替换手绘滚动条
    setVerticalScrollBar(new NFScrollBar(Qt::Vertical, this));
    setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    
    // 3. 清除所有原生 QSS 干扰
    setStyleSheet(NFTheme::styleSheet(R"(
        QListWidget {
            background-color: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 6px;
            outline: none;
        }
    )"));
    
    // 4. 开启悬停追踪（让 Delegate 能收到 Hover 状态）
    setMouseTracking(true);
    setSelectionMode(QAbstractItemView::SingleSelection);
}

void NFListWidget::setRowActionsEnabled(bool on) {
    if (rowActionsEnabled_ == on) return;
    rowActionsEnabled_ = on;
    if (delegate_) delegate_->setRowActionsEnabled(on);
}

bool NFListWidget::rowActionsEnabled() const {
    return rowActionsEnabled_;
}

QString NFListWidget::actionButtonAt(const QPoint& pos) const {
    if (!rowActionsEnabled_) return QString();
    if (!viewport()->rect().contains(pos)) return QString();
    QListWidgetItem* item = itemAt(pos);
    if (!item) return QString();

    const QModelIndex index = indexFromItem(item);
    // 与 paint 保持同一口径：option.rect 就是 visualItemRect，再内缩 2px
    const QRect rect = visualItemRect(item).adjusted(2, 2, -2, -2);

    QFont f = font();
    f.setPixelSize(kActionFontSize);
    const QFontMetrics fm(f);

    for (const ActionButton& a : rowActionButtons(index, rect, fm)) {
        if (a.rect.contains(pos)) return QString::fromLatin1(a.id);
    }
    return QString();
}

void NFListWidget::enterEvent(QEnterEvent *event) {
    QListWidget::enterEvent(event);
    viewport()->update();
}

void NFListWidget::leaveEvent(QEvent *event) {
    QListWidget::leaveEvent(event);
    viewport()->update();
}
