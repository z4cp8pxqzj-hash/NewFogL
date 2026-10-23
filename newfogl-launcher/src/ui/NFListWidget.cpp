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

} // namespace

/**
 * NFListDelegate - 内部列表项绘制代理
 */
class NFListDelegate : public QStyledItemDelegate {
public:
    using QStyledItemDelegate::QStyledItemDelegate;

    void paint(QPainter *painter, const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        painter->save();
        painter->setRenderHint(QPainter::Antialiasing);

        QRect rect = option.rect.adjusted(2, 2, -2, -2); // 留点边距

        // 获取当前项状态
        bool isSelected = option.state & QStyle::State_Selected;
        bool isHovered = option.state & QStyle::State_MouseOver;
        // 警示态（如待下载占位）：整行标红，且选中时也保持红色
        const bool isWarn = index.data(NFListWidget::kRoleWarn).toBool();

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

        // 3. 绘制图标（该项带图标时才画，并把文字左边界让出来）
        int textLeft = 15;
        const QIcon icon = index.data(Qt::DecorationRole).value<QIcon>();
        if (!icon.isNull()) {
            const int iconSize = 24;
            const QRect iconRect(rect.left() + 12,
                                 rect.top() + (rect.height() - iconSize) / 2,
                                 iconSize, iconSize);
            icon.paint(painter, iconRect, Qt::AlignCenter, QIcon::Normal, QIcon::Off);
            textLeft = 12 + iconSize + 10;
        }

        // 4. 绘制文字
        const QString text    = index.data(Qt::DisplayRole).toString();
        const QString subText = index.data(NFListWidget::kRoleSubText).toString();
        const int textWidth = qMax(0, rect.width() - textLeft - 10);

        // 主文字颜色：警示红 > 选中主色 > 正文色
        const QColor mainColor = isWarn
            ? QColor(NFTheme::kDanger)
            : (isSelected ? QColor(NFTheme::kAccent) : QColor(NFTheme::kTextPrimary));
        // 第二行颜色：警示态同样标红，正常态保持灰色
        const QColor subColor = isWarn
            ? QColor(NFTheme::kDanger)
            : QColor(NFTheme::kTextMuted);

        if (subText.isEmpty()) {
            // 单行：主文字垂直居中，与原来的表现一致
            QFont font = painter->font();
            font.setPixelSize(14);
            painter->setFont(font);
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
            QFont mainFont = painter->font();
            mainFont.setPixelSize(14);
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
};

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
    // 1. 设置手绘代理
    setItemDelegate(new NFListDelegate(this));
    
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

void NFListWidget::enterEvent(QEnterEvent *event) {
    QListWidget::enterEvent(event);
    viewport()->update();
}

void NFListWidget::leaveEvent(QEvent *event) {
    QListWidget::leaveEvent(event);
    viewport()->update();
}