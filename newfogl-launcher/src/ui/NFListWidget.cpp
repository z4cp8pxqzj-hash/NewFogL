    #include "NFListWidget.h"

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

        // 1. 绘制背景
        QColor bgColor = Qt::transparent;
        if (isSelected) {
            bgColor = QColor("#E8F0FE"); // 选中浅蓝底
        } else if (isHovered) {
            bgColor = QColor("#F5F5F5"); // 悬停浅灰底
        }

        if (bgColor != Qt::transparent) {
            painter->setPen(Qt::NoPen);
            painter->setBrush(bgColor);
            painter->drawRoundedRect(rect, 6, 6);
        }

        // 2. 绘制左侧选中指示条
        if (isSelected) {
            painter->setPen(Qt::NoPen);
            painter->setBrush(QColor("#2C74F1"));
            QRect indicator(rect.left(), rect.top() + 4, 3, rect.height() - 8);
            painter->drawRoundedRect(indicator, 1.5, 1.5);
        }

        // 3. 绘制文字
        QString text = index.data(Qt::DisplayRole).toString();
        painter->setPen(isSelected ? QColor("#2C74F1") : QColor("#333333"));
        QFont font = painter->font();
        font.setPixelSize(14);
        painter->setFont(font);
        
        // 文字左对齐，留出指示条的空间
        QRect textRect = rect.adjusted(15, 0, -10, 0);
        painter->drawText(textRect, Qt::AlignVCenter | Qt::AlignLeft, text);

        painter->restore();
    }

    QSize sizeHint(const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        Q_UNUSED(index);
        return QSize(option.rect.width(), 40); // 固定行高 40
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
            painter.setBrush(QColor(180, 180, 180, 150)); // 半透明灰
            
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
    setStyleSheet(R"(
        QListWidget {
            background-color: #FFFFFF;
            border: 1px solid #EAEAEA;
            border-radius: 6px;
            outline: none;
        }
    )");
    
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