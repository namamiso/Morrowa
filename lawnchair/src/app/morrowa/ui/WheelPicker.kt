package app.morrowa.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

private val WheelItemHeight = 36.dp

/**
 * A vertical scroll wheel: the row resting in the middle is the selected one.
 * Shows one neighbour above and below; scrolling snaps to a row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WheelPicker(
    labels: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeSelected = selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeSelected)
    val centeredIndex by remember(listState) {
        derivedStateOf { listState.centeredItemIndex() }
    }
    val currentOnChange by rememberUpdatedState(onSelectedIndexChange)
    val currentSelected by rememberUpdatedState(safeSelected)

    // Report the row that the wheel settled on.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to centeredIndex }
            .filter { (scrolling, index) -> !scrolling && index != null }
            .map { (_, index) -> index!! }
            .distinctUntilChanged()
            .collect { index ->
                if (index != currentSelected) {
                    currentOnChange(index)
                }
            }
    }

    // Follow selection changes made from outside (e.g. the day list shrinking with the month).
    LaunchedEffect(safeSelected, labels.size) {
        if (!listState.isScrollInProgress && listState.centeredItemIndex() != safeSelected) {
            listState.scrollToItem(safeSelected)
        }
    }

    val contentColor = LocalContentColor.current
    Box(
        modifier = modifier.height(WheelItemHeight * 3),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(WheelItemHeight)
                .background(contentColor.copy(alpha = 0.10f), RoundedCornerShape(8.dp)),
        )
        LazyColumn(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            contentPadding = PaddingValues(vertical = WheelItemHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .height(WheelItemHeight * 3),
        ) {
            items(labels.size) { index ->
                val isSelected = index == centeredIndex
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(WheelItemHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labels[index],
                        fontSize = if (isSelected) 20.sp else 16.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = contentColor.copy(alpha = if (isSelected) 1f else 0.45f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun LazyListState.centeredItemIndex(): Int? {
    val info = layoutInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo
        .minByOrNull { abs(it.offset + it.size / 2 - center) }
        ?.index
}
