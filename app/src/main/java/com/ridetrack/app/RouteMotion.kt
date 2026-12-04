package com.ridetrack.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.location.Location
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

// Pilihan template animasi. Tiga template 16:9 dan satu template potret 4:5.
enum class MotionStyle(val label: String, val width: Int, val height: Int) {
    WIDE_GRAFIK("16:9 GRAFIK", 1280, 720),
    WIDE_RINGKAS("16:9 RINGKAS", 1280, 720),
    WIDE_BESAR("16:9 RUTE BESAR", 1280, 720),
    PORTRAIT("4:5 GRAFIK", 864, 1080)
}

// Tata letak satu template. Semua koordinat memakai ukuran asli template (width x height).
private class MotionLayout(
    val route: RectF,
    val headerX: Float,
    val headerY: Float,
    val speed: RectF?,
    val dist: RectF?,
    // x, y, ukuran angka jarak besar (null bila tidak dipakai)
    val big: FloatArray?,
    val statY: Float,
    // id statistik ke posisi x-nya
    val stats: List<Pair<String, Float>>
)

private fun layoutFor(style: MotionStyle, hasTime: Boolean): MotionLayout = when (style) {
    MotionStyle.PORTRAIT -> if (hasTime) {
        MotionLayout(
            RectF(72f, 190f, 792f, 630f), 72f, 100f,
            RectF(72f, 685f, 792f, 775f), RectF(72f, 828f, 792f, 918f), null,
            965f, listOf("km" to 72f, "time" to 240f, "avg" to 440f, "max" to 660f)
        )
    } else {
        MotionLayout(
            RectF(72f, 220f, 792f, 800f), 72f, 100f, null, null, null,
            965f, listOf("km" to 72f, "time" to 240f, "avg" to 440f, "max" to 660f)
        )
    }
    MotionStyle.WIDE_GRAFIK -> if (hasTime) {
        MotionLayout(
            RectF(60f, 150f, 520f, 680f), 60f, 70f,
            RectF(580f, 205f, 1220f, 315f), RectF(580f, 395f, 1220f, 505f), null,
            590f, listOf("km" to 580f, "time" to 720f, "avg" to 900f, "max" to 1080f)
        )
    } else {
        MotionLayout(
            RectF(60f, 150f, 1220f, 540f), 60f, 70f, null, null, null,
            600f, listOf("km" to 60f, "time" to 330f, "avg" to 600f, "max" to 900f)
        )
    }
    MotionStyle.WIDE_RINGKAS -> MotionLayout(
        RectF(40f, 60f, 600f, 670f), 650f, 90f,
        if (hasTime) RectF(650f, 545f, 1240f, 655f) else null, null,
        floatArrayOf(650f, 300f, 150f),
        400f, listOf("time" to 650f, "avg" to 850f, "max" to 1040f)
    )
    MotionStyle.WIDE_BESAR -> MotionLayout(
        RectF(60f, 150f, 1220f, 540f), 60f, 70f, null, null, null,
        590f, listOf("km" to 60f, "time" to 300f, "avg" to 540f, "max" to 800f, "up" to 1040f)
    )
}

