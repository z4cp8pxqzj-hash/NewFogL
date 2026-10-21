#include "DisclaimerPanel.h"

#include <QHBoxLayout>
#include <QLabel>
#include <QTextBrowser>
#include <QVBoxLayout>

#include "NFButton.h"
#include "NFTheme.h"
#include "DisclaimerDialog.h"

/**
 * DisclaimerPanel.cpp - 启动条款页实现
 *
 * 说明：
 *   · 条款文本与弹窗共用 DisclaimerDialog::buildHtml()
 *   · 整页使用警示底与警示红边框，进入即可感受到风险提示
 *   · 本页不设倒计时，进入后即可点同意
 *
 * @author NewFogL
 * @since 1.0.0
 */
DisclaimerPanel::DisclaimerPanel(QWidget* parent) : QWidget(parent) {
    auto *root = new QVBoxLayout(this);
    root->setContentsMargins(25, 20, 25, 20);
    root->setSpacing(12);

    auto *title = new QLabel("重要声明", this);
    title->setObjectName("disclaimerTitle");
    root->addWidget(title);

    auto *hint = new QLabel(
        "每次进入都需要阅读并同意以下声明；同意之前无法启动游戏。", this);
    hint->setObjectName("disclaimerHint");
    hint->setWordWrap(true);
    root->addWidget(hint);

    auto *text = new QTextBrowser(this);
    text->setObjectName("disclaimerText");
    text->setFrameShape(QFrame::NoFrame);
    text->setOpenExternalLinks(true);
    text->setHtml(DisclaimerDialog::buildHtml());
    root->addWidget(text, 1);

    auto *bottom = new QHBoxLayout();
    bottom->addStretch();

    auto *btnAgree = new NFButton("同意并继续", this);
    btnAgree->setStyleType(NFButton::StyleType::Primary);
    btnAgree->setFixedSize(160, 36);
    connect(btnAgree, &NFButton::clicked, this, &DisclaimerPanel::agreed);

    bottom->addWidget(btnAgree);
    root->addLayout(bottom);

    setStyleSheet(NFTheme::styleSheet(R"(
        DisclaimerPanel {
            background-color: @warnBg;
        }
        QLabel#disclaimerTitle {
            color: @warnText;
            font-size: 18px;
            font-weight: bold;
        }
        QLabel#disclaimerHint {
            color: @warnText;
            font-size: 12px;
            font-weight: bold;
        }
        QTextBrowser#disclaimerText {
            background-color: transparent;
            border: 2px solid @warnBorder;
            border-radius: 8px;
            color: @textPrimary;
            font-size: 13px;
            padding: 12px;
        }
    )"));
}