#include "MultiVersionDialog.h"

#include <QFrame>
#include <QHBoxLayout>
#include <QLabel>
#include <QMouseEvent>
#include <QPainter>
#include <QRadioButton>
#include <QScrollArea>
#include <QStringList>
#include <QVBoxLayout>

#include "NFButton.h"
#include "NFTheme.h"
#include "NFDialogShell.h"

/**
 * MultiVersionDialog.cpp - 重复版本选择窗口实现
 *
 * 说明：
 *   · 全部颜色取自 NFTheme，本文件不写死色号
 *   · 一组冲突一张卡片，卡片内单选，默认选中加载器推荐项
 *   · 只有点"保留所选并停用其他"才返回 Accepted；
 *     真正的文件改名由 MainWindow 负责
 *
 * @author NewFogL
 * @since 1.0.0
 */

MultiVersionDialog::MultiVersionDialog(
        const NewFogL::MultiVersionReport& report,
        const QString& instanceName,
        QWidget *parent)
    : QDialog(parent),
      report_(report),
      instanceName_(instanceName),
      dragging_(false) {

    setWindowFlags(Qt::Dialog | Qt::FramelessWindowHint);
    setAttribute(Qt::WA_TranslucentBackground);

    auto *layout = new QVBoxLayout(this);
    layout->setContentsMargins(24, 52, 24, 20);
    layout->setSpacing(12);

    // 1. 顶部说明
    const QString instanceText = instanceName_.isEmpty()
        ? QStringLiteral("当前实例")
        : QStringLiteral("实例 %1").arg(instanceName_);

    auto *intro = new QLabel(
        QStringLiteral(
            "%1 的 mods 目录里存在同一加载器、同一模组的多个版本。\n"
            "请为每组选择一个要保留的版本；未选中的文件会被改名为 "
            ".jar.disabled，不会删除。")
            .arg(instanceText),
        this);
    intro->setObjectName("mvIntro");
    intro->setWordWrap(true);
    layout->addWidget(intro);

    // 2. 冲突组滚动区
    radios_.resize(static_cast<int>(report_.conflicts.size()));
    jarPaths_.resize(static_cast<int>(report_.conflicts.size()));

    auto *scroll = new QScrollArea(this);
    scroll->setObjectName("mvScroll");
    scroll->setWidgetResizable(true);
    scroll->setFrameShape(QFrame::NoFrame);
    scroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    scroll->setMinimumHeight(220);

    auto *body = new QWidget(scroll);
    body->setObjectName("mvBody");
    auto *bodyLayout = new QVBoxLayout(body);
    bodyLayout->setContentsMargins(0, 0, 6, 0);
    bodyLayout->setSpacing(12);

    for (int i = 0; i < static_cast<int>(report_.conflicts.size()); ++i) {
        bodyLayout->addWidget(buildConflictCard(report_.conflicts[i], i));
    }
    bodyLayout->addStretch();

    scroll->setWidget(body);
    layout->addWidget(scroll, 1);

    // 3. 底部提示
    hintLabel_ = new QLabel(this);
    hintLabel_->setObjectName("mvHint");
    hintLabel_->setWordWrap(true);
    layout->addWidget(hintLabel_);

    // 4. 底部按钮
    auto *buttonLayout = new QHBoxLayout();
    buttonLayout->addStretch();

    auto *btnCancel = new NFButton(QStringLiteral("先不处理"), this);
    btnCancel->setStyleType(NFButton::StyleType::Outline);
    btnCancel->setFixedSize(96, 32);
    connect(btnCancel, &NFButton::clicked, this, &QDialog::reject);

    auto *btnOk = new NFButton(QStringLiteral("保留所选并停用其他"), this);
    btnOk->setStyleType(NFButton::StyleType::Primary);
    btnOk->setFixedSize(184, 32);
    connect(btnOk, &NFButton::clicked, this, &QDialog::accept);

    buttonLayout->addWidget(btnCancel);
    buttonLayout->addSpacing(10);
    buttonLayout->addWidget(btnOk);
    layout->addLayout(buttonLayout);

    // 5. 统一 QSS，色值由 NFTheme 注入
    setStyleSheet(NFTheme::styleSheet(R"(
        QLabel#mvIntro {
            color: @textSecondary;
            font-size: 13px;
        }
        QLabel#mvTitle {
            color: @textStrong;
            font-size: 15px;
            font-weight: bold;
        }
        QLabel#mvMeta {
            color: @textMuted;
            font-size: 12px;
        }
        QLabel#mvSection {
            color: @textPrimary;
            font-size: 12px;
            font-weight: bold;
            margin-top: 2px;
        }
        QLabel#mvCandidateDetail {
            color: @textMuted;
            font-size: 12px;
        }
        QLabel#mvReason {
            color: @textSecondary;
            font-size: 12px;
        }
        QLabel#mvDepOk {
            color: @accent;
            font-size: 12px;
        }
        QLabel#mvDepBad {
            color: @danger;
            font-size: 12px;
        }
        QLabel#mvHint {
            color: @textMuted;
            font-size: 12px;
        }
        QFrame#mvCard {
            background: @bgInput;
            border: 1px solid @borderSoft;
            border-radius: 8px;
        }
        QFrame#mvCandidateBox {
            background: @bgPanel;
            border: 1px solid @borderSoft;
            border-radius: 6px;
        }
        QRadioButton#mvRadio {
            color: @textStrong;
            font-size: 13px;
            spacing: 8px;
        }
        QScrollArea#mvScroll {
            background: transparent;
            border: none;
        }
        QWidget#mvBody {
            background: transparent;
        }
    )"));

    refreshHint();

    // 高度由外壳限制在启动器窗口内，冲突组多时只让中间滚动区滚动
    NFDialogShell::fit(this, QSize(640, 560));
    NFDialogShell::center(this);
}

