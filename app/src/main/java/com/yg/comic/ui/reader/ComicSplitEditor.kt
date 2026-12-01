package com.yg.comic.ui.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ComicSplitEditTarget(
    val rawKey: String, val rawIndex: Int, val path: String, val initial: SplitLayout?,
)

private data class SplitPreview(val image: Bitmap, val detected: DetectedSplit?)
private data class Boundary(val vertical: Boolean, val coordinate: Int, val members: Set<Int>)

private fun moveableBoundary(regions: List<SplitRect>, x: Int, y: Int): Boundary? {
    val choices = regions.flatMap { r ->
        val vertical = if (y in (r.top - 200)..(r.bottom + 200)) listOf(true to r.left, true to r.right) else emptyList()
        val horizontal = if (x in (r.left - 200)..(r.right + 200)) listOf(false to r.top, false to r.bottom) else emptyList()
        vertical + horizontal
    }.filter { (_, at) -> at in MIN_SPLIT_EDGE..SPLIT_UNITS - MIN_SPLIT_EDGE }
        .distinct().sortedBy { (vertical, at) -> abs((if (vertical) x else y) - at) }
    for ((vertical, at) in choices) {
        if (abs((if (vertical) x else y) - at) > 1800) continue
        val members = regions.indices.filter { index ->
            val r = regions[index]
            if (vertical) at in intArrayOf(r.left, r.right) && y in (r.top - 200)..(r.bottom + 200)
            else at in intArrayOf(r.top, r.bottom)
        }.toSet()
        if (members.size >= 2) return Boundary(vertical, at, members)
    }
    return null
}

private fun dragLine(regions: List<SplitRect>, line: Boundary, where: Int): SplitLayout? {
    var min = MIN_SPLIT_EDGE
    var max = SPLIT_UNITS - MIN_SPLIT_EDGE
    val at = line.coordinate
    for (i in line.members) {
        val r = regions[i]
        val start = if (line.vertical) r.left else r.top
        val end = if (line.vertical) r.right else r.bottom
        if (start == at) max = minOf(max, end - MIN_SPLIT_EDGE)
        if (end == at) min = maxOf(min, start + MIN_SPLIT_EDGE)
    }
    val next = where.coerceIn(min, max)
    return runCatching { SplitLayout(regions.mapIndexed { i, r ->
        if (i !in line.members) r else if (line.vertical) r.copy(
            left = if (r.left == at) next else r.left, right = if (r.right == at) next else r.right,
        ) else r.copy(top = if (r.top == at) next else r.top, bottom = if (r.bottom == at) next else r.bottom)
    }) }.getOrNull()
}

private fun halfSplit(vertical: Boolean): SplitLayout = if (vertical) SplitLayout(listOf(
    SplitRect(5000, 0, 10000, 10000), SplitRect(0, 0, 5000, 10000),
)) else SplitLayout(listOf(SplitRect(0, 0, 10000, 5000), SplitRect(0, 5000, 10000, 10000)))

