package com.lumixmonitor.lut

import android.graphics.Bitmap
import kotlin.math.floor

/**
 * 3D LUT (.cube) для монитора.
 *
 * Формат разбирается вручную: файл .cube — это текстовый заголовок
 * (`LUT_3D_SIZE 33` и т.п.) и список строк `R G B` в диапазоне 0..1.
 *
 * Применение — трилинейная интерполяция по таблице, поэтому LUT любого
 * размера (17/33/64) даёт плавный результат. Считаем на CPU по строкам в
 * нескольких потоках: 1024x576 в три-четыре потока укладывается в кадр,
 * отдельный GL-конвейер для этого не нужен.
 */
class CubeLut private constructor(
    val title: String,
    val size: Int,
    /** Упакованная таблица: size^3 * 3 значений 0..1. */
    private val table: FloatArray,
) {

    /**
     * Применяет LUT к изображению.
     * @param strength 0..1 — насколько сильно примешивать результат.
     */
    fun apply(source: Bitmap, strength: Float = 1f): Bitmap {
        val w = source.width
        val h = source.height
        val src = IntArray(w * h)
        source.getPixels(src, 0, w, 0, 0, w, h)
        val dst = IntArray(w * h)

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
        val rowsPerThread = (h + threads - 1) / threads
        val workers = ArrayList<Thread>(threads)
        for (t in 0 until threads) {
            val from = t * rowsPerThread
            val to = minOf(h, from + rowsPerThread)
            if (from >= to) break
            val worker = Thread {
                for (y in from until to) {
                    var idx = y * w
                    for (x in 0 until w) {
                        val c = src[idx]
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        val nr = sample(r, g, b, 0)
                        val ng = sample(r, g, b, 1)
                        val nb = sample(r, g, b, 2)
                        val or = (r + (nr * 255f - r) * strength).toInt().coerceIn(0, 255)
                        val og = (g + (ng * 255f - g) * strength).toInt().coerceIn(0, 255)
                        val ob = (b + (nb * 255f - b) * strength).toInt().coerceIn(0, 255)
                        dst[idx] = (0xFF shl 24) or (or shl 16) or (og shl 8) or ob
                        idx++
                    }
                }
            }
            workers.add(worker)
            worker.start()
        }
        for (worker in workers) {
            try {
                worker.join()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(dst, 0, w, 0, 0, w, h)
        return out
    }

    /** Трилинейная выборка по таблице. Возвращает 0..1. */
    private fun sample(r: Int, g: Int, b: Int, channel: Int): Float {
        val max = size - 1
        val fr = r / 255f * max
        val fg = g / 255f * max
        val fb = b / 255f * max
        val r0 = floor(fr).toInt().coerceIn(0, max)
        val g0 = floor(fg).toInt().coerceIn(0, max)
        val b0 = floor(fb).toInt().coerceIn(0, max)
        val r1 = minOf(max, r0 + 1)
        val g1 = minOf(max, g0 + 1)
        val b1 = minOf(max, b0 + 1)
        val tr = fr - r0
        val tg = fg - g0
        val tb = fb - b0

        fun at(ri: Int, gi: Int, bi: Int): Float =
            table[((bi * size + gi) * size + ri) * 3 + channel]

        val c000 = at(r0, g0, b0)
        val c100 = at(r1, g0, b0)
        val c010 = at(r0, g1, b0)
        val c110 = at(r1, g1, b0)
        val c001 = at(r0, g0, b1)
        val c101 = at(r1, g0, b1)
        val c011 = at(r0, g1, b1)
        val c111 = at(r1, g1, b1)

        val c00 = c000 + (c100 - c000) * tr
        val c10 = c010 + (c110 - c010) * tr
        val c01 = c001 + (c101 - c001) * tr
        val c11 = c011 + (c111 - c011) * tr
        val c0 = c00 + (c10 - c00) * tg
        val c1 = c01 + (c11 - c01) * tg
        return c0 + (c1 - c0) * tb
    }

    companion object {
        /**
         * Разбирает текст .cube.
         * @throws IllegalArgumentException если размер таблицы не совпал с числом строк.
         */
        fun parse(text: String, fallbackTitle: String = "LUT"): CubeLut {
            var size = 0
            var title = fallbackTitle
            val values = ArrayList<Float>(33 * 33 * 33 * 3)

            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val upper = line.uppercase()
                when {
                    upper.startsWith("TITLE") -> {
                        title = line.substringAfter('"', "").substringBefore('"')
                            .ifEmpty { fallbackTitle }
                    }
                    upper.startsWith("LUT_3D_SIZE") -> {
                        size = line.split(Regex("\\s+")).last().toIntOrNull() ?: 0
                    }
                    upper.startsWith("LUT_1D_SIZE") -> {
                        throw IllegalArgumentException("只支持 3D LUT（LUT_3D_SIZE）")
                    }
                    upper.startsWith("DOMAIN_MIN") || upper.startsWith("DOMAIN_MAX") -> Unit
                    else -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3) {
                            val r = parts[0].toFloatOrNull() ?: continue
                            val g = parts[1].toFloatOrNull() ?: continue
                            val b = parts[2].toFloatOrNull() ?: continue
                            values.add(r); values.add(g); values.add(b)
                        }
                    }
                }
            }

            require(size in 2..128) { "LUT_3D_SIZE 缺失或超出范围：$size" }
            val expected = size * size * size * 3
            require(values.size >= expected) {
                "LUT 数据不完整：期望 $expected 个数值，实际 ${values.size}"
            }

            val table = FloatArray(expected)
            for (i in 0 until expected) table[i] = values[i].coerceIn(0f, 1f)
            return CubeLut(title, size, table)
        }

        /**
         * Встроенный V-Log → Rec.709: упрощённая таблица, без внешнего файла.
         * Нужна, чтобы посмотреть материал с камеры в V-Log без импорта .cube.
         */
        fun builtInVLog709(): CubeLut {
            val size = 33
            val table = FloatArray(size * size * size * 3)
            val curve = FloatArray(1024)
            for (i in curve.indices) {
                val v = i / 1023f
                // инверсия V-Log ≈ обратная кривая Panasonic (приближение)
                val linear = if (v >= 0.181f) {
                    Math.pow(10.0, ((v - 0.599115f) / 0.241514f).toDouble()).toFloat() - 0.00873f
                } else {
                    (v - 0.125f) / 5.6f
                }
                val norm = linear.coerceIn(0f, 1.2f) / 1.2f
                // гамма 2.4 к виду Rec.709 (упрощённо)
                curve[i] = Math.pow(norm.toDouble(), 1.0 / 2.4).toFloat()
            }
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                table[i++] = curve[(r * 1023) / (size - 1)]
                table[i++] = curve[(g * 1023) / (size - 1)]
                table[i++] = curve[(b * 1023) / (size - 1)]
            }
            return CubeLut("V-Log → 709（内置）", size, table)
        }
    }
}
