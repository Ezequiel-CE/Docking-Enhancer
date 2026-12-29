package com.odininputmirror.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How tall each row of a [FitGrid] came out, and across how many columns. */
internal data class GridShape(val columns: Int, val rowHeight: Dp)

/**
 * The shape in which [count] items fit in [space]. One column while its rows are at least [roomy];
 * then more columns, as few as keep the rows at least [tight]. So however many there are, they fit.
 */
internal fun gridShape(count: Int, space: Dp, gap: Dp, tallest: Dp, roomy: Dp, tight: Dp): GridShape {
    var columns = 0
    while (true) {
        columns++
        val rows = maxOf(1, (count + columns - 1) / columns)
        val height = (space - gap * (rows - 1)) / rows
        if (height >= (if (columns == 1) roomy else tight) || rows == 1) return GridShape(columns, minOf(height, tallest))
    }
}

/** A list that is all on the screen however long it is: nothing in this app scrolls. */
@Composable
internal fun <T> FitGrid(
    items: List<T>,
    tallest: Dp,
    roomy: Dp,
    tight: Dp,
    modifier: Modifier = Modifier,
    gap: Dp = 14.dp,
    item: @Composable (item: T, shape: GridShape, modifier: Modifier) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val shape = gridShape(items.size, maxHeight, gap, tallest, roomy, tight)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.chunked(shape.columns).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEach { item(it, shape, Modifier.weight(1f)) }
                    repeat(shape.columns - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
