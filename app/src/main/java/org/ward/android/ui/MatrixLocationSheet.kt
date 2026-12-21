package org.ward.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixLocationSheet(
    onDismiss: () -> Unit,
    onSendLocation: (lat: Double, lon: Double, description: String) -> Unit
) {
    val context = LocalContext.current
    var latText by remember { mutableStateOf("") }
    var lonText by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    fun fillFromLastKnown() {
        val lm = context.getSystemService(LocationManager::class.java) ?: return
        val loc = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
        if (loc != null) {
            latText = "%.6f".format(java.util.Locale.US, loc.latitude)
            lonText = "%.6f".format(java.util.Locale.US, loc.longitude)
        } else {
            android.widget.Toast.makeText(context, "No cached GPS fix available yet", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) fillFromLastKnown()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Share Location", style = MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick = {
                    val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (hasPerm) fillFromLastKnown()
                    else permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }) {
                    Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Current GPS")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = latText,
                    onValueChange = { latText = it },
                    label = { Text("Latitude") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = lonText,
                    onValueChange = { lonText = it },
                    label = { Text("Longitude") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Description / Label (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            val lat = latText.toDoubleOrNull()
            val lon = lonText.toDoubleOrNull()
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0,
                    onClick = {
                        if (lat != null && lon != null) {
                            onSendLocation(lat, lon, description.trim())
                            onDismiss()
                        }
                    }
                ) {
                    Text("Send Location")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