@Composable
internal fun ComicSplitEditor(
    target: ComicSplitEditTarget,
    load: suspend () -> Bitmap?,
    onSave: (SplitLayout, SplitTemplate?) -> Unit,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    var attempt by remember(target.rawKey) { mutableIntStateOf(0) }
    var waiting by remember(target.rawKey, attempt) { mutableStateOf(true) }
    val result by produceState<SplitPreview?>(null, target.rawKey, attempt) {
        val bmp = load()
        value = bmp?.let { image ->
            val detected = withContext(Dispatchers.Default) { runCatching { scanComicBitmap(image) }.getOrNull() }
            SplitPreview(image, detected)
        }
        waiting = false
    }
    var edits by remember(target.rawKey) { mutableStateOf<SplitLayout?>(null) }
    val layout = edits ?: target.initial?.takeUnless { it == SplitLayout.Whole } ?: result?.detected?.layout ?: halfSplit(true)
    var mode by remember(target.rawKey) { mutableIntStateOf(0) }
    var selected by remember(target.rawKey) { mutableIntStateOf(0) }
    var append by remember(target.rawKey) { mutableStateOf(false) }
    var applyBook by remember(target.rawKey) { mutableStateOf(false) }
    var previewBox by remember(target.rawKey) { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val chosen = selected.coerceIn(0, layout.regions.lastIndex)
    val activeLayout by rememberUpdatedState(layout)
    val activeSelected by rememberUpdatedState(chosen)
    val activeAppend by rememberUpdatedState(append)

    OverlayBottomSheet(show = true, title = "拆页 · 当前原图", onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 710.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val data = result
            if (data == null) {
                if (waiting) CircularProgressIndicator() else Button(onClick = { attempt++ }) { Text("原图加载失败 · 重试") }
                Button(onClick = onRestore, modifier = Modifier.fillMaxWidth()) { Text("当前图恢复自动") }
                return@Column
            }
            ReaderSegRow("调整方式", listOf("拖分割线", "框选页", "预览"), mode, { mode = it; previewBox = null })
            val crop = if (mode == 2) layout.regions[chosen] else null
            val painter = remember(data.image, crop) { comicCropPainter(data.image, crop) }
            BoxWithConstraints(Modifier.fillMaxWidth().height(244.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                val ratio = painter.intrinsicSize.width / painter.intrinsicSize.height
                val width = minOf(maxWidth, maxHeight * ratio)
                val height = width / ratio
                Box(Modifier.size(width, height)) {
                    Image(painter, contentDescription = if (mode == 2) "第 ${chosen + 1} 页预览" else "当前原图",
                        modifier = Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
                    if (mode != 2) {
                        val strokeColor = MiuixTheme.colorScheme.primary
                        Canvas(Modifier.matchParentSize().pointerInput(mode, data.image) {
                            var start: Offset? = null
                            var original: List<SplitRect>? = null
                            var line: Boundary? = null
                            fun point(p: Offset) = Offset(
                                (p.x * SPLIT_UNITS / size.width).coerceIn(0f, SPLIT_UNITS.toFloat()),
                                (p.y * SPLIT_UNITS / size.height).coerceIn(0f, SPLIT_UNITS.toFloat()),
                            )
                            detectDragGestures(
                                onDragStart = { pos ->
                                    val origin = point(pos)
                                    start = origin
                                    original = activeLayout.regions
                                    line = if (mode == 0) moveableBoundary(activeLayout.regions, origin.x.roundToInt(), origin.y.roundToInt()) else null
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val end = point(change.position)
                                    val initial = original
                                    val edge = line
                                    if (mode == 0 && initial != null && edge != null) {
                                        dragLine(initial, edge, (if (edge.vertical) end.x else end.y).roundToInt())?.let { edits = it }
                                    } else if (mode == 1) {
                                        start?.let { previewBox = it to end }
                                    }
                                },
                                onDragEnd = {
                                    val box = previewBox
                                    val initial = original
                                    if (mode == 1 && box != null && initial != null) {
                                        val (a, b) = box
                                        val region = runCatching { SplitRect(minOf(a.x, b.x).roundToInt(), minOf(a.y, b.y).roundToInt(),
                                            maxOf(a.x, b.x).roundToInt(), maxOf(a.y, b.y).roundToInt()) }.getOrNull()
                                        if (region != null) {
                                            val next = initial.toMutableList()
                                            val add = activeAppend && next.size < MAX_SPLIT_REGIONS
                                            if (add) next += region else next[activeSelected.coerceIn(next.indices)] = region
                                            runCatching { SplitLayout(next) }.getOrNull()?.let {
                                                edits = it
                                                if (add) selected = next.lastIndex
                                                append = false
                                            }
                                        }
                                    }
                                    previewBox = null
                                },
                                onDragCancel = { previewBox = null },
                            )
                        }) {
                            fun overlay(l: Float, t: Float, r: Float, b: Float, strong: Boolean) {
                                val pos = Offset(l * size.width / SPLIT_UNITS, t * size.height / SPLIT_UNITS)
                                val dims = Size((r - l) * size.width / SPLIT_UNITS, (b - t) * size.height / SPLIT_UNITS)
                                drawRect(Color.Black.copy(alpha = .65f), pos, dims, style = Stroke(5.dp.toPx()))
                                drawRect(if (strong) strokeColor else Color.White, pos, dims, style = Stroke((if (strong) 3 else 1).dp.toPx()))
                            }
                            layout.regions.forEachIndexed { n, r ->
                                overlay(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), n == chosen)
                            }
                            previewBox?.let { (a, b) -> overlay(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y), true) }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                layout.regions.forEachIndexed { i, _ ->
                    Button(onClick = { selected = i; append = false }, modifier = Modifier.heightIn(min = 44.dp),
                        colors = if (i == chosen) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()) { Text("${i + 1}") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (mode) {
                    0 -> {
                        Button(onClick = { edits = halfSplit(true); selected = 0 }, modifier = Modifier.weight(1f)) { Text("左右二分") }
                        Button(onClick = { edits = halfSplit(false); selected = 0 }, modifier = Modifier.weight(1f)) { Text("上下二分") }
                    }
                    1 -> {
                        Button(onClick = { append = !append }, enabled = layout.regions.size < MAX_SPLIT_REGIONS,
                            modifier = Modifier.weight(1f), colors = if (append) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()) { Text("框选新页") }
                        Button(onClick = { edits = SplitLayout(layout.regions.filterIndexed { i, _ -> i != chosen }); append = false },
                            enabled = layout.regions.size > 1, modifier = Modifier.weight(1f)) { Text("删除当前框") }
                    }
                    else -> {
                        Button(onClick = { edits = SplitLayout(layout.regions.toMutableList().apply { add(chosen - 1, removeAt(chosen)) }); selected = chosen - 1 },
                            enabled = chosen > 0, modifier = Modifier.weight(1f)) { Text("提前") }
                        Button(onClick = { edits = SplitLayout(layout.regions.toMutableList().apply { add(chosen + 1, removeAt(chosen)) }); selected = chosen + 1 },
                            enabled = chosen < layout.regions.lastIndex, modifier = Modifier.weight(1f)) { Text("移后") }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("套用本书同版式", modifier = Modifier.weight(1f))
                Switch(checked = applyBook, onCheckedChange = { if (data.detected != null) applyBook = it }, enabled = data.detected != null)
            }
            Button(onClick = { onSave(layout, data.detected?.takeIf { applyBook }?.let { SplitTemplate(it, layout) }) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), colors = ButtonDefaults.buttonColorsPrimary()) { Text("保存") }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { onSave(SplitLayout.Whole, null) }, modifier = Modifier.weight(1f)) { Text("当前图保留整张") }
                Button(onClick = onRestore, modifier = Modifier.weight(1f)) { Text("当前图恢复自动") }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