QWidget* MultiVersionDialog::buildConflictCard(
        const NewFogL::MultiVersionConflict& conflict,
        int index) {

    auto *card = new QFrame(this);
    card->setObjectName("mvCard");
    auto *cardLayout = new QVBoxLayout(card);
    cardLayout->setContentsMargins(16, 14, 16, 14);
    cardLayout->setSpacing(8);

    // 标题：显示名（modid）
    const QString displayName = QString::fromStdString(conflict.displayName);
    const QString modId = QString::fromStdString(conflict.modId);
    const QString title = displayName.isEmpty()
        ? modId
        : QStringLiteral("%1（%2）").arg(displayName, modId);

    auto *titleLabel = new QLabel(title, card);
    titleLabel->setObjectName("mvTitle");
    titleLabel->setWordWrap(true);
    cardLayout->addWidget(titleLabel);

    const QString loaderLabel = QString::fromStdString(conflict.loaderLabel);
    auto *metaLabel = new QLabel(
        QStringLiteral("%1 · %2 个版本同时存在")
            .arg(loaderLabel)
            .arg(static_cast<int>(conflict.candidates.size())),
        card);
    metaLabel->setObjectName("mvMeta");
    cardLayout->addWidget(metaLabel);

    // 候选版本
    auto *candidateBox = new QFrame(card);
    candidateBox->setObjectName("mvCandidateBox");
    auto *candidateLayout = new QVBoxLayout(candidateBox);
    candidateLayout->setContentsMargins(12, 10, 12, 10);
    candidateLayout->setSpacing(6);

    QVector<QString> paths;
    paths.reserve(static_cast<int>(conflict.candidates.size()));

    QRadioButton *firstRadio = nullptr;
    QRadioButton *recommendedRadio = nullptr;

    for (const auto& candidate : conflict.candidates) {
        const QString jarPath = QString::fromStdString(candidate.jarPath);
        paths.append(jarPath);

        auto *radio = new QRadioButton(candidateBox);
        radio->setObjectName("mvRadio");

        QString text = QStringLiteral("%1  ·  %2")
            .arg(QString::fromStdString(candidate.version),
                 QString::fromStdString(candidate.jarFile));
        if (candidate.recommended) {
            text += QStringLiteral("    【推荐保留】");
        }
        radio->setText(text);

        if (firstRadio == nullptr) {
            firstRadio = radio;
        }
        if (candidate.recommended) {
            recommendedRadio = radio;
        }

        candidateLayout->addWidget(radio);

        // 候选满足情况
        QString detail;
        if (candidate.requiredCount == 0) {
            detail = QStringLiteral("没有硬依赖方要求版本");
        } else if (candidate.satisfiesAll) {
            detail = QStringLiteral("满足全部 %1 个硬依赖方的版本要求")
                .arg(candidate.requiredCount);
        } else {
            detail = QStringLiteral("满足 %1 / %2 个硬依赖方")
                .arg(candidate.satisfiedCount)
                .arg(candidate.requiredCount);
        }

        if (!candidate.unsatisfied.empty()) {
            QStringList parts;
            for (const auto& item : candidate.unsatisfied) {
                parts << QString::fromStdString(item);
            }
            detail += QStringLiteral("；不满足：") + parts.join(QStringLiteral("；"));
        }

        auto *detailLabel = new QLabel(detail, candidateBox);
        detailLabel->setObjectName("mvCandidateDetail");
        detailLabel->setWordWrap(true);
        detailLabel->setContentsMargins(24, 0, 0, 4);
        candidateLayout->addWidget(detailLabel);

        connect(radio, &QRadioButton::toggled, this,
                [this](bool checked) {
                    if (checked) refreshHint();
                });
    }

    // 默认选中推荐项；没有推荐项时选第一个
    if (recommendedRadio != nullptr) {
        recommendedRadio->setChecked(true);
    } else if (firstRadio != nullptr) {
        firstRadio->setChecked(true);
    }

    cardLayout->addWidget(candidateBox);

    // 依赖方要求
    auto *dependentTitle = new QLabel(QStringLiteral("依赖方要求的版本范围"), card);
    dependentTitle->setObjectName("mvSection");
    cardLayout->addWidget(dependentTitle);

    if (conflict.dependents.empty()) {
        auto *noneLabel = new QLabel(
            QStringLiteral("没有其他模组声明对它的版本要求。"), card);
        noneLabel->setObjectName("mvCandidateDetail");
        noneLabel->setWordWrap(true);
        cardLayout->addWidget(noneLabel);
    } else {
        for (const auto& dependent : conflict.dependents) {
            const QString depName = QString::fromStdString(dependent.displayName);
            const QString depId = QString::fromStdString(dependent.modId);
            const QString who = depName.isEmpty()
                ? depId
                : QStringLiteral("%1（%2）").arg(depName, depId);

            QString line = QStringLiteral("%1 需要 %2")
                .arg(who,
                     QString::fromStdString(dependent.range));
            if (!dependent.mandatory) {
                // 软依赖不参与推荐判定，不显示"满足/不满足"，避免误导玩家
                line += QStringLiteral("（软依赖，不强制版本）");
            } else {
                line += dependent.recommendedSatisfies
                    ? QStringLiteral("    · 推荐版本满足")
                    : QStringLiteral("    · 推荐版本不满足");
            }

            auto *dependentLabel = new QLabel(line, card);
            dependentLabel->setObjectName(
                !dependent.mandatory
                    ? "mvCandidateDetail"
                    : (dependent.recommendedSatisfies ? "mvDepOk" : "mvDepBad"));
            dependentLabel->setWordWrap(true);
            cardLayout->addWidget(dependentLabel);
        }
    }

    // 推荐理由
    auto *reasonLabel = new QLabel(
        QStringLiteral("推荐理由：%1")
            .arg(QString::fromStdString(conflict.recommendationReason)),
        card);
    reasonLabel->setObjectName("mvReason");
    reasonLabel->setWordWrap(true);
    cardLayout->addWidget(reasonLabel);

    radios_[index] = QVector<QRadioButton*>();
    for (int i = 0; i < candidateLayout->count(); ++i) {
        auto *radio = qobject_cast<QRadioButton*>(
            candidateLayout->itemAt(i)->widget());
        if (radio != nullptr) {
            radios_[index].append(radio);
        }
    }
    jarPaths_[index] = paths;

    return card;
}

