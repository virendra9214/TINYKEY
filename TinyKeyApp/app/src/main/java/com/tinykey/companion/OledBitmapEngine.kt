package com.tinykey.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object OledBitmapEngine {
    const val W = 128
    const val H = 64
    const val BYTE_COUNT = (W * H) / 8 // 1024 bytes

    fun emptyBytes(): ByteArray = ByteArray(BYTE_COUNT)

    fun crc16Ccitt(data: ByteArray): Int {
        var crc = 0xFFFF
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            for (j in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    /**
     * Crops source Bitmap using either normalized crop box [cropL..cropR, cropT..cropB] or auto 2:1 center crop,
     * then scales to 128x64 and quantizes to 1-bit MSB-first row-major bytes matching Adafruit_GFX::drawBitmap.
     */
    fun bitmapToOled128x64(
        src: Bitmap,
        dither: Boolean,
        invert: Boolean,
        threshold: Int = 128,
        cropL: Float = 0f,
        cropT: Float = 0f,
        cropR: Float = 1f,
        cropB: Float = 1f,
        useExplicitCrop: Boolean = false
    ): ByteArray {
        val cropX: Int
        val cropY: Int
        val cropW: Int
        val cropH: Int
        if (useExplicitCrop) {
            val l = cropL.coerceIn(0f, 0.95f)
            val t = cropT.coerceIn(0f, 0.95f)
            val r = cropR.coerceIn(l + 0.05f, 1f)
            val b = cropB.coerceIn(t + 0.05f, 1f)
            cropX = (l * src.width).roundToInt().coerceIn(0, src.width - 1)
            cropY = (t * src.height).roundToInt().coerceIn(0, src.height - 1)
            cropW = ((r - l) * src.width).roundToInt().coerceIn(1, src.width - cropX)
            cropH = ((b - t) * src.height).roundToInt().coerceIn(1, src.height - cropY)
        } else {
            val targetAspect = 2.0f
            val srcAspect = src.width.toFloat() / max(1, src.height)
            if (srcAspect > targetAspect) {
                cropH = src.height
                cropW = (cropH * targetAspect).roundToInt().coerceIn(1, src.width)
                cropX = (src.width - cropW) / 2
                cropY = 0
            } else {
                cropW = src.width
                cropH = (cropW / targetAspect).roundToInt().coerceIn(1, src.height)
                cropX = 0
                cropY = (src.height - cropH) / 2
            }
        }

        val cropped = Bitmap.createBitmap(src, cropX, cropY, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(cropped, W, H, true)
        if (cropped !== src) cropped.recycle()

        val luma = FloatArray(W * H)
        val px = IntArray(W * H)
        scaled.getPixels(px, 0, W, 0, 0, W, H)
        if (scaled !== src) scaled.recycle()

        for (i in px.indices) {
            val c = px[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val a = Color.alpha(c) / 255f
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) * a
        }

        val bits = BooleanArray(W * H)
        if (dither) {
            for (y in 0 until H) {
                for (x in 0 until W) {
                    val idx = y * W + x
                    val oldVal = luma[idx]
                    val newVal = if (oldVal >= threshold) 255f else 0f
                    bits[idx] = (newVal > 127f) xor invert
                    val err = oldVal - newVal
                    if (x + 1 < W) luma[idx + 1] += err * (7f / 16f)
                    if (y + 1 < H) {
                        if (x - 1 >= 0) luma[idx + W - 1] += err * (3f / 16f)
                        luma[idx + W] += err * (5f / 16f)
                        if (x + 1 < W) luma[idx + W + 1] += err * (1f / 16f)
                    }
                }
            }
        } else {
            for (i in luma.indices) {
                bits[i] = (luma[i] >= threshold) xor invert
            }
        }

        return packBitsToOledBytes(bits)
    }

    fun packBitsToOledBytes(bits: BooleanArray): ByteArray {
        val out = ByteArray(BYTE_COUNT)
        for (y in 0 until H) {
            val rowOff = y * 16
            for (x in 0 until W) {
                if (bits[y * W + x]) {
                    val byteIdx = rowOff + (x shr 3)
                    val bitMask = 0x80 shr (x and 7)
                    out[byteIdx] = (out[byteIdx].toInt() or bitMask).toByte()
                }
            }
        }
        return out
    }

    fun unpackOledBytesToBits(bytes: ByteArray): BooleanArray {
        val bits = BooleanArray(W * H)
        if (bytes.size < BYTE_COUNT) return bits
        for (y in 0 until H) {
            val rowOff = y * 16
            for (x in 0 until W) {
                val b = bytes[rowOff + (x shr 3)].toInt() and 0xFF
                val mask = 0x80 shr (x and 7)
                bits[y * W + x] = (b and mask) != 0
            }
        }
        return bits
    }

    /**
     * Renders draggable/resizable OledTextBox items cleanly on top of a 128x64 BooleanArray.
     */
    fun compositeTextBoxes(baseBits: BooleanArray, boxes: List<OledTextBox>): BooleanArray {
        if (boxes.isEmpty()) return baseBits
        val out = baseBits.copyOf()
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        for (tb in boxes) {
            if (tb.text.isBlank()) continue
            val paint = Paint().apply {
                color = Color.WHITE
                textSize = tb.boxH.coerceIn(6f, 48f)
                typeface = Typeface.MONOSPACE
                isAntiAlias = false
                isFakeBoldText = tb.boxH >= 12f
            }
            val measuredW = paint.measureText(tb.text).coerceAtLeast(1f)
            val scaleX = (tb.boxW / measuredW).coerceIn(0.35f, 3.0f)
            c.save()
            c.clipRect(tb.x, tb.y, tb.x + tb.boxW, tb.y + tb.boxH)
            c.translate(tb.x, tb.y + tb.boxH * 0.82f)
            c.scale(scaleX, 1f)
            c.drawText(tb.text, 0f, 0f, paint)
            c.restore()
        }
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        bmp.recycle()
        for (i in px.indices) {
            if (Color.red(px[i]) > 100) out[i] = true
        }
        return out
    }

    /**
     * Builds a 128x64 ARGB Bitmap for Drawing Board in one pass so Canvas draws 1 GPU image instead of 8,192 rects.
     */
    fun renderDrawingCanvasBitmap(
        bits: BooleanArray,
        animMask: BooleanArray,
        outBitmap: Bitmap? = null
    ): Bitmap {
        val bmp = if (outBitmap != null && outBitmap.width == W && outBitmap.height == H && !outBitmap.isRecycled) {
            outBitmap
        } else {
            Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        }
        val px = IntArray(W * H)
        val bgCol = Color.rgb(5, 7, 11)
        val fgCol = Color.rgb(243, 248, 255)
        val animCol = Color.rgb(127, 168, 255)
        for (i in px.indices) {
            px[i] = when {
                bits[i] -> fgCol
                animMask[i] -> animCol
                else -> bgCol
            }
        }
        bmp.setPixels(px, 0, W, 0, 0, W, H)
        return bmp
    }

    /**
     * Computes background animation active pixels for the given HomeAnimStyle (shared by watch preview & Drawing Board).
     */
    fun renderAnimationMask(animStyle: HomeAnimStyle, tickMs: Long): BooleanArray {
        val bits = BooleanArray(W * H)
        if (animStyle == HomeAnimStyle.NONE) return bits
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        drawAnimationOverlay(canvas, bmp, Color.WHITE, animStyle, tickMs)
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        bmp.recycle()
        for (i in px.indices) {
            bits[i] = Color.red(px[i]) > 100
        }
        return bits
    }

    private fun drawAnimationOverlay(
        canvas: Canvas,
        bmp: Bitmap,
        fg: Int,
        animStyle: HomeAnimStyle,
        tickMs: Long
    ) {
        val pStroke = Paint().apply {
            color = fg
            style = Paint.Style.STROKE
            strokeWidth = 1f
            isAntiAlias = false
        }
        val pFill = Paint().apply {
            color = fg
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        when (animStyle) {
            HomeAnimStyle.STARS -> {
                val sx = intArrayOf(8, 22, 108, 120, 14, 114, 46, 82)
                val sy = intArrayOf(16, 54, 15, 52, 34, 31, 13, 13)
                for (i in sx.indices) {
                    if (((tickMs / 240L) + i) % 3L != 0L) bmp.setPixel(sx[i], sy[i], fg)
                }
            }
            HomeAnimStyle.BOUNCE -> {
                val bx = 6 + abs(((tickMs / 25L) % 230L).toInt() - 115)
                val by = 14 + abs(((tickMs / 35L) % 90L).toInt() - 45)
                canvas.drawCircle(bx.toFloat(), by.toFloat(), 2f, pFill)
            }
            HomeAnimStyle.MATRIX -> {
                for (cIdx in 0 until 8) {
                    val x = 6 + cIdx * 16
                    val y = 12 + (((tickMs / 45L) + cIdx * 19L) % 50L).toInt()
                    canvas.drawLine(x.toFloat(), y.toFloat(), x.toFloat(), (y + 4).toFloat(), pStroke)
                }
            }
            HomeAnimStyle.SPARK -> {
                val ph = ((tickMs / 150L) % 4L).toInt()
                val path = android.graphics.Path().apply {
                    moveTo(116f, 58f)
                    lineTo(122f, 58f)
                    lineTo(119f, (49 - ph).toFloat())
                    close()
                }
                canvas.drawPath(path, pFill)
            }
            HomeAnimStyle.SNOW -> {
                for (i in 0 until 12) {
                    val x = ((i * 11 + ((tickMs / 120L + i * 3L) % 7L)) % 126 + 1).toInt().coerceIn(0, W - 1)
                    val y = ((tickMs / 60L + i * 17L) % 60L + 2).toInt().coerceIn(0, H - 1)
                    bmp.setPixel(x, y, fg)
                }
            }
            HomeAnimStyle.WAVE -> {
                for (x in 4 until 124 step 3) {
                    val y = (59 + (sin((x * 0.14) + (tickMs * 0.006)) * 3.0).toInt()).coerceIn(0, H - 1)
                    bmp.setPixel(x, y, fg)
                }
            }
            HomeAnimStyle.FIREWORKS -> {
                val ph = ((tickMs / 140L) % 8L).toInt()
                val cx = if ((tickMs / 1120L) % 2L == 0L) 18 else 110
                val cy = 22
                for (k in 0 until 8) {
                    val a = k * (Math.PI / 4.0)
                    val px = (cx + (cos(a) * (ph + 2)).toInt()).coerceIn(0, W - 1)
                    val py = (cy + (sin(a) * (ph + 2)).toInt()).coerceIn(0, H - 1)
                    bmp.setPixel(px, py, fg)
                }
            }
            HomeAnimStyle.SCANLINE -> {
                val sx = ((tickMs / 22L) % 128L).toInt()
                canvas.drawLine(sx.toFloat(), 60f, sx.toFloat(), 63f, pStroke)
                if (sx >= 3) bmp.setPixel(sx - 3, 61, fg)
            }
            HomeAnimStyle.PULSE -> {
                val beat = ((tickMs / 90L) % 16L).toInt()
                val ecg = intArrayOf(0, 0, 0, -2, 1, -6, 4, -1, 0, 0, -2, -1, 0, 0, 0, 0)
                for (i in 0 until 15) {
                    val x0 = 4 + i * 2
                    val y0 = 56 + ecg[(beat + i) % 16]
                    val y1 = 56 + ecg[(beat + i + 1) % 16]
                    canvas.drawLine(x0.toFloat(), y0.toFloat(), (x0 + 2).toFloat(), y1.toFloat(), pStroke)
                }
            }
            HomeAnimStyle.BLOOM -> {
                val stage = ((tickMs / 280L) % 4L).toInt()
                val fx = intArrayOf(16, 112)
                val fy = intArrayOf(50, 22)
                for (f in 0..1) {
                    val cx = fx[f].toFloat()
                    val cy = fy[f].toFloat()
                    canvas.drawLine(cx, cy + 2f, cx, cy + 10f, pStroke)
                    canvas.drawCircle(cx, cy, 1f, pFill)
                    val r = (stage + 2).toFloat()
                    val petals = if (stage >= 1) 5 else 2
                    for (p in 0 until petals) {
                        val a = p * (2.0 * Math.PI / 5.0) - Math.PI / 2.0
                        canvas.drawCircle((cx + cos(a) * r).toFloat(), (cy + sin(a) * r).toFloat(), (1 + stage / 2).toFloat(), pStroke)
                    }
                }
            }
            HomeAnimStyle.LEAVES -> {
                for (i in 0 until 6) {
                    val y = 12 + (((tickMs / 70L) + i * 11L) % 50L).toInt()
                    val x = (12 + i * 21 + (sin(y * 0.18 + i) * 6.0).toInt()).coerceIn(0, W - 4)
                    canvas.drawLine(x.toFloat(), y.toFloat(), (x + 2).toFloat(), (y + 2).toFloat(), pStroke)
                    bmp.setPixel(x + 1, (y + 2).coerceIn(0, H - 1), fg)
                }
            }
            HomeAnimStyle.NONE -> {}
        }
    }

    /**
     * Renders the exact 128x64 OLED preview Bitmap (matching tinykey.ino rendering).
     */
    fun renderWatchFacePreview(
        faceStyle: WatchFaceStyle,
        animStyle: HomeAnimStyle,
        use24h: Boolean,
        customBytes: ByteArray?,
        tickMs: Long = System.currentTimeMillis()
    ): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = Color.rgb(6, 8, 12)
        val fg = Color.rgb(242, 248, 255)
        canvas.drawColor(bg)

        val pStroke = Paint().apply {
            color = fg
            style = Paint.Style.STROKE
            strokeWidth = 1f
            isAntiAlias = false
        }
        val pFill = Paint().apply {
            color = fg
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        val pBgFill = Paint().apply {
            color = bg
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        val pSmall = Paint().apply {
            color = fg
            textSize = 8f
            typeface = Typeface.MONOSPACE
            isAntiAlias = false
        }

        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        val hDisp = if (use24h) hour24 else {
            val h = hour24 % 12
            if (h == 0) 12 else h
        }
        val hm = "%02d:%02d".format(hDisp, min)
        val days = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val mons = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
        val dateStr = "${days[(cal.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)]} ${mons[cal.get(Calendar.MONTH).coerceIn(0, 11)]} ${cal.get(Calendar.DAY_OF_MONTH)}"

        if (faceStyle == WatchFaceStyle.CUSTOM_IMG || faceStyle == WatchFaceStyle.CUSTOM_CLOCK) {
            if (customBytes != null && customBytes.size == BYTE_COUNT) {
                val bits = unpackOledBytesToBits(customBytes)
                for (y in 0 until H) {
                    for (x in 0 until W) {
                        if (bits[y * W + x]) bmp.setPixel(x, y, fg)
                    }
                }
            } else {
                canvas.drawRoundRect(10f, 14f, 118f, 50f, 4f, 4f, pStroke)
                pSmall.textAlign = Paint.Align.CENTER
                canvas.drawText("NO CUSTOM FACE", 64f, 34f, pSmall)
            }
            if (faceStyle == WatchFaceStyle.CUSTOM_CLOCK) {
                canvas.drawRoundRect(82f, 48f, 126f, 62f, 3f, 3f, pBgFill)
                canvas.drawRoundRect(82f, 48f, 126f, 62f, 3f, 3f, pStroke)
                pSmall.textAlign = Paint.Align.CENTER
                canvas.drawText(hm, 104f, 58f, pSmall)
            }
        } else if (faceStyle == WatchFaceStyle.MINIMAL) {
            val pBig = Paint().apply {
                color = fg
                textSize = 26f
                typeface = Typeface.MONOSPACE
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
                isAntiAlias = false
            }
            canvas.drawText(hm, 64f, 43f, pBig)
        } else {
            // Top bar matching firmware (no battery status)
            pSmall.textAlign = Paint.Align.LEFT
            canvas.drawText(dateStr, 2f, 8f, pSmall)
            pSmall.textAlign = Paint.Align.RIGHT
            canvas.drawText("BT*", 126f, 8f, pSmall)
            pSmall.textAlign = Paint.Align.LEFT

            when (faceStyle) {
                WatchFaceStyle.DIGITAL -> {
                    val pBig = Paint().apply {
                        color = fg
                        textSize = 26f
                        typeface = Typeface.MONOSPACE
                        isFakeBoldText = true
                        textAlign = Paint.Align.CENTER
                        isAntiAlias = false
                    }
                    canvas.drawText(hm, 60f, 44f, pBig)
                    if (!use24h) {
                        canvas.drawText(if (hour24 >= 12) "PM" else "AM", 110f, 31f, pSmall)
                    }
                }
                WatchFaceStyle.ANALOG -> {
                    val cx = 36f
                    val cy = 37f
                    val r = 23f
                    canvas.drawCircle(cx, cy, r, pStroke)
                    for (k in 0 until 12) {
                        val a = k * (2.0 * Math.PI / 12.0) - Math.PI / 2.0
                        canvas.drawPoint((cx + cos(a) * (r - 2)).toFloat(), (cy + sin(a) * (r - 2)).toFloat(), pFill)
                    }
                    val ah = ((hour24 % 12) + min / 60.0) * (2.0 * Math.PI / 12.0) - Math.PI / 2.0
                    val am = min * (2.0 * Math.PI / 60.0) - Math.PI / 2.0
                    val asec = sec * (2.0 * Math.PI / 60.0) - Math.PI / 2.0
                    canvas.drawLine(cx, cy, (cx + cos(ah) * 12).toFloat(), (cy + sin(ah) * 12).toFloat(), pStroke)
                    canvas.drawLine(cx, cy, (cx + cos(am) * 18).toFloat(), (cy + sin(am) * 18).toFloat(), pStroke)
                    canvas.drawLine(cx, cy, (cx + cos(asec) * 20).toFloat(), (cy + sin(asec) * 20).toFloat(), pStroke)
                    canvas.drawText(hm, 70f, 31f, pSmall)
                    canvas.drawText("TINYKEY", 70f, 45f, pSmall)
                }
                WatchFaceStyle.FLIP -> {
                    val hh = "%02d".format(hDisp)
                    val mm = "%02d".format(min)
                    canvas.drawRoundRect(16f, 17f, 58f, 51f, 4f, 4f, pStroke)
                    canvas.drawRoundRect(70f, 17f, 112f, 51f, 4f, 4f, pStroke)
                    canvas.drawLine(16f, 34f, 58f, 34f, pStroke)
                    canvas.drawLine(70f, 34f, 112f, 34f, pStroke)
                    val pMed = Paint().apply {
                        color = fg
                        textSize = 18f
                        typeface = Typeface.MONOSPACE
                        isFakeBoldText = true
                        textAlign = Paint.Align.CENTER
                        isAntiAlias = false
                    }
                    canvas.drawText(hh, 37f, 41f, pMed)
                    canvas.drawText(mm, 91f, 41f, pMed)
                }
                WatchFaceStyle.SECONDS -> {
                    val pMed = Paint().apply {
                        color = fg
                        textSize = 18f
                        typeface = Typeface.MONOSPACE
                        isFakeBoldText = true
                        isAntiAlias = false
                    }
                    canvas.drawText(hm, 8f, 37f, pMed)
                    canvas.drawText(":%02d".format(sec), 74f, 37f, pMed)
                    canvas.drawRect(8f, 46f, 120f, 52f, pStroke)
                    val pw = (sec * 108f) / 59f
                    if (pw > 0f) canvas.drawRect(10f, 48f, 10f + pw, 50f, pFill)
                }
                WatchFaceStyle.BINARY -> {
                    val digits = intArrayOf(hDisp / 10, hDisp % 10, min / 10, min % 10)
                    for (col in 0 until 4) {
                        val cx = 16f + col * 14f + if (col >= 2) 6f else 0f
                        for (bit in 0 until 4) {
                            val cy = 50f - bit * 10f
                            val on = ((digits[col] shr bit) and 1) != 0
                            canvas.drawCircle(cx, cy, 3f, if (on) pFill else pStroke)
                        }
                    }
                    canvas.drawText(hm, 82f, 33f, pSmall)
                    canvas.drawText("BCD", 82f, 45f, pSmall)
                }
                WatchFaceStyle.RADAR -> {
                    val cx = 34f
                    val cy = 37f
                    canvas.drawCircle(cx, cy, 22f, pStroke)
                    canvas.drawCircle(cx, cy, 13f, pStroke)
                    canvas.drawCircle(cx, cy, 5f, pStroke)
                    val sweep = ((tickMs % 2400L) / 2400.0) * 2.0 * Math.PI - Math.PI / 2.0
                    canvas.drawLine(cx, cy, (cx + cos(sweep) * 21).toFloat(), (cy + sin(sweep) * 21).toFloat(), pStroke)
                    val pMed = Paint().apply {
                        color = fg
                        textSize = 18f
                        typeface = Typeface.MONOSPACE
                        isFakeBoldText = true
                        isAntiAlias = false
                    }
                    canvas.drawText(hm, 64f, 39f, pMed)
                }
                WatchFaceStyle.STACKED -> {
                    val hh = "%02d".format(hDisp)
                    val mm = "%02d".format(min)
                    val pGiant = Paint().apply {
                        color = fg; textSize = 24f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; isAntiAlias = false
                    }
                    canvas.drawText(hh, 18f, 33f, pGiant)
                    canvas.drawText(mm, 18f, 58f, pGiant)
                    canvas.drawRoundRect(68f, 16f, 120f, 58f, 4f, 4f, pStroke)
                    canvas.drawText("TINYKEY", 74f, 30f, pSmall)
                    canvas.drawText(if (use24h) "24H" else if (hour24 >= 12) "PM" else "AM", 74f, 44f, pSmall)
                }
                WatchFaceStyle.NUMERALS -> {
                    val hh = "%02d".format(hDisp)
                    val mm = "%02d".format(min)
                    canvas.drawRoundRect(14f, 12f, 114f, 36f, 3f, 3f, pFill)
                    canvas.drawRoundRect(14f, 37f, 114f, 61f, 3f, 3f, pStroke)
                    val pBlk = Paint().apply {
                        color = bg; textSize = 18f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; textAlign = Paint.Align.CENTER; isAntiAlias = false
                    }
                    val pWht = Paint().apply {
                        color = fg; textSize = 18f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; textAlign = Paint.Align.CENTER; isAntiAlias = false
                    }
                    canvas.drawText(hh, 64f, 30f, pBlk)
                    canvas.drawText(mm, 64f, 55f, pWht)
                }
                WatchFaceStyle.CALIFORNIA -> {
                    val cx = 34f; val cy = 37f; val r = 23f
                    canvas.drawCircle(cx, cy, r, pStroke)
                    canvas.drawText("12", cx - 5f, cy - r + 9f, pSmall)
                    canvas.drawText("6", cx - 2f, cy + r - 3f, pSmall)
                    canvas.drawText("3", cx + r - 7f, cy + 3f, pSmall)
                    canvas.drawText("9", cx - r + 3f, cy + 3f, pSmall)
                    val ah = ((hour24 % 12) + min / 60.0) * (2.0 * Math.PI / 12.0) - Math.PI / 2.0
                    val am = min * (2.0 * Math.PI / 60.0) - Math.PI / 2.0
                    canvas.drawLine(cx, cy, (cx + cos(ah) * 10).toFloat(), (cy + sin(ah) * 10).toFloat(), pStroke)
                    canvas.drawLine(cx, cy, (cx + cos(am) * 14).toFloat(), (cy + sin(am) * 14).toFloat(), pStroke)
                    canvas.drawText(hm, 66f, 33f, pSmall)
                    canvas.drawText("CALIF", 66f, 46f, pSmall)
                }
                WatchFaceStyle.MODULAR -> {
                    val pMed = Paint().apply {
                        color = fg; textSize = 18f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; isAntiAlias = false
                    }
                    canvas.drawText(hm, 8f, 31f, pMed)
                    canvas.drawRoundRect(4f, 39f, 42f, 61f, 3f, 3f, pStroke)
                    canvas.drawRoundRect(45f, 39f, 83f, 61f, 3f, 3f, pStroke)
                    canvas.drawRoundRect(86f, 39f, 124f, 61f, 3f, 3f, pStroke)
                    canvas.drawText("REM", 9f, 49f, pSmall)
                    canvas.drawText("MSG", 50f, 49f, pSmall)
                    canvas.drawText("BLE", 92f, 49f, pSmall)
                    canvas.drawText("OK", 94f, 58f, pSmall)
                }
                WatchFaceStyle.RINGS -> {
                    val cx = 34f; val cy = 37f
                    val hSteps = (hour24 % 12) * 3 + 4
                    val mSteps = (min * 36) / 60 + 2
                    val sSteps = (sec * 36) / 60 + 2
                    for ((rad, steps) in listOf(22f to hSteps, 16f to mSteps, 10f to sSteps)) {
                        for (k in 0 until steps) {
                            val a = k * (2.0 * Math.PI / 36.0) - Math.PI / 2.0
                            canvas.drawPoint((cx + cos(a) * rad).toFloat(), (cy + sin(a) * rad).toFloat(), pFill)
                        }
                    }
                    val pMed = Paint().apply {
                        color = fg; textSize = 18f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; isAntiAlias = false
                    }
                    canvas.drawText(hm, 64f, 38f, pMed)
                    canvas.drawText("RINGS", 64f, 50f, pSmall)
                }
                WatchFaceStyle.SOLAR -> {
                    canvas.drawLine(8f, 36f, 120f, 36f, pStroke)
                    for (x in 10..118 step 4) {
                        val nx = (x - 64f) / 54f
                        val sy = 36f - (1f - nx * nx) * 18f
                        bmp.setPixel(x, sy.toInt().coerceIn(0, H - 1), fg)
                    }
                    val prog = (hour24 * 60 + min) / 1440f
                    val nx = prog * 2f - 1f
                    canvas.drawCircle(10f + prog * 108f, 36f - (1f - nx * nx) * 18f, 3f, pFill)
                    val pMed = Paint().apply {
                        color = fg; textSize = 18f; typeface = Typeface.MONOSPACE; isFakeBoldText = true; textAlign = Paint.Align.CENTER; isAntiAlias = false
                    }
                    canvas.drawText(hm, 64f, 56f, pMed)
                }
                WatchFaceStyle.CLASSIC -> {
                    canvas.drawRoundRect(12f, 16f, 116f, 54f, 5f, 5f, pStroke)
                    canvas.drawRoundRect(14f, 18f, 114f, 52f, 4f, 4f, pStroke)
                    val pTitle = Paint().apply {
                        color = fg
                        textSize = 16f
                        typeface = Typeface.MONOSPACE
                        isFakeBoldText = true
                        textAlign = Paint.Align.CENTER
                        isAntiAlias = false
                    }
                    canvas.drawText("TINYKEY", 64f, 38f, pTitle)
                    pSmall.textAlign = Paint.Align.CENTER
                    canvas.drawText(hm, 64f, 49f, pSmall)
                }
                else -> {}
            }
        }

        // Home Animations matching tinykey.ino
        drawAnimationOverlay(canvas, bmp, fg, animStyle, tickMs)

        return bmp
    }
}
