#pragma once

#include <QDialog>
#include <QPoint>
#include <QString>
#include <QVector>

#include "ipc/MultiVersionReport.h"

class QLabel;
class QRadioButton;

/**
 * MultiVersionDialog.h - 重复版本选择窗口
 *
 * 文档依据：03 号文档 7.2 节、04 号文档 13.8 节
 *
 * 职责：
 *   · 展示加载器检测到的全部重复版本冲突
 *   · 逐组列出候选版本、推荐标记、依赖方区间
 *   · 让玩家为每组选择一个要保留的版本
 *   · 明确提示未选中的文件只会改名为 .jar.disabled
 *
 * 不负责：
 *   · 解析报告（由 ipc/MultiVersionReport 负责）
 *   · 真正改名（由 MainWindow 在窗口返回 Accepted 后执行）
 *   · 重新启动实例（由 MainWindow 决定）
 *
 * 依赖：
 *   · ipc/MultiVersionReport - 报告数据
 *   · NFButton / NFTheme - 与现有界面保持同一套自绘风格
 *
 * 被依赖：
 *   · ui/MainWindow - 多版本冲突时弹出
 *
 * @author NewFogL
 * @since 1.0.0
 */
class MultiVersionDialog : public QDialog {
    Q_OBJECT

public:
    /**
     * 构造函数
     *
     * @param report       加载器写出的多版本报告
     * @param instanceName 实例名，用于窗口说明
     * @param parent       父窗口
     */
    MultiVersionDialog(const NewFogL::MultiVersionReport& report,
                       const QString& instanceName,
                       QWidget *parent = nullptr);

    /**
     * 取某一组最终选中的 jar 路径
     *
     * @param conflictIndex 冲突组下标
     * @return 选中候选的绝对路径；该组没有选中项时返回空串
     */
    QString selectedJarPath(int conflictIndex) const;

protected:
    /**
     * 绘制圆角背景与标题
     *
     * @param event 绘制事件
     */
    void paintEvent(QPaintEvent *event) override;

    /**
     * 按住空白区域拖动窗口
     *
     * @param event 鼠标事件
     */
    void mousePressEvent(QMouseEvent *event) override;

    /**
     * 拖动窗口
     *
     * @param event 鼠标事件
     */
    void mouseMoveEvent(QMouseEvent *event) override;

private:
    /**
     * 构造单组冲突卡片
     *
     * @param conflict 冲突数据
     * @param index    组下标
     * @return 卡片控件
     */
    QWidget* buildConflictCard(const NewFogL::MultiVersionConflict& conflict,
                               int index);

    /**
     * 刷新底部"将保留 / 将停用"提示
     */
    void refreshHint();

    NewFogL::MultiVersionReport report_;
    QString instanceName_;

    // 每组一行单选按钮，与候选路径一一对应
    QVector<QVector<QRadioButton*>> radios_;
    QVector<QVector<QString>> jarPaths_;

    QLabel *hintLabel_ = nullptr;
    bool    dragging_ = false;
    QPoint  dragPosition_;
};
