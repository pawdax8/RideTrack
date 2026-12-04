package com.ridetrack.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

// Menggambar satu frame animasi rute. Dipakai bersama oleh pratinjau di layar dan ekspor video,
// jadi apa yang terlihat di pratinjau sama persis dengan videonya.
// t = 0..1 adalah posisi waktu di seluruh klip (rute digambar di awal, sisanya jeda di akhir).
class RouteMotion(private val ride: Ride) {
    companion object {
        const val WIDTH = 864
        const val HEIGHT = 1080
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

    private val area = if (hasTime) RectF(72f, 190f, 792f, 630f) else RectF(72f, 220f, 792f, 800f)
    private val speedRect = RectF(72f, 685f, 792f, 775f)
    private val distRect = RectF(72f, 828f, 792f, 918f)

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
            if (k == 0) graphLine.moveTo(gx(0f), gy(values[0])) else graphLine.lineTo(gx(k.toFloat()), gy(values[k]))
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

    // t = 0..1 adalah posisi waktu di seluruh klip.
    fun draw(canvas: Canvas, t: Float) {
        // f = kemajuan waktu perjalanan; pf = seberapa jauh posisi sudah di rute.
        val f = (t / DRAW_PORTION).coerceIn(0f, 1f)
        val pf = sample(frac, f)
        canvas.drawColor(BACKGROUND)

        val date = SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("id", "ID"))
            .format(Date(ride.startedAt))
        text(canvas, "RIDETRACK", 72f, 100f, 40f, ORANGE, bold = true, spacing = 0.15f)
        text(canvas, date, 72f, 148f, 30f, SOFT)

        if (length > 0f) {
            linePaint.color = Color.argb(45, 255, 255, 255)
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
            graph(
                canvas, speedRect, speed, speedMax, f, ORANGE,
                "KECEPATAN (KM/J)", formatNumber(sample(speed, f))
            )
            val distances = FloatArray(SAMPLES) { frac[it] * ride.distance / 1000f }
            graph(
                canvas, distRect, distances, ride.distance / 1000f, f, YELLOW,
                "JARAK (KM)", formatNumber(km, 2)
            )
        }

        stat(canvas, 72f, 965f, "JARAK (KM)", formatNumber(km, 2))
        stat(canvas, 240f, 965f, "WAKTU", formatDuration((ride.seconds * f).toLong()))
        stat(canvas, 440f, 965f, "RATA-RATA KM/J", formatNumber(ride.avgSpeed))
        stat(canvas, 660f, 965f, "TERCEPAT KM/J", formatNumber(ride.maxSpeed))
    }
}

// Pratinjau animasi yang berulang terus di layar.
@Composable
fun RouteMotionPreview(ride: Ride, modifier: Modifier = Modifier) {
    val motion = remember(ride) { RouteMotion(ride) }
    val time = remember(ride) { Animatable(0f) }
    LaunchedEffect(motion) {
        while (true) {
            time.snapTo(0f)
            time.animateTo(1f, tween(RouteMotion.TOTAL_MS, easing = LinearEasing))
            delay(800)
        }
    }
    Canvas(modifier.aspectRatio(RouteMotion.WIDTH.toFloat() / RouteMotion.HEIGHT)) {
        val t = time.value
        drawIntoCanvas { c ->
            val canvas = c.nativeCanvas
            canvas.save()
            val s = size.width / RouteMotion.WIDTH
            canvas.scale(s, s)
            motion.draw(canvas, t)
            canvas.restore()
        }
    }
}

// Mengubah animasi menjadi video MP4, menyimpannya ke galeri (Movies/RideTrack), lalu membuka menu bagikan.
object MotionExport {
    suspend fun share(context: Context, ride: Ride): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false

        val uri = withContext(Dispatchers.IO) {
            val temp = File(context.cacheDir, "motion_${ride.startedAt}.mp4")
            try {
                runCatching {
                    encode(ride, temp)
                    saveToGallery(context, ride, temp)
                }.getOrNull()
            } finally {
                temp.delete()
            }
        } ?: return false

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, "Bagikan animasi rute").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }

    private fun saveToGallery(context: Context, ride: Ride, source: File): android.net.Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "RideTrack_${ride.startedAt}_rute.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RideTrack")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Gagal membuat file")
        try {
            resolver.openOutputStream(target)!!.use { out ->
                source.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(target, values, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
        return target
    }

    private fun encode(ride: Ride, output: File) {
        val motion = RouteMotion(ride)
        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, RouteMotion.WIDTH, RouteMotion.HEIGHT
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
}
