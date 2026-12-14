package com.ridetrack.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.location.Location
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Rute buatan sendiri: titik-titik yang kamu ketuk di peta, disimpan di HP.
data class PlannedRoute(
    val id: Long = 0L,
    val name: String,
    val points: List<RoutePoint>
) {
    // Jarak dihitung lurus antar titik, jadi makin rapat titiknya makin akurat.
    val distance: Float get() = routeLength(points)
}

fun routeLength(points: List<RoutePoint>): Float {
    var total = 0f
    val result = FloatArray(1)
    for (i in 1 until points.size) {
        Location.distanceBetween(
            points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon, result
        )
        total += result[0]
    }
    return total
}

// Jarak terdekat (meter) dari satu posisi ke garis rute. null bila rute kosong.
fun distanceToRoute(lat: Double, lon: Double, plan: List<RoutePoint>): Float? {
    if (plan.isEmpty()) return null
    val metersPerLat = 111_320.0
    val metersPerLon = 111_320.0 * cos(Math.toRadians(lat))
    // Posisi dijadikan titik asal (0, 0), semua titik rute diubah ke meter.
    fun x(p: RoutePoint) = (p.lon - lon) * metersPerLon
    fun y(p: RoutePoint) = (p.lat - lat) * metersPerLat

    if (plan.size == 1) return hypot(x(plan[0]), y(plan[0])).toFloat()

    var best = Double.MAX_VALUE
    for (i in 1 until plan.size) {
        val ax = x(plan[i - 1])
        val ay = y(plan[i - 1])
        val dx = x(plan[i]) - ax
        val dy = y(plan[i]) - ay
        val lengthSquared = dx * dx + dy * dy
        val t = if (lengthSquared == 0.0) 0.0 else ((-ax * dx - ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
        best = min(best, hypot(ax + t * dx, ay + t * dy))
    }
    return best.toFloat()
}

object RouteLibrary {
    private fun file(context: Context) = File(context.filesDir, "routes.json")

    fun list(context: Context): List<PlannedRoute> = runCatching {
        val array = JSONArray(file(context).readText())
        List(array.length()) {
            val item = array.getJSONObject(it)
            val points = item.getJSONArray("points")
            PlannedRoute(
                id = item.getLong("id"),
                name = item.getString("name"),
                points = List(points.length()) { index ->
                    val point = points.getJSONArray(index)
                    RoutePoint(point.getDouble(0), point.getDouble(1))
                }
            )
        }
    }.getOrDefault(emptyList())

    // Menyimpan rute baru (id = 0) atau memperbarui yang sudah ada.
    fun save(context: Context, route: PlannedRoute): PlannedRoute {
        val saved = if (route.id == 0L) route.copy(id = System.currentTimeMillis()) else route
        val current = list(context)
        val updated = if (current.any { it.id == saved.id }) {
            current.map { if (it.id == saved.id) saved else it }
        } else {
            current + saved
        }
        write(context, updated)
        return saved
    }

    fun delete(context: Context, id: Long) {
        write(context, list(context).filter { it.id != id })
    }

    private fun write(context: Context, routes: List<PlannedRoute>) {
        val array = JSONArray()
        routes.forEach { route ->
            val points = JSONArray()
            route.points.forEach { points.put(JSONArray().put(it.lat).put(it.lon)) }
            array.put(
                JSONObject()
                    .put("id", route.id)
                    .put("name", route.name)
                    .put("points", points)
            )
        }
        // Tulis ke file sementara dulu agar data tidak rusak bila aplikasi terhenti.
        val target = file(context)
        val temp = File(target.path + ".tmp")
        runCatching {
            temp.writeText(array.toString())
            temp.renameTo(target)
        }
    }
}

// Rute yang dipilih untuk diikuti saat gowes.
object ActiveRoute {
    var selected by mutableStateOf<PlannedRoute?>(null)

    private fun file(context: Context) = File(context.filesDir, "active_route.txt")

    fun restore(context: Context) {
        runCatching {
            val id = file(context).readText().trim().toLong()
            selected = RouteLibrary.list(context).firstOrNull { it.id == id }
        }
    }

    fun select(context: Context, route: PlannedRoute?) {
        selected = route
        runCatching {
            if (route == null) file(context).delete() else file(context).writeText(route.id.toString())
        }
    }
}

// Titik rute di atas peta: hijau = awal, merah = akhir, oranye = titik tengah.
private class DotsOverlay : Overlay() {
    var points: List<GeoPoint> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pixel = Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || points.isEmpty()) return
        val projection = mapView.projection
        points.forEachIndexed { index, geo ->
            projection.toPixels(geo, pixel)
            val x = pixel.x.toFloat()
            val y = pixel.y.toFloat()
            val isStart = index == 0
            val isEnd = index == points.lastIndex && points.size > 1
            val radius = if (isStart || isEnd) 16f else 9f

            paint.color = android.graphics.Color.WHITE
            canvas.drawCircle(x, y, radius + 4f, paint)
            paint.color = when {
                isStart -> android.graphics.Color.rgb(76, 175, 80)
                isEnd -> android.graphics.Color.rgb(244, 67, 54)
                else -> android.graphics.Color.rgb(255, 107, 0)
            }
            canvas.drawCircle(x, y, radius, paint)
        }
    }
}

