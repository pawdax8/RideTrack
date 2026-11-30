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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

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
object PlaceFinder {
    private val servers = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )

    private fun query(category: PlaceCategory, lat: Double, lon: Double, radius: Int): String {
        val around = String.format(Locale.US, "(around:%d,%.5f,%.5f)", radius, lat, lon)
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
        return "[out:json][timeout:25];($body);out center tags 100;"
    }

    // Mengembalikan null bila semua server gagal (misalnya tidak ada internet).
    suspend fun find(
        category: PlaceCategory, lat: Double, lon: Double, radius: Int = 5000
    ): List<Place>? = withContext(Dispatchers.IO) {
        val q = query(category, lat, lon, radius)
        for (server in servers) {
            val raw = runCatching { post(server, q) }.getOrNull() ?: continue
            val parsed = runCatching { parse(raw, lat, lon) }.getOrNull()
            if (parsed != null) return@withContext parsed
        }
        null
    }

    private fun post(server: String, query: String): String {
        val connection = URL(server).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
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

    private fun parse(raw: String, originLat: Double, originLon: Double): List<Place> {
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

            val kind = when {
                tags.optString("amenity") == "cafe" -> "Kafe"
                tags.optString("shop") == "bakery" -> "Toko roti"
                tags.optString("amenity") == "restaurant" -> "Restoran"
                tags.optString("amenity") == "fast_food" -> "Makanan cepat saji"
                tags.optString("amenity") == "food_court" -> "Pujasera"
                else -> "Tempat makan"
            }
            val distance = FloatArray(1)
            Location.distanceBetween(originLat, originLon, lat, lon, distance)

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

    var favorites by remember { mutableStateOf(FavoriteStore.list(context)) }
    var editing by remember { mutableStateOf<SavedPlace?>(null) }
    var deleting by remember { mutableStateOf<SavedPlace?>(null) }

    BackHandler(onBack = onClose)

    LaunchedEffect(category, reload) {
        places = null
        failed = false
        noLocation = false
        origin = weatherLocation(context)
        if (category == PlaceCategory.FAVORITES) return@LaunchedEffect

        val position = origin
        if (position == null) {
            noLocation = true
            return@LaunchedEffect
        }
        val result = PlaceFinder.find(category, position.first, position.second)
        if (result == null) failed = true else places = result
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF101010))
            .systemBarsPadding()
            .padding(20.dp)
    ) {
        TextButton(onClick = onClose) { Text("← KEMBALI") }
        Text(
            "KOPI & SARAPAN",
            color = orange,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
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
                        containerColor = if (selected) orange else Color(0xFF2A2A2A)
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
                "Radius 5 km dari posisimu. Data OpenStreetMap, tanpa rating dan bisa belum lengkap."
            },
            color = Color.Gray,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(12.dp))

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
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A))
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
                    color = Color.Gray
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(sorted) { place ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1C1C1C), RoundedCornerShape(12.dp))
                                .padding(start = 16.dp, top = 12.dp, bottom = 4.dp, end = 8.dp)
                        ) {
                            Text(place.name, color = Color.White, fontWeight = FontWeight.Bold)
                            Text(
                                if (place.rating > 0) stars(place.rating) else "Belum dinilai",
                                color = orange,
                                fontSize = 15.sp
                            )
                            meters(place)?.let {
                                Text(formatDistance(it), color = Color.Gray, fontSize = 12.sp)
                            }
                            if (place.note.isNotBlank()) {
                                Text(place.note, color = Color.Gray, fontSize = 13.sp)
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
                list.isEmpty() -> Text("Tidak ada tempat ditemukan dalam 5 km.", color = Color.Gray)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list) { place ->
                        // Rating pribadi muncul bila tempat ini sudah kamu simpan (nama sama).
                        val saved = favorites.firstOrNull { it.name.equals(place.name, ignoreCase = true) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1C1C1C), RoundedCornerShape(12.dp))
                                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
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
                                    Text(it, color = Color.Gray, fontSize = 12.sp)
                                }
                                place.hours?.let {
                                    Text("Jam: $it", color = Color.Gray, fontSize = 12.sp)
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
    Column {
        Text(text, color = Color.Gray)
        TextButton(onClick = onRetry) { Text("COBA LAGI", color = Color(0xFFFF6B00)) }
    }
}
