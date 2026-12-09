package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

private data class SavedCamera(val id:String,val name:String,val brand:String,val model:String,val protocol:String,val host:String,val port:Int,val path:String)

private fun readSavedCameras(raw:String?):List<SavedCamera> = runCatching {
    val array=JSONArray(raw ?: "[]")
    (0 until array.length()).map { i ->
        val o=array.getJSONObject(i)
        SavedCamera(o.getString("id"),o.getString("name"),o.optString("brand"),o.optString("model"),o.getString("protocol"),o.getString("host"),o.getInt("port"),o.optString("path"))
    }
}.getOrDefault(emptyList())

@Composable
fun CameraConfigurationPage() {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("camera_setup",android.content.Context.MODE_PRIVATE) }
    val scope=rememberCoroutineScope()
    var cameras by remember { mutableStateOf(readSavedCameras(prefs.getString("cameras",null))) }
    var name by remember { mutableStateOf("") }
    var brand by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf("RTSP") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("554") }
    var path by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var testingId by remember { mutableStateOf("") }
    var connectionResults by remember { mutableStateOf<Map<String,String>>(emptyMap()) }

    fun persist(updated:List<SavedCamera>) {
        cameras=updated
        val array=JSONArray()
        updated.forEach { c ->
            array.put(JSONObject().put("id",c.id).put("name",c.name).put("brand",c.brand).put("model",c.model).put("protocol",c.protocol).put("host",c.host).put("port",c.port).put("path",c.path))
        }
        prefs.edit().putString("cameras",array.toString()).apply()
    }

    Column(Modifier.fillMaxWidth().padding(8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Universal Network Camera Setup",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Add multiple IP cameras from different companies. Brand/model is optional; connection uses the camera's network address and enabled service.")
        OutlinedTextField(name,{name=it},label={Text("Camera name (e.g. Main Gate)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(brand,{brand=it},label={Text("Company / brand (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(model,{model=it},label={Text("Model / firmware (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("Network protocol")
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("RTSP","ONVIF","HTTP-MJPEG").forEach { item ->
                FilterChip(selected=protocol==item,onClick={protocol=item;port=when(item){"RTSP"->"554";"ONVIF"->"80";else->"80"}},label={Text(item)})
            }
        }
        OutlinedTextField(host,{host=it},label={Text("Camera IP address / hostname")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(port,{port=it},label={Text("Service port")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(path,{path=it},label={Text("Stream / service path (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("Common defaults: RTSP 554, ONVIF often 80/8080, HTTP-MJPEG often 80. Use the actual port and path supplied by the manufacturer.")
        Button(onClick={
            val p=port.toIntOrNull()
            val cleanHost=host.trim().removePrefix("http://").removePrefix("https://").substringBefore("/")
            val validHost=cleanHost.isNotBlank() && cleanHost.length<=253 &&
                !cleanHost.contains("@") && !cleanHost.contains(" ") &&
                cleanHost.matches(Regex("[A-Za-z0-9._:-]+")) &&
                cleanHost.none { it=='?' || it=='#' }
            if(name.isBlank() || !validHost || p==null || p !in 1..65535) status="Camera name, valid IP/hostname aur port (1–65535) enter karein. Host mein URL path ya login details na dein."
            else {
                val entry=SavedCamera(java.util.UUID.randomUUID().toString(),name.trim(),brand.trim(),model.trim(),protocol,cleanHost,p,path.trim())
                persist(cameras+entry);name="";brand="";model="";host="";path=""
                status="Camera configuration saved on this phone."
            }
        },modifier=Modifier.fillMaxWidth()) { Text("Add Camera") }
        if(status.isNotBlank()) Text(status,color=MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        Text("Saved cameras (${cameras.size})",fontWeight=FontWeight.Bold,fontSize=18.sp)
        if(cameras.isEmpty()) Text("Abhi koi camera add nahi hua.")
        cameras.forEach { camera ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(camera.name,fontWeight=FontWeight.Bold,fontSize=17.sp)
                    Text(listOf(camera.brand,camera.model).filter{it.isNotBlank()}.joinToString(" • ").ifBlank{"Generic IP camera"})
                    Text("${camera.protocol} • ${camera.host}:${camera.port}${camera.path}")
                    Text(connectionResults[camera.id] ?: "Connection: Not tested",color=MaterialTheme.colorScheme.secondary)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=testingId.isBlank(),onClick={
                            testingId=camera.id
                            connectionResults=connectionResults+(camera.id to "Testing TCP reachability…")
                            scope.launch {
                                val result=withContext(Dispatchers.IO) {
                                    runCatching { Socket().use { socket -> socket.connect(InetSocketAddress(camera.host,camera.port),4000); "Network port reachable. Video/login is not yet verified." } }
                                        .getOrElse {"Connection failed: ${it.localizedMessage ?: "host unreachable"}"}
                                }
                                connectionResults=connectionResults+(camera.id to result);testingId=""
                            }
                        }) { Text(if(testingId==camera.id) "Testing…" else "Test Network") }
                        TextButton(onClick={persist(cameras.filterNot{it.id==camera.id});connectionResults=connectionResults-camera.id}) { Text("Remove") }
                    }
                }
            }
        }
        HorizontalDivider()
        Text("Compatibility & security",fontWeight=FontWeight.Bold)
        Text("This is a general IP-camera configuration layer, not a guarantee every camera can stream. RTSP, ONVIF and MJPEG are common standards; cameras using private cloud/P2P apps or proprietary protocols may not allow direct local connection.")
        Text("Test Network checks only whether the IP/port accepts a TCP connection. It does not confirm video, login, ONVIF discovery or stream decoding.")
        Text("Camera and phone/tablet should share a reachable LAN. Router client isolation, VLAN/firewall rules, disabled services or changed ports can block access.")
        Text("Credentials are not collected or stored. Do not expose camera ports to the public internet; prefer a trusted VPN. Use cameras only in authorized school areas and inform staff/guardians as required.")
    }
}