@Composable
fun RoutesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val orange = Color(0xFFFF6B00)

    var routes by remember { mutableStateOf(RouteLibrary.list(context)) }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PlannedRoute?>(null) }
    var deleting by remember { mutableStateOf<PlannedRoute?>(null) }

    if (creating || editing != null) {
        RouteEditor(
            initial = editing,
            onClose = {
                creating = false
                editing = null
            },
            onSaved = { route ->
                val saved = RouteLibrary.save(context, route)
                routes = RouteLibrary.list(context)
                // Bila rute yang sedang dipakai diubah, perbarui juga pilihannya.
                if (ActiveRoute.selected?.id == saved.id) ActiveRoute.select(context, saved)
                creating = false
                editing = null
            }
        )
        return
    }

    BackHandler(onBack = onClose)

    Column(
        Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        ScreenHeader("RUTE & NAVIGASI", onBack = onClose) {
            TextButton(onClick = { creating = true }) {
                Text("+ BARU", color = orange, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(14.dp))
        SurfaceCard(Modifier.fillMaxWidth()) {
            Text(
                "Pilih satu rute untuk dipandu saat gowes. RideTrack akan menampilkan jalur dan memberi peringatan ketika kamu keluar rute.",
                color = RideTrackPalette.secondaryText,
                fontSize = 13.sp,
                modifier = Modifier.padding(16.dp)
            )
        }
        Spacer(Modifier.height(12.dp))

        if (routes.isEmpty()) {
            EmptyState("Belum ada rute. Tap + BARU untuk membuat rute pertamamu.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(routes) { route ->
                    val active = ActiveRoute.selected?.id == route.id
                    SurfaceCard(Modifier.fillMaxWidth(), active = active) {
                        Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(route.name, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (active) StatusPill("AKTIF", RideTrackPalette.green)
                        }
                        Text(
                            formatNumber(route.distance / 1000f, 2) + " km  •  " +
                                route.points.size + " titik",
                            color = RideTrackPalette.orange,
                            fontSize = 13.sp
                        )
                        if (active) {
                            Text("✓ Dipakai untuk perjalanan", color = RideTrackPalette.green, fontSize = 12.sp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                ActiveRoute.select(context, if (active) null else route)
                            }) {
                                Text(
                                    if (active) "LEPAS" else "PAKAI",
                                    color = orange,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            TextButton(onClick = { editing = route }) {
                                Text("UBAH", color = Color.Gray)
                            }
                            TextButton(onClick = { deleting = route }) {
                                Text("HAPUS", color = Color(0xFFFF5252))
                            }
                        }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Hapus rute?") },
            text = { Text("\"${target.name}\" akan dihapus permanen.") },
            confirmButton = {
                TextButton(onClick = {
                    RouteLibrary.delete(context, target.id)
                    if (ActiveRoute.selected?.id == target.id) ActiveRoute.select(context, null)
                    routes = RouteLibrary.list(context)
                    deleting = null
                }) { Text("HAPUS") }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("BATAL") }
            }
        )
    }
}

@Composable
private fun RouteEditor(
    initial: PlannedRoute?,
    onClose: () -> Unit,
    onSaved: (PlannedRoute) -> Unit
) {
    val context = LocalContext.current
    val orange = Color(0xFFFF6B00)

    val points = remember {
        mutableStateListOf<RoutePoint>().apply { initial?.let { addAll(it.points) } }
    }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(initial?.name ?: "") }

    BackHandler(onBack = onClose)

    val dots = remember { DotsOverlay() }
    val map = remember {
        Configuration.getInstance().apply {
            setUserAgentValue(context.packageName)
            setOsmdroidBasePath(File(context.cacheDir, "osmdroid"))
            setOsmdroidTileCache(File(context.cacheDir, "osmdroid/tiles"))
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            setMultiTouchControls(true)

            val here = initial?.points?.firstOrNull()?.let { it.lat to it.lon } ?: weatherLocation(context)
            if (here != null) {
                controller.setZoom(15.0)
                controller.setCenter(GeoPoint(here.first, here.second))
            } else {
                controller.setZoom(5.0)
                controller.setCenter(GeoPoint(-2.5, 118.0))
            }

            // Ketuk peta = tambah titik rute. Geser dan cubit tetap memindahkan peta.
            overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                    points.add(RoutePoint(p.latitude, p.longitude))
                    return true
                }

                override fun longPressHelper(p: GeoPoint): Boolean = false
            }))
        }
    }
    val line = remember {
        Polyline(map).apply {
            outlinePaint.color = android.graphics.Color.rgb(255, 107, 0)
            outlinePaint.strokeWidth = 10f
            map.overlays.add(this)
            map.overlays.add(dots)
        }
    }

    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause() }
    }

    // Gambar ulang garis dan titik setiap kali titik bertambah atau berkurang.
    LaunchedEffect(points.size) {
        val geo = points.map { GeoPoint(it.lat, it.lon) }
        line.setPoints(geo)
        dots.points = geo
        map.invalidate()
    }

    // Rute yang diubah langsung diperbesar agar seluruhnya terlihat.
    LaunchedEffect(Unit) {
        if (initial != null && initial.points.size >= 2) {
            map.zoomToBoundingBox(
                BoundingBox.fromGeoPoints(initial.points.map { GeoPoint(it.lat, it.lon) }),
                false,
                80
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose) { Text("‹ KEMBALI", color = RideTrackPalette.secondaryText) }
            TextButton(enabled = points.size >= 2, onClick = { naming = true }) {
                Text("SIMPAN RUTE", color = if (points.size >= 2) orange else RideTrackPalette.mutedText, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            "Ketuk peta untuk menambah titik rute. Geser dan cubit untuk memindahkan peta. " +
                "Ketuk lebih rapat di tikungan agar jarak lebih akurat.",
            color = RideTrackPalette.secondaryText,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
        )

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
        ) {
            AndroidView(factory = { map }, modifier = Modifier.matchParentSize())
            Text(
                text = "© OpenStreetMap",
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color(0x99000000))
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            SurfaceCard(Modifier.fillMaxWidth(), active = points.size >= 2) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Overline("RUTE YANG DIBUAT")
                        Text(formatNumber(routeLength(points) / 1000f, 2) + " km", color = orange, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("${points.size} titik", color = RideTrackPalette.secondaryText, fontSize = 13.sp)
                }
            }
            Row {
                TextButton(onClick = { if (points.isNotEmpty()) points.removeAt(points.lastIndex) }) {
                    Text("URUNGKAN", color = Color.White)
                }
                TextButton(onClick = { points.clear() }) {
                    Text("HAPUS SEMUA", color = Color(0xFFFF5252))
                }
                TextButton(onClick = {
                    val here = weatherLocation(context)
                    if (here == null) {
                        Toast.makeText(context, "Lokasi belum tersedia. Nyalakan GPS dulu.", Toast.LENGTH_LONG).show()
                    } else {
                        map.controller.animateTo(GeoPoint(here.first, here.second))
                    }
                }) {
                    Text("LOKASIKU", color = orange)
                }
            }
        }
    }

    if (naming) {
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Nama rute") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Contoh: Pagi ke Bukit") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        naming = false
                        onSaved(
                            PlannedRoute(
                                id = initial?.id ?: 0L,
                                name = name.trim(),
                                points = points.toList()
                            )
                        )
                    }
                ) { Text("SIMPAN") }
            },
            dismissButton = {
                TextButton(onClick = { naming = false }) { Text("BATAL") }
            }
        )
    }
}
