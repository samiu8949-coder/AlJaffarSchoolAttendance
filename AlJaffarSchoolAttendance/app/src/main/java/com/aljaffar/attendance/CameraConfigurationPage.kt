package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CameraConfigurationPage() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("camera_setup", android.content.Context.MODE_PRIVATE) }
    var cameraName by remember { mutableStateOf(prefs.getString("name", "") ?: "") }
    var cameraType by remember { mutableStateOf(prefs.getString("type", "V380 Pro") ?: "V380 Pro") }
    var protocol by remember { mutableStateOf(prefs.getString("protocol", "RTSP") ?: "RTSP") }
    var host by remember { mutableStateOf(prefs.getString("host", "") ?: "") }
    var port by remember { mutableStateOf(prefs.getString("port", "554") ?: "554") }
    var streamPath by remember { mutableStateOf(prefs.getString("path", "") ?: "") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("CCTV Camera Setup", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Manual configuration • V380 Pro / Hikvision", fontSize = 12.sp)
        OutlinedTextField(cameraName, { cameraName = it }, label = { Text("Camera name") }, modifier = Modifier.fillMaxWidth())
        Text("Camera type")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("V380 Pro", "Hikvision", "Other ONVIF").forEach { item ->
                FilterChip(selected = cameraType == item, onClick = { cameraType = item }, label = { Text(item) })
            }
        }
        Text("Connection protocol")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("RTSP", "ONVIF").forEach { item ->
                FilterChip(selected = protocol == item, onClick = { protocol = item }, label = { Text(item) })
            }
        }
        OutlinedTextField(host, { host = it }, label = { Text("Camera IP / hostname") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(port, { port = it }, label = { Text("Port") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(streamPath, { streamPath = it }, label = { Text("RTSP stream path (optional)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(username, { username = it }, label = { Text("Camera username (not saved)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(password, { password = it }, label = { Text("Camera password (not saved)") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            val portNumber = port.toIntOrNull()
            if (cameraName.isBlank() || host.isBlank() || portNumber == null || portNumber !in 1..65535) {
                message = "Camera name, IP/hostname aur valid port enter karein."
            } else {
                prefs.edit().putString("name", cameraName.trim()).putString("type", cameraType)
                    .putString("protocol", protocol).putString("host", host.trim())
                    .putString("port", portNumber.toString()).putString("path", streamPath.trim()).apply()
                username = ""; password = ""
                message = "Basic camera settings saved on this phone. Credentials were not saved."
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Save Camera Settings") }
        OutlinedButton(onClick = { username = ""; password = ""; message = "Credential fields cleared. Connection testing is not enabled yet." }, modifier = Modifier.fillMaxWidth()) { Text("Clear Credentials") }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        Text("Connection status: NOT TESTED", fontWeight = FontWeight.Bold)
        Text("Live preview, ONVIF discovery and RTSP connection testing are not active in this foundation. Camera compatibility depends on exact model, firmware, enabled services and stream profile.")
        Text("Security: username/password are intentionally not persisted. Do not enter real credentials until encrypted credential storage and connection testing are implemented.")
        Text("Privacy: use cameras only in authorized school areas. Avoid toilets, changing areas and other private spaces. Follow local law and inform staff/guardians where required.")
    }
}