// Menggambar satu frame animasi rute. Dipakai bersama oleh pratinjau di layar, video MP4, dan GIF,
// jadi apa yang terlihat di pratinjau sama persis dengan hasilnya.
// t = 0..1 adalah posisi waktu di seluruh klip (rute digambar di awal, sisanya jeda di akhir).
// transparent = true: tanpa latar (dipakai untuk GIF), teks diberi bayangan tipis agar terbaca di atas foto.
class RouteMotion(
    private val ride: Ride,
    private val style: MotionStyle = MotionStyle.WIDE_GRAFIK,
    private val transparent: Boolean = false
) {
    companion object {
        const val FPS = 30
        const val TOTAL_MS = 7500
        // Bagian klip yang dipakai untuk menggambar rute; sisanya menahan gambar akhir.
        private const val DRAW_PORTION = 0.8f
        private const val SAMPLES = 200

        private val ORANGE = Color.rgb(255, 107, 0)
        private val YELLOW = Color.rgb(255, 214, 0)
        private val SOFT = Color.argb(215, 255, 255, 255)
        private val BACKGROUND = Color.rgb(16, 16, 16)
    }

    private val pts = ride.points

    // Grafik hanya ada untuk perjalanan yang menyimpan waktu tiap titik.
    private val hasTime = pts.size >= 3 && pts.first().time > 0 &&
        pts.last().time - pts.first().time >= 10_000

    private val layout = layoutFor(style, hasTime)
    private val area = layout.route

    // Per sampel waktu (0..1): posisi di sepanjang rute, dan kecepatan (km/j).
    private val frac = FloatArray(SAMPLES) { it / (SAMPLES - 1f) }
    private val speed = FloatArray(SAMPLES)
    private var speedMax = 0f

    private val fullPath = Path()

    init {
        buildPath()
        buildSeries()
    }

    private val measure = PathMeasure(fullPath, false)
    private val length = measure.length
    private val segment = Path()
    private val graphLine = Path()
    private val graphFill = Path()
    private val pos = FloatArray(2)
    private val startPos = FloatArray(2)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        if (length > 0f) measure.getPosTan(0f, startPos, null)
    }

    private fun buildPath() {
        val points = ride.points
        if (points.size < 2) return
        val step = max(1, points.size / 1500)
        val use = points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }

        val minLat = use.minOf { it.lat }
        val maxLat = use.maxOf { it.lat }
        val minLon = use.minOf { it.lon }
        val maxLon = use.maxOf { it.lon }
        val lonScale = cos(Math.toRadians((minLat + maxLat) / 2))
        val w = (maxLon - minLon) * lonScale
        val h = maxLat - minLat
        val scale = min(area.width() / max(w, 1e-9), area.height() / max(h, 1e-9))
        val originX = area.left + (area.width() - w * scale) / 2
        val originY = area.top + (area.height() - h * scale) / 2

        use.forEachIndexed { i, p ->
            val x = (originX + (p.lon - minLon) * lonScale * scale).toFloat()
            val y = (originY + (maxLat - p.lat) * scale).toFloat()
            if (i == 0) fullPath.moveTo(x, y) else fullPath.lineTo(x, y)
        }
    }

    // Menghitung jarak kumulatif per titik lalu mencuplik 200 sampel di sepanjang waktu perjalanan.
    private fun buildSeries() {
        if (!hasTime) return
        val n = pts.size
        val cum = DoubleArray(n)
        val r = FloatArray(1)
        for (i in 1 until n) {
            Location.distanceBetween(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon, r)
            cum[i] = cum[i - 1] + r[0]
        }
        val total = cum[n - 1]
        if (total <= 0.0) return
        val t0 = pts.first().time
        val duration = (pts.last().time - t0).toDouble()

        fun distanceAt(ms: Double): Double {
            if (ms <= 0.0) return 0.0
            if (ms >= duration) return total
            var lo = 0
            var hi = n - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) / 2
                if (pts[mid].time - t0 <= ms) lo = mid else hi = mid
            }
            val ta = (pts[lo].time - t0).toDouble()
            val tb = (pts[hi].time - t0).toDouble()
            return if (tb <= ta) cum[lo] else cum[lo] + (cum[hi] - cum[lo]) * (ms - ta) / (tb - ta)
        }

        // Kecepatan dihaluskan dengan jendela waktu agar grafik tidak bergerigi.
        val window = max(5000.0, duration / 50)
        for (k in 0 until SAMPLES) {
            val ms = duration * k / (SAMPLES - 1)
            frac[k] = (distanceAt(ms) / total).toFloat()
            val a = max(0.0, ms - window)
            val b = min(duration, ms + window)
            speed[k] = if (b > a) {
                ((distanceAt(b) - distanceAt(a)) / ((b - a) / 1000.0) * 3.6).toFloat()
                    .coerceAtLeast(0f)
            } else 0f
        }
        speedMax = speed.maxOrNull() ?: 0f
    }

    private fun sample(values: FloatArray, f: Float): Float {
        val x = f.coerceIn(0f, 1f) * (SAMPLES - 1)
        val i = x.toInt().coerceAtMost(SAMPLES - 2)
        return values[i] + (values[i + 1] - values[i]) * (x - i)
    }

    private fun text(
        canvas: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
        bold: Boolean = false, spacing: Float = 0f
    ): Float {
        textPaint.color = color
        textPaint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textPaint.textSize = size
        textPaint.letterSpacing = spacing
        if (transparent) textPaint.setShadowLayer(8f, 0f, 3f, Color.argb(170, 0, 0, 0))
        else textPaint.clearShadowLayer()
        canvas.drawText(s, x, y, textPaint)
        return textPaint.measureText(s)
    }

    private fun textRight(canvas: Canvas, s: String, right: Float, y: Float, size: Float, color: Int) {
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textSize = size
        textPaint.letterSpacing = 0f
        text(canvas, s, right - textPaint.measureText(s), y, size, color, bold = true)
    }

    private fun stat(canvas: Canvas, x: Float, y: Float, name: String, value: String) {
        text(canvas, name, x, y, 20f, SOFT, spacing = 0.06f)
        text(canvas, value, x, y + 50f, 40f, Color.WHITE, bold = true)
    }

    // Grafik area: garis tipis penuh, bagian yang sudah "berjalan" berwarna, titik di ujungnya.
    private fun graph(
        canvas: Canvas, rect: RectF, values: FloatArray, maxValue: Float, f: Float,
        color: Int, title: String, live: String
    ) {
        val top = max(maxValue, 1e-6f)
        fun gx(k: Float) = rect.left + rect.width() * k / (SAMPLES - 1)
        fun gy(v: Float) = rect.bottom - rect.height() * (v / top).coerceIn(0f, 1f)

        text(canvas, title, rect.left, rect.top - 14f, 22f, SOFT, spacing = 0.08f)
        textRight(canvas, live, rect.right, rect.top - 14f, 30f, Color.WHITE)

        // Garis dasar dan jejak penuh
        linePaint.color = Color.argb(60, 255, 255, 255)
        linePaint.strokeWidth = 2f
        canvas.drawLine(rect.left, rect.bottom, rect.right, rect.bottom, linePaint)

        graphLine.rewind()
        for (k in 0 until SAMPLES) {
            if (k == 0) graphLine.moveTo(gx(0f), gy(values[0]))
            else graphLine.lineTo(gx(k.toFloat()), gy(values[k]))
        }
        linePaint.color = Color.argb(55, 255, 255, 255)
        linePaint.strokeWidth = 4f
        canvas.drawPath(graphLine, linePaint)

        // Bagian berwarna sampai posisi sekarang
        val last = f * (SAMPLES - 1)
        val whole = last.toInt().coerceAtMost(SAMPLES - 1)
        graphLine.rewind()
        graphLine.moveTo(gx(0f), gy(values[0]))
        for (k in 1..whole) graphLine.lineTo(gx(k.toFloat()), gy(values[k]))
        val endX = gx(last)
        val endY = gy(sample(values, f))
        graphLine.lineTo(endX, endY)

        graphFill.set(graphLine)
        graphFill.lineTo(endX, rect.bottom)
        graphFill.lineTo(rect.left, rect.bottom)
        graphFill.close()
        fillPaint.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawPath(graphFill, fillPaint)

        linePaint.color = color
        linePaint.strokeWidth = 6f
        canvas.drawPath(graphLine, linePaint)

        dotPaint.color = Color.WHITE
        canvas.drawCircle(endX, endY, 11f, dotPaint)
        dotPaint.color = color
        canvas.drawCircle(endX, endY, 7f, dotPaint)
    }

    fun draw(canvas: Canvas, t: Float) {
        // f = kemajuan waktu perjalanan; pf = seberapa jauh posisi sudah di rute.
        val f = (t / DRAW_PORTION).coerceIn(0f, 1f)
        val pf = sample(frac, f)
        if (!transparent) canvas.drawColor(BACKGROUND)

        val date = SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("id", "ID"))
            .format(Date(ride.startedAt))
        text(canvas, "RIDETRACK", layout.headerX, layout.headerY, 40f, ORANGE, bold = true, spacing = 0.15f)
        text(canvas, date, layout.headerX, layout.headerY + 48f, 30f, SOFT)

        if (length > 0f) {
            linePaint.color = Color.argb(if (transparent) 70 else 45, 255, 255, 255)
            linePaint.strokeWidth = 10f
            canvas.drawPath(fullPath, linePaint)

            val drawn = length * pf
            segment.rewind()
            measure.getSegment(0f, drawn, segment, true)
            linePaint.color = Color.argb(110, 0, 0, 0)
            linePaint.strokeWidth = 24f
            canvas.drawPath(segment, linePaint)
            linePaint.color = ORANGE
            linePaint.strokeWidth = 12f
            canvas.drawPath(segment, linePaint)

            dotPaint.color = Color.WHITE
            canvas.drawCircle(startPos[0], startPos[1], 20f, dotPaint)
            dotPaint.color = Color.rgb(76, 175, 80)
            canvas.drawCircle(startPos[0], startPos[1], 14f, dotPaint)

            measure.getPosTan(drawn, pos, null)
            dotPaint.color = Color.argb(70, 255, 107, 0)
            canvas.drawCircle(pos[0], pos[1], 38f, dotPaint)
            dotPaint.color = Color.WHITE
            canvas.drawCircle(pos[0], pos[1], 20f, dotPaint)
            dotPaint.color = if (f >= 1f) Color.rgb(244, 67, 54) else ORANGE
            canvas.drawCircle(pos[0], pos[1], 14f, dotPaint)
        }

        val km = ride.distance / 1000f * pf
        if (hasTime && speedMax > 0f) {
            layout.speed?.let {
                graph(canvas, it, speed, speedMax, f, ORANGE, "KECEPATAN (KM/J)", formatNumber(sample(speed, f)))
            }
            layout.dist?.let {
                val distances = FloatArray(SAMPLES) { k -> frac[k] * ride.distance / 1000f }
                graph(canvas, it, distances, ride.distance / 1000f, f, YELLOW, "JARAK (KM)", formatNumber(km, 2))
            }
        }

        layout.big?.let { b ->
            text(canvas, "JARAK", b[0], b[1] - b[2] * 0.95f, 26f, SOFT, spacing = 0.1f)
            val w = text(canvas, formatNumber(km, 2), b[0], b[1], b[2], Color.WHITE, bold = true)
            text(canvas, "km", b[0] + w + 14f, b[1], b[2] * 0.38f, ORANGE, bold = true)
        }

        layout.stats.forEach { (id, x) ->
            when (id) {
                "km" -> stat(canvas, x, layout.statY, "JARAK (KM)", formatNumber(km, 2))
                "time" -> stat(canvas, x, layout.statY, "WAKTU", formatDuration((ride.seconds * f).toLong()))
                "avg" -> stat(canvas, x, layout.statY, "RATA-RATA KM/J", formatNumber(ride.avgSpeed))
                "max" -> stat(canvas, x, layout.statY, "TERCEPAT KM/J", formatNumber(ride.maxSpeed))
                "up" -> stat(canvas, x, layout.statY, "NAIK (M)", formatNumber(ride.elevationGain * pf, 0))
            }
        }
    }
}

