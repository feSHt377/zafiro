package com.fesht3.zafiro.app.ui.content

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL

/** 单列内容测量的上限；超过后单元格内换行，表格整体横向滚动。 */
private val TableColumnMaxContentWidth = 240.dp

/**
 * 聊天输出的 Markdown 表格：按内容测量列宽、多行换行不截断、带网格边框、整体可横向滚动。
 * 替换库默认的等宽权重列（宽屏被拉满、窄窗/多列被挤压截断）。
 */
@Composable
internal fun AssistantMarkdownTable(
    content: String,
    node: ASTNode,
    style: TextStyle,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val annotatorSettings = annotatorSettings()
    val cellPadding = LocalMarkdownDimens.current.tableCellPadding
    val gridThickness = LocalMarkdownDimens.current.dividerThickness
    val tableBackground = LocalMarkdownColors.current.tableBackground
    val gridColor = LocalMarkdownColors.current.dividerColor
    val gridStroke =
        if (gridThickness == Dp.Hairline) 1f else with(density) { gridThickness.toPx() }

    val hasHeader = remember(node) { node.findChildOfType(HEADER) != null }
    val rows = remember(node) {
        buildList {
            node.findChildOfType(HEADER)?.let(::add)
            node.children.filterTo(this) { it.type == ROW }
        }
    }
    val cellsByRow = remember(rows) {
        rows.map { row -> row.children.filter { it.type == CELL } }
    }
    val columnCount = cellsByRow.maxOfOrNull { it.size } ?: 0

    val columnWidths = remember(node, content, style, density, textMeasurer, cellPadding) {
        List(columnCount) { column ->
            val widestContentPx = cellsByRow.indices.maxOfOrNull { rowIndex ->
                val cell = cellsByRow[rowIndex].getOrNull(column) ?: return@maxOfOrNull 0
                val isHeader = rowIndex == 0 && hasHeader
                val cellStyle = if (isHeader) style.copy(fontWeight = FontWeight.Bold) else style
                textMeasurer.measure(
                    text = content.buildMarkdownAnnotatedString(
                        textNode = cell,
                        style = cellStyle,
                        annotatorSettings = annotatorSettings,
                    ),
                    style = cellStyle,
                    maxLines = 1,
                ).size.width
            } ?: 0
            with(density) { widestContentPx.toDp() }
                .coerceAtMost(TableColumnMaxContentWidth) + cellPadding * 2
        }
    }
    val tableWidth = columnWidths.fold(0.dp) { acc, columnWidth -> acc + columnWidth }

    // 横向滚动与列分隔线按物理左缘对齐，RTL 语言下也保持同一方向
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .width(tableWidth)
                .background(tableBackground)
                .drawBehind {
                    val halfStroke = gridStroke / 2f
                    drawLine(
                        color = gridColor,
                        start = Offset(halfStroke, halfStroke),
                        end = Offset(size.width - halfStroke, halfStroke),
                        strokeWidth = gridStroke,
                    )
                }
                .semantics {
                    collectionInfo = CollectionInfo(rowCount = rows.size, columnCount = columnCount)
                },
        ) {
            rows.forEachIndexed { rowIndex, _ ->
                val isHeader = rowIndex == 0 && hasHeader
                Row(
                    modifier = Modifier
                        .width(tableWidth)
                        .drawBehind {
                            val halfStroke = gridStroke / 2f
                            val rightEdge = size.width - halfStroke
                            val bottomEdge = size.height - halfStroke
                            drawLine(
                                gridColor,
                                Offset(halfStroke, 0f),
                                Offset(halfStroke, size.height),
                                gridStroke,
                            )
                            var edge = 0f
                            columnWidths.forEachIndexed { columnIndex, columnWidth ->
                                edge += columnWidth.toPx()
                                val x = if (columnIndex == columnWidths.lastIndex) rightEdge else edge
                                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), gridStroke)
                            }
                            drawLine(
                                gridColor,
                                Offset(halfStroke, bottomEdge),
                                Offset(rightEdge, bottomEdge),
                                gridStroke,
                            )
                        },
                ) {
                    for (columnIndex in 0 until columnCount) {
                        val cell = cellsByRow[rowIndex].getOrNull(columnIndex)
                        val columnWidth = columnWidths.getOrElse(columnIndex) {
                            TableColumnMaxContentWidth + cellPadding * 2
                        }
                        Column(
                            modifier = Modifier
                                .width(columnWidth)
                                .padding(cellPadding)
                                .semantics {
                                    if (isHeader) heading()
                                    collectionItemInfo = CollectionItemInfo(
                                        rowIndex = rowIndex,
                                        rowSpan = 1,
                                        columnIndex = columnIndex,
                                        columnSpan = 1,
                                    )
                                },
                        ) {
                            if (cell != null) {
                                MarkdownTableBasicText(
                                    content = content,
                                    cell = cell,
                                    style = if (isHeader) style.copy(fontWeight = FontWeight.Bold) else style,
                                    maxLines = Int.MAX_VALUE,
                                    overflow = TextOverflow.Clip,
                                    annotatorSettings = annotatorSettings,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
