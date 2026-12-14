package com.ridetrack.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RideState.live.active) RideStore.recover(this)
        ActiveRoute.restore(this)
        setContent {
            RideTrackTheme {
                var destination by remember { mutableStateOf("dashboard") }
                when (destination) {
                    "history" -> HistoryScreen(onClose = { destination = "dashboard" })
                    "routes" -> RoutesScreen(onClose = { destination = "dashboard" })
                    "places" -> PlacesScreen(onClose = { destination = "dashboard" })
                    else -> Dashboard(
                        onHistory = { destination = "history" },
                        onRoutes = { destination = "routes" },
                        onPlaces = { destination = "places" }
                    )
                }
            }
        }
    }
}

private fun clock(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return "%02d:%02d:%02d".format(h, m, s)
}

@Composable
fun Dashboard(onHistory: () -> Unit, onRoutes: () -> Unit, onPlaces: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val orange = RideTrackPalette.orange

    val live = RideState.live
    val ride = live.ride
    val riding = live.active

    // Cuaca: minta izin lokasi, lalu muat dan perbarui tiap 10 menit.
    var permissionTick by remember { mutableIntStateOf(0) }
    val weatherPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionTick++ }

    LaunchedEffect(Unit) {
        WeatherStore.loadCache(context)
        if (!hasLocationPermission(context)) {
            weatherPermission.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    LaunchedEffect(permissionTick) {
        while (true) {
            val position = weatherLocation(context)
            if (position != null) {
                WeatherStore.refresh(context, position.first, position.second)
                delay(10 * 60 * 1000L)
            } else {
                if (WeatherStore.info == null) WeatherStore.failed = true
                // Belum ada lokasi (GPS belum terkunci), coba lagi sebentar lagi.
                delay(15_000L)
            }
        }
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->
            if (permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                RideService.start(context)
            } else {
                RideState.live = LiveRide(status = "AKTIFKAN IZIN LOKASI AKURAT")
            }
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RideTrackPalette.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("RIDETRACK", color = orange, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                Text("LIVE COCKPIT", color = RideTrackPalette.secondaryText, fontSize = 11.sp, letterSpacing = 1.4.sp)
            }
            StatusPill(
                if (live.status.isNotEmpty()) live.status else if (riding) "MEREKAM" else "SIAP",
                if (riding) RideTrackPalette.orange else RideTrackPalette.green
            )
        }

        Spacer(Modifier.height(18.dp))

        SurfaceCard(Modifier.fillMaxWidth(), active = riding) {
            Column(Modifier.padding(20.dp)) {
                Overline("KECEPATAN SAAT INI")
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("%.1f".format(live.speed * 3.6f), color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Black, letterSpacing = (-3).sp)
                    Spacer(Modifier.width(8.dp))
                    Text("KM/JAM", color = orange, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 14.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricCard("JARAK", "%.2f km".format(ride.distance / 1000f), Modifier.weight(1f), orange)
                    MetricCard("WAKTU", clock(ride.seconds), Modifier.weight(1f), orange)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard("RATA-RATA", formatNumber(ride.avgSpeed) + " km/j", Modifier.weight(1f), orange)
            MetricCard("TERCEPAT", formatNumber(ride.maxSpeed) + " km/j", Modifier.weight(1f), orange)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard("KENAIKAN", formatNumber(ride.elevationGain, 0) + " m", Modifier.weight(1f), orange)
            MetricCard("ELEVASI MAKS", formatNumber(ride.maxElevation, 0) + " m", Modifier.weight(1f), orange)
        }

        Spacer(Modifier.height(24.dp))

        val plan = ActiveRoute.selected?.points.orEmpty()
        if (riding || plan.isNotEmpty()) {
            ActiveRoute.selected?.let {
                Text(
                    "Rute: ${it.name}  •  " + formatNumber(it.distance / 1000f, 1) + " km",
                    color = RideTrackPalette.primaryText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
            }

            // Peringatan bila posisi menjauh dari rute yang dipilih.
            val last = ride.points.lastOrNull()
            val offRoute = if (riding && plan.size >= 2 && last != null) {
                distanceToRoute(last.lat, last.lon, plan)
            } else {
                null
            }
            if (offRoute != null) {
                Text(
                    if (offRoute > 40f) "⚠ KELUAR JALUR ${offRoute.toInt()} m" else "Di jalur rute",
                    color = if (offRoute > 40f) Color(0xFFFF5252) else Color(0xFF81C784),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
            }

            // Peta dibuat ulang saat mulai/selesai: pratinjau rute sebelum GO, mengikuti posisi saat merekam.
            key(riding) {
                RouteMap(
                    points = if (riding) ride.points else emptyList(),
                    follow = riding,
                    plan = plan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        if (!riding) {
            Button(
                onClick = {
                    val permissions = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= 33) {
                        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    permissionLauncher.launch(permissions.toTypedArray())
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = orange)
            ) {
                Text("MULAI PERJALANAN", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            val paused = RideService.paused
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = {
                        if (paused) RideService.resume(context) else RideService.pause(context)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(60.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = orange)
                ) {
                    Text(
                        if (paused) "LANJUT" else "JEDA",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Button(
                    onClick = { RideService.stop(context) },
                    modifier = Modifier
                        .weight(1f)
                        .height(60.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) {
                    Text("STOP", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TertiaryButton("RIWAYAT", onHistory, Modifier.weight(1f))
            TertiaryButton("RUTE", onRoutes, Modifier.weight(1f))
            TertiaryButton("TEMPAT", onPlaces, Modifier.weight(1f))
        }

        Spacer(Modifier.height(12.dp))

        WeatherCard()
        Spacer(Modifier.height(12.dp))
        UpdateSection(riding)
    }
}
