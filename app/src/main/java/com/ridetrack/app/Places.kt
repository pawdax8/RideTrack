package com.ridetrack.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.roundToInt

data class Place(
    val name: String,
    val lat: Double,
    val lon: Double,
    val kind: String,
    val distance: Float,
    val hours: String?,
    val cuisine: String?
)

enum class PlaceCategory(val label: String) {
    COFFEE("KOPI"),
    BREAKFAST("SARAPAN"),
    FOOD("MAKAN"),
    FAVORITES("FAVORIT")
}

// Data tempat dari OpenStreetMap lewat Overpass API (gratis, tanpa API key, tanpa rating).
// Kedua server ditanya bersamaan dan jawaban tercepat yang dipakai.
object PlaceFinder {
    private val servers = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun query(category: PlaceCategory, lat: Double, lon: Double, radius: Int): String {
        // Pencarian dalam kotak lebih ringan bagi server daripada pencarian melingkar.
        val dLat = radius / 111_320.0
        val dLon = radius / (111_320.0 * cos(Math.toRadians(lat)))
        val around = String.format(
            Locale.US, "(%.5f,%.5f,%.5f,%.5f)",
            lat - dLat, lon - dLon, lat + dLat, lon + dLon
        )
        val body = when (category) {
            PlaceCategory.COFFEE -> "nwr[\"amenity\"=\"cafe\"]$around;"
            PlaceCategory.BREAKFAST ->
                "nwr[\"shop\"=\"bakery\"]$around;" +
                    "nwr[\"cuisine\"~\"breakfast|brunch|bubur\"]$around;" +
                    "nwr[\"amenity\"~\"^(restaurant|cafe|fast_food|food_court)\$\"]" +
                    "[\"name\"~\"bubur|sarapan|lontong|uduk|breakfast|kupat|nasi kuning|soto\",i]$around;"
            PlaceCategory.FOOD ->
                "nwr[\"amenity\"~\"^(restaurant|fast_food|food_court)\$\"]$around;"
            PlaceCategory.FAVORITES -> ""
        }
        return "[out:json][timeout:12];($body);out center qt 150;"
    }

    // Mengembalikan null bila semua server gagal (misalnya tidak ada internet).
    suspend fun find(
        category: PlaceCategory, lat: Double, lon: Double, radius: Int = 3000
    ): List<Place>? {
        val q = query(category, lat, lon, radius)
        val first = CompletableDeferred<List<Place>?>()
        val failures = AtomicInteger(0)
        servers.forEach { server ->
            scope.launch {
                val result = runCatching { parse(post(server, q), lat, lon, radius) }.getOrNull()
                if (result != null) {
                    first.complete(result)
                } else if (failures.incrementAndGet() == servers.size) {
                    first.complete(null)
                }
            }
        }
        return first.await()
    }

    private fun post(server: String, query: String): String {
        val connection = URL(server).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 6000
            connection.readTimeout = 15000
            connection.setRequestProperty("User-Agent", "RideTrack/1.0 (Android)")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use {
                it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray())
            }
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(raw: String, originLat: Double, originLon: Double, radius: Int): List<Place> {
        val elements = JSONObject(raw).getJSONArray("elements")
        val result = mutableListOf<Place>()
        for (i in 0 until elements.length()) {
            val element = elements.getJSONObject(i)
            val tags = element.optJSONObject("tags") ?: continue
            val name = tags.optString("name").trim()
            if (name.isEmpty()) continue

            val center = element.optJSONObject("center")
            val lat = if (element.has("lat")) element.getDouble("lat") else center?.optDouble("lat") ?: continue
            val lon = if (element.has("lon")) element.getDouble("lon") else center?.optDouble("lon") ?: continue
            if (lat.isNaN() || lon.isNaN()) continue

            val distance = FloatArray(1)
            Location.distanceBetween(originLat, originLon, lat, lon, distance)
            // Kotak pencarian lebih luas di pojoknya daripada lingkaran, jadi yang terlalu jauh dibuang.
            if (distance[0] > radius) continue

            val kind = when {
                tags.optString("amenity") == "cafe" -> "Kafe"
                tags.optString("shop") == "bakery" -> "Toko roti"
                tags.optString("amenity") == "restaurant" -> "Restoran"
                tags.optString("amenity") == "fast_food" -> "Makanan cepat saji"
                tags.optString("amenity") == "food_court" -> "Pujasera"
                else -> "Tempat makan"
            }

            result += Place(
                name = name,
                lat = lat,
                lon = lon,
                kind = kind,
                distance = distance[0],
                hours = tags.optString("opening_hours").ifBlank { null },
                cuisine = tags.optString("cuisine").ifBlank { null }
                    ?.replace(";", ", ")?.replace("_", " ")
            )
        }
        return result.distinctBy { it.name to (it.lat * 1000).toInt() to (it.lon * 1000).toInt() }
            .sortedBy { it.distance }
            .take(40)
    }
}

