package com.ridetrack.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Tempat yang disimpan sendiri oleh pengguna. id = 0 berarti belum tersimpan.
data class SavedPlace(
    val id: Long = 0L,
    val name: String,
    val lat: Double,
    val lon: Double,
    val note: String = "",
    val rating: Int = 0
)

object FavoriteStore {
    private fun file(context: Context) = File(context.filesDir, "favorites.json")

    fun list(context: Context): List<SavedPlace> = runCatching {
        val array = JSONArray(file(context).readText())
        List(array.length()) {
            val item = array.getJSONObject(it)
            SavedPlace(
                id = item.getLong("id"),
                name = item.getString("name"),
                lat = item.getDouble("lat"),
                lon = item.getDouble("lon"),
                note = item.optString("note", ""),
                rating = item.optInt("rating", 0)
            )
        }
    }.getOrDefault(emptyList())

    // Menyimpan tempat baru (id = 0) atau memperbarui yang sudah ada.
    fun save(context: Context, place: SavedPlace) {
        val saved = if (place.id == 0L) place.copy(id = System.currentTimeMillis()) else place
        val updated = list(context).filter { it.id != saved.id } + saved
        write(context, updated)
    }

    fun delete(context: Context, id: Long) {
        write(context, list(context).filter { it.id != id })
    }

    private fun write(context: Context, places: List<SavedPlace>) {
        val array = JSONArray()
        places.forEach {
            array.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("lat", it.lat)
                    .put("lon", it.lon)
                    .put("note", it.note)
                    .put("rating", it.rating)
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

fun stars(rating: Int): String = "★".repeat(rating.coerceIn(0, 5)) + "☆".repeat(5 - rating.coerceIn(0, 5))

@Composable
fun PlaceEditor(initial: SavedPlace, onSave: (SavedPlace) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var note by remember { mutableStateOf(initial.note) }
    var rating by remember { mutableIntStateOf(initial.rating) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "Simpan tempat" else "Ubah tempat") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nama tempat") },
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Catatan (menu, harga, dll.)") },
                    maxLines = 3
                )
                Spacer(Modifier.height(12.dp))
                Text("Rating")
                Row {
                    (1..5).forEach { n ->
                        Text(
                            if (n <= rating) "★" else "☆",
                            color = Color(0xFFFF6B00),
                            fontSize = 32.sp,
                            modifier = Modifier
                                .clickable { rating = n }
                                .padding(end = 6.dp, top = 4.dp, bottom = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(initial.copy(name = name.trim(), note = note.trim(), rating = rating))
                }
            ) { Text("SIMPAN") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("BATAL") }
        }
    )
}