QString MultiVersionDialog::selectedJarPath(int conflictIndex) const {
    if (conflictIndex < 0 || conflictIndex >= radios_.size()) {
        return QString();
    }

    const QVector<QRadioButton*>& group = radios_.at(conflictIndex);
    for (int i = 0; i < group.size(); ++i) {
        if (group.at(i) != nullptr && group.at(i)->isChecked()) {
            return jarPaths_.at(conflictIndex).value(i);
        }
    }
    return QString();
}

void MultiVersionDialog::refreshHint() {
    int keep = 0;
    int disable = 0;

    for (int i = 0; i < static_cast<int>(report_.conflicts.size()); ++i) {
        if (selectedJarPath(i).isEmpty()) {
            continue;
        }
        keep++;
        const int count = static_cast<int>(report_.conflicts[i].candidates.size());
        if (count > 1) {
            disable += count - 1;
        }
    }

    if (hintLabel_ == nullptr) {
        return;
    }
    if (keep == 0) {
        hintLabel_->setText(QStringLiteral("尚未选择要保留的版本。"));
        return;
    }

    hintLabel_->setText(
        QStringLiteral("将保留 %1 个版本，停用 %2 个文件。"
                       "停用只把扩展名改为 .disabled，文件仍然留在 mods 目录。")
            .arg(keep)
            .arg(disable));
}

void MultiVersionDialog::paintEvent(QPaintEvent *event) {
    Q_UNUSED(event);

    QPainter painter(this);
    NFDialogShell::paint(painter, *this, QStringLiteral("检测到重复版本"),
                         NFDialogShell::standardChrome());
}

void MultiVersionDialog::mousePressEvent(QMouseEvent *event) {
    if (event->button() == Qt::LeftButton) {
        dragging_ = true;
        dragPosition_ = event->globalPos() - frameGeometry().topLeft();
        event->accept();
        return;
    }
    QDialog::mousePressEvent(event);
}

void MultiVersionDialog::mouseMoveEvent(QMouseEvent *event) {
    if (dragging_ && (event->buttons() & Qt::LeftButton)) {
        move(event->globalPos() - dragPosition_);
        event->accept();
        return;
    }
    QDialog::mouseMoveEvent(event);
}
