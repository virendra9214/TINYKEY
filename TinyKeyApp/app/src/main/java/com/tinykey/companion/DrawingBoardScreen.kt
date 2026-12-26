package com.tinykey.companion

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class DrawTool(val label: String) {
    PENCIL("Brush"),
    ERASER("Eraser"),
    LINE("Line"),
    RECT("Rect"),
    CIRCLE("Circle"),
    TEXT("Text")
}

@Composable
fun DrawingBoardScreen(
    theme: AppThemePalette,
    animStyle: HomeAnimStyle,
    use24h: Boolean,
    tickMsFlow: StateFlow<Long>,
    isConnected: Boolean,
    pixels: BooleanArray,
    onPixelsChange: (BooleanArray) -> Unit,
    textBoxes: SnapshotStateList<OledTextBox>,
    onAnimChange: (HomeAnimStyle) -> Unit,
    onSaveFace: (name: String, bytes1024: ByteArray, withClock: Boolean) -> Unit,
    onApplyToTinyKey: (bytes1024: ByteArray, withClock: Boolean) -> Unit,
    isActiveProvider: () -> Boolean = { true }
) {
    val undoStack = remember { mutableStateListOf<BooleanArray>() }
    val redoStack = remember { mutableStateListOf<BooleanArray>() }
    var selectedBoxId by remember { mutableStateOf<Long?>(null) }

    var activeTool by remember { mutableStateOf(DrawTool.PENCIL) }
    var brushSize by remember { mutableIntStateOf(2) }
    var showGrid by remember { mutableStateOf(false) }
    var clockOverlay by remember { mutableStateOf(true) }

    var pendingText by remember { mutableStateOf("TINYKEY") }
    var showTextDialog by remember { mutableStateOf(false) }
    var editingBoxId by remember { mutableStateOf<Long?>(null) }

    var dragStartPx by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var dragCurrPx by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var showPreviewModal by remember { mutableStateOf(false) }
    var faceName by remember { mutableStateOf("My Drawing") }

    val needsAnimTicks by remember(animStyle, showPreviewModal) {
        derivedStateOf { isActiveProvider() && (animStyle != HomeAnimStyle.NONE || showPreviewModal) }
    }
    val tickMs = if (needsAnimTicks) tickMsFlow.collectAsState().value else 0L

    fun pushUndo(snapshot: BooleanArray) {
        if (undoStack.size >= 30) undoStack.removeAt(0)
        undoStack.add(snapshot)
        redoStack.clear()
    }

    fun plotPoint(buf: BooleanArray, cx: Int, cy: Int, size: Int, value: Boolean) {
        val r = size / 2
        for (dy in -r..r) {
            for (dx in -r..r) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until OledBitmapEngine.W && y in 0 until OledBitmapEngine.H) {
                    if (size <= 2 || dx * dx + dy * dy <= r * r + 1) {
                        buf[y * OledBitmapEngine.W + x] = value
                    }
                }
            }
        }
    }

    fun drawLineBresenham(buf: BooleanArray, x0: Int, y0: Int, x1: Int, y1: Int, size: Int, value: Boolean) {
        var cx = x0
        var cy = y0
        val dx = abs(x1 - x0)
        val dy = abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1
        val sy = if (y0 < y1) 1 else -1
        var err = dx - dy
        while (true) {
            plotPoint(buf, cx, cy, size, value)
            if (cx == x1 && cy == y1) break
            val e2 = 2 * err
            if (e2 > -dy) { err -= dy; cx += sx }
            if (e2 < dx)  { err += dx; cy += sy }
        }
    }

    fun drawShape(buf: BooleanArray, tool: DrawTool, x0: Int, y0: Int, x1: Int, y1: Int, size: Int) {
        when (tool) {
            DrawTool.LINE -> drawLineBresenham(buf, x0, y0, x1, y1, size, true)
            DrawTool.RECT -> {
                val lx = min(x0, x1); val rx = max(x0, x1)
                val ty = min(y0, y1); val by = max(y0, y1)
                drawLineBresenham(buf, lx, ty, rx, ty, 1, true)
                drawLineBresenham(buf, lx, by, rx, by, 1, true)
                drawLineBresenham(buf, lx, ty, lx, by, 1, true)
                drawLineBresenham(buf, rx, ty, rx, by, 1, true)
            }
            DrawTool.CIRCLE -> {
                val r = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).roundToInt().coerceAtLeast(1)
                val steps = max(24, r * 7)
                for (i in 0..steps) {
                    val a = i * (2.0 * Math.PI / steps)
                    val px = x0 + (kotlin.math.cos(a) * r).roundToInt()
                    val py = y0 + (kotlin.math.sin(a) * r).roundToInt()
                    plotPoint(buf, px, py, 1, true)
                }
            }
            else -> {}
        }
    }

    fun toGrid(offset: Offset, size: Size): Pair<Int, Int> {
        val gx = ((offset.x / size.width) * OledBitmapEngine.W).toInt().coerceIn(0, OledBitmapEngine.W - 1)
        val gy = ((offset.y / size.height) * OledBitmapEngine.H).toInt().coerceIn(0, OledBitmapEngine.H - 1)
        return gx to gy
    }

    val boxSnapshot = textBoxes.toList()
    val currentOledBytes = remember(pixels, boxSnapshot) {
        val composited = OledBitmapEngine.compositeTextBoxes(pixels, boxSnapshot)
        OledBitmapEngine.packBitsToOledBytes(composited)
    }
    val animMask = remember(animStyle, tickMs / 250L) {
        OledBitmapEngine.renderAnimationMask(animStyle, tickMs)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Drawing Board", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("128 x 64 OLED Pixel & Text Studio", color = Color(0xFF8E8E93), fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(
                    onClick = {
                        if (undoStack.isNotEmpty()) {
                            redoStack.add(pixels.copyOf())
                            onPixelsChange(undoStack.removeAt(undoStack.lastIndex))
                        }
                    },
                    enabled = undoStack.isNotEmpty()
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo",
                        tint = if (undoStack.isNotEmpty()) Color.White else Color(0xFF48484A))
                }
                IconButton(
                    onClick = {
                        if (redoStack.isNotEmpty()) {
                            undoStack.add(pixels.copyOf())
                            onPixelsChange(redoStack.removeAt(redoStack.lastIndex))
                        }
                    },
                    enabled = redoStack.isNotEmpty()
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo",
                        tint = if (redoStack.isNotEmpty()) Color.White else Color(0xFF48484A))
                }
            }
        }

        // Exact 128x64 Pixel Canvas with live Text Boxes & Background Animation
        val displayBits = remember(pixels, boxSnapshot, dragStartPx, dragCurrPx, activeTool, brushSize) {
            val baseWithDrag = if (dragStartPx != null && dragCurrPx != null &&
                (activeTool == DrawTool.LINE || activeTool == DrawTool.RECT || activeTool == DrawTool.CIRCLE)
            ) {
                val s = dragStartPx!!
                val c = dragCurrPx!!
                pixels.copyOf().also { drawShape(it, activeTool, s.first, s.second, c.first, c.second, brushSize) }
            } else {
                pixels
            }
            OledBitmapEngine.compositeTextBoxes(baseWithDrag, boxSnapshot)
        }

        val currentToolState by rememberUpdatedState(activeTool)
        val currentBrushSize by rememberUpdatedState(brushSize)

        val canvasBitmap = remember(displayBits, animMask) {
            OledBitmapEngine.renderDrawingCanvasBitmap(displayBits, animMask).asImageBitmap()
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2.0f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF05070B))
                .border(1.5.dp, theme.accent.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val cellW = size.width.toFloat() / OledBitmapEngine.W
                        val cellH = size.height.toFloat() / OledBitmapEngine.H
                        val ox = offset.x / cellW
                        val oy = offset.y / cellH
                        val hitBox = textBoxes.lastOrNull { tb ->
                            ox in (tb.x - 3f)..(tb.x + tb.boxW + 5f) && oy in (tb.y - 3f)..(tb.y + tb.boxH + 5f)
                        }
                        if (hitBox != null) {
                            selectedBoxId = hitBox.id
                            activeTool = DrawTool.TEXT
                            return@detectTapGestures
                        }
                        selectedBoxId = null
                        val tool = currentToolState
                        if (tool == DrawTool.TEXT) {
                            editingBoxId = null
                            showTextDialog = true
                        } else if (tool == DrawTool.PENCIL || tool == DrawTool.ERASER) {
                            val (gx, gy) = toGrid(offset, Size(size.width.toFloat(), size.height.toFloat()))
                            pushUndo(pixels.copyOf())
                            val next = pixels.copyOf()
                            plotPoint(next, gx, gy, currentBrushSize, tool == DrawTool.PENCIL)
                            onPixelsChange(next)
                        }
                    }
                }
                .pointerInput(Unit) {
                    var workingCopy: BooleanArray? = null
                    var draggingBoxId: Long? = null
                    var resizingBoxId: Long? = null
                    detectDragGestures(
                        onDragStart = { start ->
                            val cellW = size.width.toFloat() / OledBitmapEngine.W
                            val cellH = size.height.toFloat() / OledBitmapEngine.H
                            val ox = start.x / cellW
                            val oy = start.y / cellH

                            // Check resize corner of selected box first, then drag inside any box
                            val selBox = textBoxes.firstOrNull { it.id == selectedBoxId }
                            if (selBox != null &&
                                ox in (selBox.x + selBox.boxW - 8f)..(selBox.x + selBox.boxW + 8f) &&
                                oy in (selBox.y + selBox.boxH - 8f)..(selBox.y + selBox.boxH + 8f)
                            ) {
                                resizingBoxId = selBox.id
                                return@detectDragGestures
                            }
                            val hitBox = textBoxes.lastOrNull { tb ->
                                ox in (tb.x - 2f)..(tb.x + tb.boxW + 2f) && oy in (tb.y - 2f)..(tb.y + tb.boxH + 2f)
                            }
                            if (hitBox != null) {
                                selectedBoxId = hitBox.id
                                draggingBoxId = hitBox.id
                                activeTool = DrawTool.TEXT
                                return@detectDragGestures
                            }

                            val tool = currentToolState
                            if (tool == DrawTool.TEXT) return@detectDragGestures
                            val pt = toGrid(start, Size(size.width.toFloat(), size.height.toFloat()))
                            pushUndo(pixels.copyOf())
                            if (tool == DrawTool.PENCIL || tool == DrawTool.ERASER) {
                                workingCopy = pixels.copyOf().also {
                                    plotPoint(it, pt.first, pt.second, currentBrushSize, tool == DrawTool.PENCIL)
                                    onPixelsChange(it.copyOf())
                                }
                            }
                            dragStartPx = pt
                            dragCurrPx = pt
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val cellW = size.width.toFloat() / OledBitmapEngine.W
                            val cellH = size.height.toFloat() / OledBitmapEngine.H
                            val dOledX = dragAmount.x / cellW
                            val dOledY = dragAmount.y / cellH

                            resizingBoxId?.let { id ->
                                val idx = textBoxes.indexOfFirst { it.id == id }
                                if (idx >= 0) {
                                    val tb = textBoxes[idx]
                                    val nw = (tb.boxW + dOledX).coerceIn(16f, OledBitmapEngine.W - tb.x)
                                    val nh = (tb.boxH + dOledY).coerceIn(8f, OledBitmapEngine.H - tb.y)
                                    textBoxes[idx] = tb.copy(boxW = nw, boxH = nh)
                                }
                                return@detectDragGestures
                            }
                            draggingBoxId?.let { id ->
                                val idx = textBoxes.indexOfFirst { it.id == id }
                                if (idx >= 0) {
                                    val tb = textBoxes[idx]
                                    val nx = (tb.x + dOledX).coerceIn(0f, (OledBitmapEngine.W - tb.boxW).coerceAtLeast(0f))
                                    val ny = (tb.y + dOledY).coerceIn(0f, (OledBitmapEngine.H - tb.boxH).coerceAtLeast(0f))
                                    textBoxes[idx] = tb.copy(x = nx, y = ny)
                                }
                                return@detectDragGestures
                            }

                            val tool = currentToolState
                            val pt = toGrid(change.position, Size(size.width.toFloat(), size.height.toFloat()))
                            val prev = dragCurrPx ?: pt
                            if (tool == DrawTool.PENCIL || tool == DrawTool.ERASER) {
                                val buf = workingCopy ?: pixels.copyOf()
                                drawLineBresenham(buf, prev.first, prev.second, pt.first, pt.second, currentBrushSize, tool == DrawTool.PENCIL)
                                workingCopy = buf
                                onPixelsChange(buf.copyOf())
                            }
                            dragCurrPx = pt
                        },
                        onDragEnd = {
                            draggingBoxId = null
                            resizingBoxId = null
                            val tool = currentToolState
                            val s = dragStartPx
                            val c = dragCurrPx
                            if (s != null && c != null && (tool == DrawTool.LINE || tool == DrawTool.RECT || tool == DrawTool.CIRCLE)) {
                                val next = pixels.copyOf()
                                drawShape(next, tool, s.first, s.second, c.first, c.second, currentBrushSize)
                                onPixelsChange(next)
                            }
                            workingCopy = null
                            dragStartPx = null
                            dragCurrPx = null
                        },
                        onDragCancel = {
                            draggingBoxId = null
                            resizingBoxId = null
                            workingCopy = null
                            dragStartPx = null
                            dragCurrPx = null
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cellW = size.width / OledBitmapEngine.W
                val cellH = size.height / OledBitmapEngine.H
                drawImage(
                    image = canvasBitmap,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    filterQuality = FilterQuality.None
                )
                if (showGrid) {
                    val gridColor = Color(0x22FFFFFF)
                    for (x in 0..OledBitmapEngine.W step 4) {
                        drawLine(gridColor, Offset(x * cellW, 0f), Offset(x * cellW, size.height), 0.7f)
                    }
                    for (y in 0..OledBitmapEngine.H step 4) {
                        drawLine(gridColor, Offset(0f, y * cellH), Offset(size.width, y * cellH), 0.7f)
                    }
                }
                val sel = textBoxes.firstOrNull { it.id == selectedBoxId }
                if (sel != null) {
                    val left = sel.x * cellW
                    val top = sel.y * cellH
                    val w = sel.boxW * cellW
                    val h = sel.boxH * cellH
                    drawRect(
                        color = theme.accent,
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)))
                    )
                    // Bottom-right resize knob
                    drawCircle(
                        color = theme.accent,
                        radius = 12f,
                        center = Offset(left + w, top + h)
                    )
                }
            }
        }

        val selBox = textBoxes.firstOrNull { it.id == selectedBoxId }
        AnimatedVisibility(
            visible = selBox != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            if (selBox != null) {
                Surface(color = theme.card, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Text Box: \"${selBox.text}\" (${selBox.boxW.toInt()}x${selBox.boxH.toInt()})",
                                color = theme.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                editingBoxId = selBox.id
                                pendingText = selBox.text
                                showTextDialog = true
                            }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text("Edit", color = Color.White, fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                pushUndo(pixels.copyOf())
                                onPixelsChange(OledBitmapEngine.compositeTextBoxes(pixels, listOf(selBox)))
                                textBoxes.removeAll { it.id == selBox.id }
                                selectedBoxId = textBoxes.lastOrNull()?.id
                            }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text("Bake", color = Color(0xFF30D158), fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                textBoxes.removeAll { it.id == selBox.id }
                                selectedBoxId = textBoxes.lastOrNull()?.id
                            }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text("Del", color = Color(0xFFFF453A), fontSize = 12.sp)
                            }
                        }
                        Text("Drag box to move anywhere  |  Drag corner dot to resize", color = Color(0xFF8E8E93), fontSize = 11.sp)
                    }
                }
            }
        }

        // Tool Selector Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DrawTool.entries.forEach { tool ->
                val selected = tool == activeTool
                FilterChip(
                    selected = selected,
                    onClick = {
                        activeTool = tool
                        if (tool == DrawTool.TEXT) {
                            editingBoxId = null
                            showTextDialog = true
                        }
                    },
                    label = { Text(tool.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = theme.accent,
                        selectedLabelColor = Color.Black,
                        containerColor = theme.card,
                        labelColor = Color.White
                    )
                )
            }
        }

        // Brush Size + Quick Canvas Actions (2 clean rows so nothing clips on narrow screens)
        SectionCard(theme.card) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Brush:", color = Color(0xFF8E8E93), fontSize = 12.sp)
                    listOf(1, 2, 4).forEach { sz ->
                        Surface(
                            color = if (brushSize == sz) theme.accent else Color(0xFF2C2C2E),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.clickable { brushSize = sz }
                        ) {
                            Text(
                                "${sz}px",
                                color = if (brushSize == sz) Color.Black else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                TextButton(onClick = {
                    editingBoxId = null
                    showTextDialog = true
                }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text("+ Text", color = theme.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = Color(0xFF2C2C2E))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                TextButton(onClick = { showGrid = !showGrid }) {
                    Text(if (showGrid) "Grid: On" else "Grid: Off", color = theme.accent, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    pushUndo(pixels.copyOf())
                    onPixelsChange(BooleanArray(pixels.size) { i -> !pixels[i] })
                }) {
                    Text("Invert", color = Color.White, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    pushUndo(pixels.copyOf())
                    onPixelsChange(BooleanArray(OledBitmapEngine.W * OledBitmapEngine.H))
                    textBoxes.clear()
                    selectedBoxId = null
                }) {
                    Text("Clear", color = Color(0xFFFF453A), fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = Color(0xFF2C2C2E))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Show Clock Overlay on TinyKey", color = Color.White, fontSize = 14.sp)
                Switch(
                    checked = clockOverlay,
                    onCheckedChange = { clockOverlay = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = theme.accent)
                )
            }
        }

        // Background Animation Selector in Drawing Board
        Text("Background Animation", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HomeAnimStyle.entries.forEach { an ->
                FilterChip(
                    selected = an == animStyle,
                    onClick = { onAnimChange(an) },
                    label = { Text(an.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = theme.accent,
                        selectedLabelColor = Color.Black,
                        containerColor = theme.card,
                        labelColor = Color.White
                    )
                )
            }
        }

        // Preview BEFORE Sending (Mandatory Step)
        Button(
            onClick = { showPreviewModal = true },
            colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Icon(Icons.Default.Visibility, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Preview on TinyKey", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showTextDialog) {
        AlertDialog(
            onDismissRequest = { showTextDialog = false },
            containerColor = Color(0xFF1C1C1E),
            title = { Text(if (editingBoxId != null) "Edit Text Box" else "Add Draggable Text Box", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = pendingText,
                        onValueChange = { pendingText = it.take(20) },
                        label = { Text("Text (max 20 chars)") },
                        singleLine = true
                    )
                    Text("After adding, drag it anywhere on the OLED and drag its corner dot to resize.", color = Color(0xFF8E8E93), fontSize = 11.sp)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val txt = pendingText.trim()
                        if (txt.isNotEmpty()) {
                            val eid = editingBoxId
                            if (eid != null) {
                                val idx = textBoxes.indexOfFirst { it.id == eid }
                                if (idx >= 0) textBoxes[idx] = textBoxes[idx].copy(text = txt)
                            } else {
                                val newId = System.currentTimeMillis()
                                val initW = (txt.length * 9f).coerceIn(32f, 108f)
                                textBoxes.add(OledTextBox(newId, txt, ((128f - initW) / 2f).coerceAtLeast(4f), 22f, initW, 18f))
                                selectedBoxId = newId
                                activeTool = DrawTool.TEXT
                            }
                        }
                        editingBoxId = null
                        showTextDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black)
                ) { Text(if (editingBoxId != null) "Update" else "Add Text Box") }
            }
        )
    }

    if (showPreviewModal) {
        val previewBmp: Bitmap = remember(currentOledBytes, clockOverlay, animStyle, use24h, tickMs / 250L) {
            OledBitmapEngine.renderWatchFacePreview(
                faceStyle = if (clockOverlay) WatchFaceStyle.CUSTOM_CLOCK else WatchFaceStyle.CUSTOM_IMG,
                animStyle = animStyle,
                use24h = use24h,
                customBytes = currentOledBytes,
                tickMs = tickMs
            )
        }
        Dialog(onDismissRequest = { showPreviewModal = false }) {
            Surface(color = Color(0xFF141416), shape = RoundedCornerShape(22.dp)) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("TinyKey Preview", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Exact 128x64 OLED output before sending", color = Color(0xFF8E8E93), fontSize = 12.sp)
                    TinyKeyDevicePreview(oledBitmap = previewBmp, sizeDp = 240.dp)
                    OutlinedTextField(
                        value = faceName,
                        onValueChange = { faceName = it.take(18) },
                        label = { Text("Save Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                onSaveFace(faceName.ifBlank { "Custom Draw" }, currentOledBytes, clockOverlay)
                                showPreviewModal = false
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Save Face", color = Color.White) }
                        Button(
                            onClick = {
                                onSaveFace(faceName.ifBlank { "Custom Draw" }, currentOledBytes, clockOverlay)
                                onApplyToTinyKey(currentOledBytes, clockOverlay)
                                showPreviewModal = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isConnected) "Apply to TinyKey" else "Apply (BT Off)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
