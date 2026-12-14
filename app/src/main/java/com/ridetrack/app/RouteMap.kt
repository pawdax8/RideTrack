package com.ridetrack.app

import android.annotation.SuppressLint
import android.graphics.DashPathEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.shape.RoundedCornerShape
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import java.io.File

// follow = true: peta mengikuti posisi terakhir. false: seluruh rute, bisa digeser.
@SuppressLint("ClickableViewAccessibility")
@Composable
fun RouteMap(
    points: List<RoutePoint>,
    follow: Boolean,
    modifier: Modifier = Modifier,
    plan: List<RoutePoint> = emptyList()
) {
    val context = LocalContext.current

    val map = remember {
        Configuration.getInstance().apply {
            setUserAgentValue(context.packageName)
            setOsmdroidBasePath(File(context.cacheDir, "osmdroid"))
            setOsmdroidTileCache(File(context.cacheDir, "osmdroid/tiles"))
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            setMultiTouchControls(!follow)
            if (follow) setOnTouchListener { _, _ -> true }
            controller.setZoom(5.0)
            controller.setCenter(GeoPoint(-2.5, 118.0))
        }
    }
    // Rute rencana (biru putus-putus) digambar paling bawah, di bawah jejak perjalanan.
    val planLine = remember {
        Polyline(map).apply {
            outlinePaint.color = android.graphics.Color.rgb(33, 150, 243)
            outlinePaint.strokeWidth = 10f
            outlinePaint.pathEffect = DashPathEffect(floatArrayOf(24f, 16f), 0f)
            map.overlays.add(0, this)
        }
    }
    val line = remember {
        Polyline(map).apply {
            outlinePaint.color = android.graphics.Color.rgb(255, 107, 0)
            outlinePaint.strokeWidth = 12f
            map.overlays.add(this)
        }
    }

    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause() }
    }

    LaunchedEffect(points, plan) {
        val route = points.map { GeoPoint(it.lat, it.lon) }
        val planned = plan.map { GeoPoint(it.lat, it.lon) }
        line.setPoints(route)
        planLine.setPoints(planned)
        when {
            route.isNotEmpty() -> {
                if (follow || route.size < 2) {
                    map.controller.setZoom(17.0)
                    map.controller.setCenter(route.last())
                } else {
                    map.zoomToBoundingBox(BoundingBox.fromGeoPoints(route), false, 80)
                }
            }
            // Belum ada jejak (misalnya sebelum GPS terkunci): tampilkan seluruh rute rencana.
            planned.size >= 2 -> map.zoomToBoundingBox(BoundingBox.fromGeoPoints(planned), false, 80)
            planned.size == 1 -> {
                map.controller.setZoom(16.0)
                map.controller.setCenter(planned.first())
            }
        }
        map.invalidate()
    }

    Box(modifier = modifier.clip(RoundedCornerShape(16.dp)).clipToBounds()) {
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
}