// Pratinjau animasi yang berulang terus di layar. Bila transparan, latarnya diberi warna abu-abu biru
// (seperti pratinjau kartu bagikan) supaya terlihat bahwa latar animasinya kosong.
@Composable
fun RouteMotionPreview(
    ride: Ride,
    style: MotionStyle,
    transparent: Boolean,
    modifier: Modifier = Modifier
) {
    val motion = remember(ride, style, transparent) { RouteMotion(ride, style, transparent) }
    val time = remember(ride) { Animatable(0f) }
    LaunchedEffect(motion) {
        while (true) {
            time.snapTo(0f)
            time.animateTo(1f, tween(RouteMotion.TOTAL_MS, easing = LinearEasing))
            delay(800)
        }
    }
    val backdrop = if (transparent) androidx.compose.ui.graphics.Color(0xFF5B6B7B)
    else androidx.compose.ui.graphics.Color(0xFF101010)
    Canvas(
        modifier
            .aspectRatio(style.width.toFloat() / style.height)
            .background(backdrop)
    ) {
        val t = time.value
        drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            canvas.save()
            val s = size.width / style.width
            canvas.scale(s, s)
            motion.draw(canvas, t)
            canvas.restore()
        }
    }
}

// Mengubah animasi menjadi file lalu membuka menu bagikan.
// MP4: latar gelap, disimpan di Movies/RideTrack. GIF: latar transparan, disimpan di Pictures/RideTrack.
object MotionExport {
    private const val GIF_FPS = 15

