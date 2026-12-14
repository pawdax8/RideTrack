package com.ridetrack.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatDate(time: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale("id", "ID")).format(Date(time))

// Jarak diasumsikan dalam meter.
private fun formatKm(meters: Float): String = "%.2f km".format(meters / 1000f)

@Composable
fun HistoryScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var rides by remember { mutableStateOf<List<Ride>?>(null) }
    var selected by remember { mutableStateOf<Ride?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        rides = withContext(Dispatchers.IO) { RideStore.list(context) }
    }

    BackHandler {
        if (selected != null) selected = null else onClose()
    }

    val ride = selected
    if (ride != null) {
        RideDetail(
            ride,
            onBack = { selected = null },
            onDelete = {
                RideStore.delete(context, ride)
                selected = null
                reload++
            }
        )
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        ScreenHeader("RIWAYAT GOWES", onBack = onClose) {
            Surface(
                shape = RoundedCornerShape(100.dp),
                color = RideTrackPalette.elevated,
                border = BorderStroke(1.dp, RideTrackPalette.border)
            ) {
                Text(
                    "${rides?.size ?: 0}",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    color = RideTrackPalette.orange,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        val list = rides
        when {
            list == null -> EmptyState("MEMUAT RIWAYAT…")
            list.isEmpty() -> EmptyState("Belum ada perjalanan. Mulai gowes pertama kamu dari dashboard.")
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list) { item ->
                    SurfaceCard(
                        Modifier
                            .fillMaxWidth()
                            .clickable { selected = item }
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(formatDate(item.startedAt), color = RideTrackPalette.primaryText, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text("›", color = RideTrackPalette.orange, fontSize = 26.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "${formatKm(item.distance)}  •  ${formatDuration(item.seconds)}",
                                color = RideTrackPalette.orange,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Rata-rata ${formatNumber(item.avgSpeed)} km/j  •  Tercepat ${formatNumber(item.maxSpeed)} km/j",
                                color = RideTrackPalette.secondaryText,
                                fontSize = 13.sp
                            )
                            Text(
                                "Naik ${formatNumber(item.elevationGain, 0)} m  •  Maks ${formatNumber(item.maxElevation, 0)} m",
                                color = RideTrackPalette.secondaryText,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RideDetail(ride: Ride, onBack: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var animating by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var motionStyle by remember { mutableStateOf(MotionStyle.WIDE_GRAFIK) }
    var transparent by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        ScreenHeader(formatDate(ride.startedAt), onBack = onBack) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { animating = true }) { Text("ANIMASI", color = RideTrackPalette.orange, fontSize = 11.sp) }
                TextButton(onClick = { picking = true }) { Text("BAGIKAN", color = RideTrackPalette.orange, fontSize = 11.sp) }
                TextButton(onClick = { confirm = true }) { Text("HAPUS", color = RideTrackPalette.red, fontSize = 11.sp) }
            }
        }
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricCard("JARAK", formatKm(ride.distance), Modifier.weight(1f), RideTrackPalette.orange)
            MetricCard("WAKTU TOTAL", formatDuration(ride.seconds), Modifier.weight(1f), RideTrackPalette.orange)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricCard("WAKTU GERAK", formatDuration(ride.movingSeconds), Modifier.weight(1f), RideTrackPalette.orange)
            MetricCard("RATA-RATA", formatNumber(ride.avgSpeed) + " km/j", Modifier.weight(1f), RideTrackPalette.orange)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricCard("TERCEPAT", formatNumber(ride.maxSpeed) + " km/j", Modifier.weight(1f), RideTrackPalette.orange)
            MetricCard("KENAIKAN", formatNumber(ride.elevationGain, 0) + " m", Modifier.weight(1f), RideTrackPalette.orange)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricCard("ELEVASI MAKS", formatNumber(ride.maxElevation, 0) + " m", Modifier.weight(1f), RideTrackPalette.orange)
            MetricCard("TITIK RUTE", ride.points.size.toString(), Modifier.weight(1f), RideTrackPalette.orange)
        }
        Spacer(Modifier.height(16.dp))

        RouteMap(
            points = ride.points,
            follow = false,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }

    if (animating) {
        AlertDialog(
            onDismissRequest = { if (!exporting) animating = false },
            title = { Text("Animasi rute") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    RouteMotionPreview(
                        ride,
                        motionStyle,
                        transparent,
                        Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MotionStyle.values().forEach { option ->
                            TextButton(enabled = !exporting, onClick = { motionStyle = option }) {
                                Text(
                                    option.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (option == motionStyle) FontWeight.Bold else FontWeight.Normal,
                                    color = if (option == motionStyle) Color(0xFFFF6B00) else Color.Gray
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !exporting, onClick = { transparent = false }) {
                            Text(
                                "MP4 LATAR GELAP",
                                fontSize = 12.sp,
                                fontWeight = if (!transparent) FontWeight.Bold else FontWeight.Normal,
                                color = if (!transparent) Color(0xFFFF6B00) else Color.Gray
                            )
                        }
                        TextButton(enabled = !exporting, onClick = { transparent = true }) {
                            Text(
                                "GIF TRANSPARAN",
                                fontSize = 12.sp,
                                fontWeight = if (transparent) FontWeight.Bold else FontWeight.Normal,
                                color = if (transparent) Color(0xFFFF6B00) else Color.Gray
                            )
                        }
                    }
                    if (exporting) {
                        Spacer(Modifier.height(6.dp))
                        Text(if (transparent) "Membuat GIF..." else "Membuat video...", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !exporting,
                    onClick = {
                        exporting = true
                        scope.launch {
                            val ok = MotionExport.share(context, ride, motionStyle, transparent)
                            exporting = false
                            if (ok) {
                                animating = false
                            } else {
                                Toast.makeText(
                                    context,
                                    "Gagal membuat animasi (butuh Android 10 atau lebih baru)",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) { Text(if (transparent) "BAGIKAN GIF" else "BAGIKAN VIDEO") }
            },
            dismissButton = {
                TextButton(enabled = !exporting, onClick = { animating = false }) { Text("TUTUP") }
            }
        )
    }

    if (picking) {
        var previews by remember { mutableStateOf<List<ImageBitmap>?>(null) }
        LaunchedEffect(Unit) {
            previews = withContext(Dispatchers.Default) {
                CardStyle.values().map { ShareCard.render(ride, it, 0.3f).asImageBitmap() }
            }
        }
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Pilih kartu") },
            text = {
                val list = previews
                if (list == null) {
                    Text("Membuat pratinjau...")
                } else {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CardStyle.values().forEachIndexed { index, style ->
                            Column(
                                Modifier.clickable {
                                    picking = false
                                    scope.launch {
                                        val ok = ShareCard.share(context, ride, style)
                                        if (!ok) {
                                            Toast.makeText(
                                                context,
                                                "Gagal membuat kartu (butuh Android 10 atau lebih baru)",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    Modifier
                                        .background(Color(0xFF5B6B7B), RoundedCornerShape(8.dp))
                                        .padding(6.dp)
                                ) {
                                    Image(
                                        bitmap = list[index],
                                        contentDescription = style.label,
                                        modifier = Modifier
                                            .height(200.dp)
                                            .aspectRatio(list[index].width.toFloat() / list[index].height)
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(style.label, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { picking = false }) { Text("BATAL") }
            }
        )
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Hapus perjalanan?") },
            text = { Text("Data perjalanan ini akan dihapus permanen.") },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDelete() }) { Text("HAPUS") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("BATAL") }
            }
        )
    }
}

@Composable