data class CachedPlaces(val places: List<Place>, val savedAt: Long)

// Hasil pencarian terakhir disimpan di HP, jadi dibuka lagi langsung tampil (bahkan saat offline).
object PlaceCache {
    private fun file(
        context: Context, category: PlaceCategory, lat: Double, lon: Double, radius: Int
    ): File {
        // Kotak sekitar 2 km: pencarian dari posisi yang berdekatan memakai cache yang sama.
        val cell = "${(lat * 50).roundToInt()}_${(lon * 50).roundToInt()}"
        val dir = File(context.cacheDir, "places").apply { mkdirs() }
        return File(dir, "${category.name}_${radius}_$cell.json")
    }

    fun load(
        context: Context, category: PlaceCategory, lat: Double, lon: Double, radius: Int
    ): CachedPlaces? = runCatching {
        val json = JSONObject(file(context, category, lat, lon, radius).readText())
        val array = json.getJSONArray("items")
        val places = List(array.length()) {
            val item = array.getJSONObject(it)
            val placeLat = item.getDouble("lat")
            val placeLon = item.getDouble("lon")
            val distance = FloatArray(1)
            Location.distanceBetween(lat, lon, placeLat, placeLon, distance)
            Place(
                name = item.getString("name"),
                lat = placeLat,
                lon = placeLon,
                kind = item.getString("kind"),
                distance = distance[0],
                hours = item.optString("hours").ifBlank { null },
                cuisine = item.optString("cuisine").ifBlank { null }
            )
        }.sortedBy { it.distance }
        CachedPlaces(places, json.getLong("savedAt"))
    }.getOrNull()

    fun save(
        context: Context, category: PlaceCategory, lat: Double, lon: Double, radius: Int,
        places: List<Place>
    ) {
        runCatching {
            val array = JSONArray()
            places.forEach {
                array.put(
                    JSONObject()
                        .put("name", it.name)
                        .put("lat", it.lat)
                        .put("lon", it.lon)
                        .put("kind", it.kind)
                        .put("hours", it.hours ?: "")
                        .put("cuisine", it.cuisine ?: "")
                )
            }
            val json = JSONObject()
                .put("savedAt", System.currentTimeMillis())
                .put("items", array)
            file(context, category, lat, lon, radius).writeText(json.toString())
        }
    }
}

// Membuka navigasi mode sepeda di Google Maps, atau aplikasi peta lain bila tidak ada.
private fun openRoute(context: Context, name: String, lat: Double, lon: Double) {
    val navigation = Intent(
        Intent.ACTION_VIEW,
        Uri.parse("google.navigation:q=$lat,$lon&mode=b")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(navigation)
    } catch (e: ActivityNotFoundException) {
        val geo = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(name)})")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(geo)
        } catch (e2: ActivityNotFoundException) {
            Toast.makeText(context, "Tidak ada aplikasi peta di HP ini", Toast.LENGTH_LONG).show()
        }
    }
}

private fun formatDistance(meters: Float): String =
    if (meters < 1000f) "${meters.toInt()} m" else formatNumber(meters / 1000f) + " km"