    suspend fun share(context: Context, ride: Ride, style: MotionStyle, transparent: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false

        val uri = withContext(Dispatchers.IO) {
            val temp = File(context.cacheDir, "motion_${ride.startedAt}.tmp")
            try {
                runCatching {
                    if (transparent) {
                        encodeGif(ride, style, temp)
                        saveToGallery(
                            context, "RideTrack_${ride.startedAt}_rute.gif", "image/gif",
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            Environment.DIRECTORY_PICTURES + "/RideTrack", temp
                        )
                    } else {
                        encodeMp4(ride, style, temp)
                        saveToGallery(
                            context, "RideTrack_${ride.startedAt}_rute.mp4", "video/mp4",
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            Environment.DIRECTORY_MOVIES + "/RideTrack", temp
                        )
                    }
                }.getOrNull()
            } finally {
                temp.delete()
            }
        } ?: return false

        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (transparent) "image/gif" else "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, "Bagikan animasi rute").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }

    private fun saveToGallery(
        context: Context, name: String, mime: String, collection: Uri, folder: String, source: File
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val target = resolver.insert(collection, values) ?: error("Gagal membuat file")
        try {
            resolver.openOutputStream(target)!!.use { out ->
                source.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(target, values, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
        return target
    }

    // ---------- MP4 ----------

    private fun encodeMp4(ride: Ride, style: MotionStyle, output: File) {
        val motion = RouteMotion(ride, style, transparent = false)
        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, style.width, style.height
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, RouteMotion.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            val mux = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux

            val info = MediaCodec.BufferInfo()
            var track = -1
            var written = 0L

            // Mengosongkan keluaran encoder. Jam video dibuat sendiri (30 fps tetap),
            // bukan dari waktu nyata saat encode berjalan.
            fun drain(end: Boolean) {
                if (end) codec.signalEndOfInputStream()
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = mux.addTrack(codec.outputFormat)
                            mux.start()
                            muxerStarted = true
                        }
                        index >= 0 -> {
                            val buffer = codec.getOutputBuffer(index)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0 && muxerStarted) {
                                info.presentationTimeUs = written * 1_000_000L / RouteMotion.FPS
                                written++
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                mux.writeSampleData(track, buffer, info)
                            }
                            codec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                    }
                }
            }

            val frames = RouteMotion.TOTAL_MS * RouteMotion.FPS / 1000
            for (frame in 0 until frames) {
                val canvas = surface.lockHardwareCanvas()
                try {
                    motion.draw(canvas, frame / (frames - 1f))
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(false)
            }
            drain(true)
            surface.release()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    // ---------- GIF transparan ----------

    private fun encodeGif(ride: Ride, style: MotionStyle, output: File) {
        // GIF digambar setengah ukuran template agar file tidak terlalu besar.
        val scale = 0.5f
        val w = (style.width * scale).toInt()
        val h = (style.height * scale).toInt()
        val motion = RouteMotion(ride, style, transparent = true)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val pixels = IntArray(w * h)
        val indices = ByteArray(w * h)
        val frames = RouteMotion.TOTAL_MS * GIF_FPS / 1000

        output.outputStream().buffered().use { out ->
            val gif = GifWriter(out, w, h, 7)
            gif.start()
            for (frame in 0 until frames) {
                bitmap.eraseColor(0)
                canvas.save()
                canvas.scale(scale, scale)
                motion.draw(canvas, frame / (frames - 1f))
                canvas.restore()
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                for (i in pixels.indices) indices[i] = quantize(pixels[i])
                gif.frame(indices)
            }
            gif.finish()
        }
        bitmap.recycle()
    }

    // Palet tetap 6x6x6 = 216 warna. Indeks 255 = transparan (piksel yang setengah transparan ke bawah).
    private fun quantize(pixel: Int): Byte {
        if ((pixel ushr 24) < 128) return 255.toByte()
        val r = (((pixel shr 16) and 255) * 5 + 127) / 255
        val g = (((pixel shr 8) and 255) * 5 + 127) / 255
        val b = ((pixel and 255) * 5 + 127) / 255
        return (r * 36 + g * 6 + b).toByte()
    }

    private class GifWriter(
        private val out: OutputStream,
        private val w: Int,
        private val h: Int,
        private val delay: Int
    ) {
        private val keys = IntArray(8192)
        private val values = IntArray(8192)

        private fun short(v: Int) {
            out.write(v and 255)
            out.write((v shr 8) and 255)
        }

        fun start() {
            out.write("GIF89a".toByteArray())
            short(w)
            short(h)
            out.write(0xF7)
            out.write(0)
            out.write(0)
            for (i in 0 until 256) {
                if (i < 216) {
                    out.write((i / 36) * 51)
                    out.write((i / 6 % 6) * 51)
                    out.write((i % 6) * 51)
                } else {
                    out.write(0); out.write(0); out.write(0)
                }
            }
            // Ulang terus-menerus
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray())
            out.write(byteArrayOf(3, 1, 0, 0, 0))
        }

        fun frame(indices: ByteArray) {
            // Kontrol frame: hapus ke transparan sebelum frame berikutnya, indeks 255 = transparan.
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0x09, (delay and 255).toByte(), (delay shr 8).toByte(), 255.toByte(), 0))
            out.write(0x2C)
            short(0); short(0); short(w); short(h)
            out.write(0)
            out.write(8)
            val data = lzw(indices)
            var pos = 0
            while (pos < data.size) {
                val n = min(255, data.size - pos)
                out.write(n)
                out.write(data, pos, n)
                pos += n
            }
            out.write(0)
        }

        fun finish() {
            out.write(0x3B)
        }

        private fun lzw(data: ByteArray): ByteArray {
            val bytes = ByteArrayOutputStream(data.size / 4 + 16)
            var cur = 0
            var bits = 0
            var codeSize = 9
            var next = 258

            fun emit(code: Int) {
                cur = cur or (code shl bits)
                bits += codeSize
                while (bits >= 8) {
                    bytes.write(cur and 255)
                    cur = cur ushr 8
                    bits -= 8
                }
            }

            keys.fill(-1)
            emit(256)
            var prefix = data[0].toInt() and 255
            for (i in 1 until data.size) {
                val c = data[i].toInt() and 255
                val key = (prefix shl 8) or c
                var slot = (key * -1640531535) ushr 19
                var found = -1
                while (true) {
                    val k = keys[slot]
                    if (k == -1) break
                    if (k == key) {
                        found = values[slot]
                        break
                    }
                    slot = (slot + 1) and 8191
                }
                if (found >= 0) {
                    prefix = found
                } else {
                    emit(prefix)
                    if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
                    if (next < 4096) {
                        keys[slot] = key
                        values[slot] = next++
                    } else {
                        emit(256)
                        keys.fill(-1)
                        next = 258
                        codeSize = 9
                    }
                    prefix = c
                }
            }
            emit(prefix)
            if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
            emit(257)
            if (bits > 0) bytes.write(cur and 255)
            return bytes.toByteArray()
        }
    }
}