@Composable
fun PlacesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val orange = Color(0xFFFF6B00)

    var category by remember { mutableStateOf(PlaceCategory.COFFEE) }
    var places by remember { mutableStateOf<List<Place>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var noLocation by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var origin by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var radius by remember { mutableIntStateOf(3000) }
    var updatedAt by remember { mutableStateOf<Long?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    var favorites by remember { mutableStateOf(FavoriteStore.list(context)) }
    var editing by remember { mutableStateOf<SavedPlace?>(null) }
    var deleting by remember { mutableStateOf<SavedPlace?>(null) }

    BackHandler(onBack = onClose)

    LaunchedEffect(category, reload, radius) {
        places = null
        failed = false
        noLocation = false
        updatedAt = null
        refreshing = false
        origin = weatherLocation(context)
        if (category == PlaceCategory.FAVORITES) return@LaunchedEffect

        val position = origin
        if (position == null) {
            noLocation = true
            return@LaunchedEffect
        }

        // Tampilkan hasil lama dulu (instan), lalu perbarui di latar belakang bila sudah > 30 menit.
        val cached = withContext(Dispatchers.IO) {
            PlaceCache.load(context, category, position.first, position.second, radius)
        }
        if (cached != null) {
            places = cached.places
            updatedAt = cached.savedAt
        }
        val age = if (cached != null) System.currentTimeMillis() - cached.savedAt else Long.MAX_VALUE
        if (age > 30 * 60 * 1000L) {
            refreshing = true
            val result = PlaceFinder.find(category, position.first, position.second, radius)
            if (result != null) {
                withContext(Dispatchers.IO) {
                    PlaceCache.save(context, category, position.first, position.second, radius, result)
                }
                places = result
                updatedAt = System.currentTimeMillis()
            } else if (cached == null) {
                failed = true
            }
            refreshing = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        ScreenHeader("KOPI & SARAPAN", onBack = onClose) {
            StatusPill("GPS", if (origin != null) RideTrackPalette.green else RideTrackPalette.amber)
        }
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PlaceCategory.values().forEach { item ->
                val selected = item == category
                Button(
                    onClick = { category = item },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) orange else RideTrackPalette.elevated,
                        contentColor = if (selected) Color.White else RideTrackPalette.secondaryText
                    )
                ) {
                    Text(item.label, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            if (category == PlaceCategory.FAVORITES) {
                "Tempat yang kamu simpan sendiri, lengkap dengan rating dan catatan."
            } else {
                "Radius ${radius / 1000} km dari posisimu. Data OpenStreetMap, tanpa rating dan bisa belum lengkap."
            },
            color = RideTrackPalette.secondaryText,
            fontSize = 11.sp
        )
        if (category != PlaceCategory.FAVORITES) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val stamp = updatedAt
                val minutes = if (stamp != null) (System.currentTimeMillis() - stamp) / 60_000 else 0L
                Text(
                    when {
                        refreshing && places != null -> "Memperbarui..."
                        stamp == null -> ""
                        minutes < 1 -> "Diperbarui baru saja"
                        minutes < 60 -> "Diperbarui $minutes menit lalu"
                        else -> "Diperbarui ${minutes / 60} jam lalu"
                    },
                    color = RideTrackPalette.mutedText,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { radius = if (radius < 8000) 8000 else 3000 }) {
                    Text(
                        if (radius < 8000) "CARI LEBIH JAUH (8 KM)" else "KEMBALI KE 3 KM",
                        color = orange,
                        fontSize = 11.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))

        if (category == PlaceCategory.FAVORITES) {
            Button(
                onClick = {
                    val position = origin ?: weatherLocation(context)
                    if (position == null) {
                        Toast.makeText(
                            context, "Lokasi belum tersedia. Nyalakan GPS dulu.", Toast.LENGTH_LONG
                        ).show()
                    } else {
                        editing = SavedPlace(name = "", lat = position.first, lon = position.second)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RideTrackPalette.elevated)
            ) {
                Text("+ SIMPAN LOKASI SAAT INI", color = orange, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))

            val here = origin
            fun meters(place: SavedPlace): Float? = here?.let {
                val result = FloatArray(1)
                Location.distanceBetween(it.first, it.second, place.lat, place.lon, result)
                result[0]
            }
            val sorted = favorites.sortedWith(
                compareByDescending<SavedPlace> { it.rating }.thenBy { meters(it) ?: Float.MAX_VALUE }
            )

            if (sorted.isEmpty()) {
                Text(
                    "Belum ada tempat tersimpan. Berdiri di warung atau kafe favoritmu, lalu tap tombol di atas. " +
                        "Kamu juga bisa menyimpan tempat dari tab KOPI, SARAPAN, atau MAKAN.",
                    color = RideTrackPalette.secondaryText
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(sorted) { place ->
                        SurfaceCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp, end = 8.dp)) {
                            Text(place.name, color = Color.White, fontWeight = FontWeight.Bold)
                            Text(
                                if (place.rating > 0) stars(place.rating) else "Belum dinilai",
                                color = orange,
                                fontSize = 15.sp
                            )
                            meters(place)?.let {
                                Text(formatDistance(it), color = RideTrackPalette.secondaryText, fontSize = 12.sp)
                            }
                            if (place.note.isNotBlank()) {
                                Text(place.note, color = RideTrackPalette.secondaryText, fontSize = 13.sp)
                            }
                            Row {
                                TextButton(onClick = { openRoute(context, place.name, place.lat, place.lon) }) {
                                    Text("RUTE", color = orange, fontWeight = FontWeight.Bold)
                                }
                                TextButton(onClick = { editing = place }) {
                                    Text("UBAH", color = Color.Gray)
                                }
                                TextButton(onClick = { deleting = place }) {
                                    Text("HAPUS", color = Color(0xFFFF5252))
                                }
                            }
                            }
                        }
                    }
                }
            }
        } else {
            val list = places
            when {
                noLocation -> StatusMessage(
                    "Lokasi belum tersedia. Nyalakan GPS dan beri izin lokasi.",
                    onRetry = { reload++ }
                )
                failed -> StatusMessage(
                    "Gagal memuat tempat. Cek koneksi internet.",
                    onRetry = { reload++ }
                )
                list == null -> Text("Mencari tempat terdekat...", color = Color.Gray)
                list.isEmpty() -> Text("Tidak ada tempat ditemukan dalam ${radius / 1000} km.", color = Color.Gray)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list) { place ->
                        // Rating pribadi muncul bila tempat ini sudah kamu simpan (nama sama).
                        val saved = favorites.firstOrNull { it.name.equals(place.name, ignoreCase = true) }
                        SurfaceCard(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                            Column(Modifier.weight(1f)) {
                                Text(place.name, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(
                                    formatDistance(place.distance) + "  •  " + place.kind,
                                    color = orange,
                                    fontSize = 13.sp
                                )
                                if (saved != null && saved.rating > 0) {
                                    Text(
                                        "Nilaimu: " + stars(saved.rating),
                                        color = orange,
                                        fontSize = 13.sp
                                    )
                                }
                                place.cuisine?.let {
                                    Text(it, color = RideTrackPalette.secondaryText, fontSize = 12.sp)
                                }
                                place.hours?.let {
                                    Text("Jam: $it", color = RideTrackPalette.secondaryText, fontSize = 12.sp)
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                TextButton(onClick = { openRoute(context, place.name, place.lat, place.lon) }) {
                                    Text("RUTE", color = orange, fontWeight = FontWeight.Bold)
                                }
                                TextButton(onClick = {
                                    editing = saved ?: SavedPlace(
                                        name = place.name, lat = place.lat, lon = place.lon
                                    )
                                }) {
                                    Text(if (saved != null) "UBAH" else "SIMPAN", color = Color.Gray)
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { draft ->
        PlaceEditor(
            initial = draft,
            onSave = {
                FavoriteStore.save(context, it)
                favorites = FavoriteStore.list(context)
                editing = null
            },
            onDismiss = { editing = null }
        )
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Hapus tempat?") },
            text = { Text("\"${target.name}\" akan dihapus dari favorit.") },
            confirmButton = {
                TextButton(onClick = {
                    FavoriteStore.delete(context, target.id)
                    favorites = FavoriteStore.list(context)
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
private fun StatusMessage(text: String, onRetry: () -> Unit) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Text(text, color = RideTrackPalette.secondaryText)
            TextButton(onClick = onRetry) { Text("COBA LAGI", color = RideTrackPalette.orange) }
        }
    }
}
