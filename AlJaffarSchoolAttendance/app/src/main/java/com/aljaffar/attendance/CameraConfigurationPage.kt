package com.aljaffar.attendance

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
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
    var draftLoaded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if(prefs.getBoolean("auto_text_save_enabled",true)) {
            runCatching {
                val draft=JSONObject(prefs.getString("camera_form_draft","{}") ?: "{}")
                name=draft.optString("name","")
                brand=draft.optString("brand","")
                model=draft.optString("model","")
                protocol=draft.optString("protocol","RTSP").ifBlank{"RTSP"}
                host=draft.optString("host","")
                port=draft.optString("port","554").ifBlank{"554"}
                path=draft.optString("path","")
            }
        }
        draftLoaded=true
    }
    LaunchedEffect(name,brand,model,protocol,host,port,path,draftLoaded) {
        if(draftLoaded && prefs.getBoolean("auto_text_save_enabled",true)) {
            delay(350)
            val draft=JSONObject()
                .put("name",name).put("brand",brand).put("model",model)
                .put("protocol",protocol).put("host",host).put("port",port).put("path",path)
            prefs.edit().putString("camera_form_draft",draft.toString()).apply()
        }
    }
    var testingId by remember { mutableStateOf("") }
    var connectionResults by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
    var streamUsername by remember { mutableStateOf("") }
    var streamPassword by remember { mutableStateOf("") }
    var streamPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var streamCameraName by remember { mutableStateOf("") }
    var streamStatus by remember { mutableStateOf("No RTSP stream selected.") }
    var discovering by remember { mutableStateOf(false) }
    var discoveryStatus by remember { mutableStateOf("") }
    var discoveredCameras by remember { mutableStateOf<List<DiscoveredOnvifCamera>>(emptyList()) }
    var onvifWorkingEndpoint by remember { mutableStateOf("") }

    DisposableEffect(streamPlayer) {
        val activePlayer = streamPlayer
        onDispose { activePlayer?.release() }
    }

    fun persist(updated:List<SavedCamera>) {
        cameras=updated
        val array=JSONArray()
        updated.forEach { c ->
            array.put(JSONObject().put("id",c.id).put("name",c.name).put("brand",c.brand).put("model",c.model).put("protocol",c.protocol).put("host",c.host).put("port",c.port).put("path",c.path))
        }
        prefs.edit().putString("cameras",array.toString()).apply()
    }

    Column(Modifier.fillMaxWidth().padding(8.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Universal Network Camera Setup",fontSize=22.sp,fontWeight=FontWeight.Bold)
        Text("Add multiple IP cameras from different companies. Brand/model is optional; connection uses the camera's network address and enabled service.")
        OutlinedTextField(name,{name=it},label={Text("Camera name (e.g. Main Gate)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(brand,{brand=it},label={Text("Company / brand (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(model,{model=it},label={Text("Model / firmware (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("Network protocol")
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("RTSP","ONVIF").forEach { item ->
                FilterChip(selected=protocol==item,onClick={protocol=item;port=when(item){"RTSP"->"554";"ONVIF"->"80";else->"80"}},label={Text(item)})
            }
        }
        OutlinedTextField(host,{host=it},label={Text("Camera IP address / hostname")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(port,{port=it},label={Text("Service port")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(path,{path=it},label={Text("Stream / service path (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("RTSP preview credentials (used only in memory; never saved in camera settings). Leave both blank if the camera has no login.")
        OutlinedTextField(streamUsername,{streamUsername=it},label={Text("Camera username (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(streamPassword,{streamPassword=it},label={Text("Camera password (optional)")},modifier=Modifier.fillMaxWidth(),singleLine=true,visualTransformation=PasswordVisualTransformation())
        OutlinedButton(
            enabled=!discovering,
            onClick={
                discovering=true
                discoveryStatus="Searching the current Wi-Fi/LAN for ONVIF devices…"
                scope.launch {
                    val result=runCatching { OnvifDiscovery.discover(context) }
                    discoveredCameras=result.getOrDefault(emptyList())
                    discoveryStatus=when {
                        result.isFailure -> "ONVIF discovery failed. Check Wi-Fi permissions and ensure the phone is on the camera network."
                        discoveredCameras.isEmpty() -> "No ONVIF devices replied. Some cameras disable WS-Discovery or use a different VLAN."
                        else -> "Found ${discoveredCameras.size} ONVIF device endpoint(s). Add a device below."
                    }
                    discovering=false
                }
            },
            modifier=Modifier.fillMaxWidth()
        ) { Text(if(discovering) "Discovering ONVIF…" else "Discover ONVIF on This Network") }
        if(discoveryStatus.isNotBlank()) Text(discoveryStatus,color=MaterialTheme.colorScheme.secondary)
        discoveredCameras.forEach { device ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text("ONVIF device found",fontWeight=FontWeight.Bold)
                    Text(device.endpoint)
                    TextButton(
                        enabled=onvifWorkingEndpoint.isBlank(),
                        onClick={
                            if(streamUsername.isBlank() || streamPassword.isBlank()) {
                                streamStatus="Enter both ONVIF username and password above."
                            } else {
                                onvifWorkingEndpoint=device.endpoint
                                scope.launch {
                                    try {
                                        val streamUri=OnvifClient.getRtspStreamUri(device,streamUsername,streamPassword)
                                        val streamPath=(streamUri.rawPath ?: "") + (streamUri.rawQuery?.let { "?$it" } ?: "")
                                        val rtspCamera=SavedCamera(
                                            java.util.UUID.randomUUID().toString(),
                                            "RTSP ${device.host}",
                                            "ONVIF",
                                            "",
                                            "RTSP",
                                            streamUri.host,
                                            if(streamUri.port>0) streamUri.port else 554,
                                            streamPath
                                        )
                                        if(cameras.none { it.protocol=="RTSP" && it.host==rtspCamera.host && it.path==rtspCamera.path }) {
                                            persist(cameras+rtspCamera)
                                        }
                                        streamStatus="ONVIF returned an RTSP URI. The RTSP camera was saved; tap Preview RTSP to view it."
                                    } catch(issue:Exception) {
                                        streamStatus=issue.localizedMessage ?: "Could not retrieve an RTSP URI from this ONVIF camera."
                                    } finally {
                                        onvifWorkingEndpoint=""
                                    }
                                }
                            }
                        }
                    ) { Text(if(onvifWorkingEndpoint==device.endpoint) "Reading stream…" else "Get RTSP Stream URI") }
                    TextButton(onClick={
                        val entry=SavedCamera(
                            java.util.UUID.randomUUID().toString(),
                            "ONVIF ${device.host}",
                            "ONVIF",
                            "",
                            "ONVIF",
                            device.host,
                            device.port,
                            device.servicePath
                        )
                        if(cameras.none { it.host==entry.host && it.protocol=="ONVIF" }) persist(cameras+entry)
                        status="Discovered ONVIF device saved."
                    }) { Text("Add Camera") }
                }
            }
        }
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
                        OutlinedButton(
                            enabled=testingId.isBlank() && camera.protocol=="RTSP",
                            onClick={
                                val rawPath=camera.path.substringBefore('?').trim().trim('/')
                                val rawQuery=camera.path.substringAfter('?', "")
                                val validPath=rawPath.isEmpty() || rawPath.split('/').all { it.matches(Regex("[A-Za-z0-9._~-]{1,120}")) }
                                val validQuery=rawQuery.isEmpty() || Regex("[A-Za-z0-9._~!\\$&'()*+,;=:@%/?-]{1,512}").matches(rawQuery)
                                if(!validPath || !validQuery || (streamUsername.isBlank() != streamPassword.isBlank())) {
                                    streamStatus="Invalid RTSP path or incomplete credentials. Enter both username and password, or leave both blank."
                                } else {
                                    var pendingPlayer:ExoPlayer?=null
                                    try {
                                        val encodedPath=rawPath.split('/').filter { it.isNotEmpty() }.joinToString("/") { Uri.encode(it) }
                                        val userInfo=if(streamUsername.isBlank()) "" else "${Uri.encode(streamUsername)}:${Uri.encode(streamPassword)}@"
                                        val uri=Uri.Builder()
                                            .scheme("rtsp")
                                            .encodedAuthority("$userInfo${camera.host}:${camera.port}")
                                            .encodedPath(if(encodedPath.isBlank()) "/" else "/$encodedPath")
                                            .apply { if(rawQuery.isNotBlank()) encodedQuery(rawQuery) }
                                            .build()
                                        val player=ExoPlayer.Builder(context).build()
                                        pendingPlayer=player
                                        player.addListener(object: Player.Listener {
                                            override fun onPlaybackStateChanged(playbackState:Int) {
                                                streamStatus=when(playbackState) {
                                                    Player.STATE_BUFFERING -> "Connecting to ${camera.name}…"
                                                    Player.STATE_READY -> "RTSP video connected: ${camera.name}"
                                                    Player.STATE_ENDED -> "Stream ended: ${camera.name}"
                                                    else -> streamStatus
                                                }
                                            }
                                            override fun onPlayerError(error:PlaybackException) {
                                                streamStatus="RTSP playback failed. Check camera RTSP settings, path, credentials and local network."
                                            }
                                        })
                                        val source=RtspMediaSource.Factory()
                                            .setForceUseRtpTcp(true)
                                            .createMediaSource(MediaItem.fromUri(uri))
                                        streamCameraName=camera.name
                                        streamStatus="Connecting to ${camera.name}…"
                                        streamPlayer=player
                                        player.setMediaSource(source)
                                        player.prepare()
                                        player.playWhenReady=true
                                        pendingPlayer=null
                                    } catch(error:Exception) {
                                        if(streamPlayer===pendingPlayer) streamPlayer=null else pendingPlayer?.release()
                                        streamStatus="Could not start RTSP preview. Check the camera configuration."
                                    }
                                }
                            }
                        ) { Text("Preview RTSP") }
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
        if(streamPlayer!=null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text("Live RTSP preview — $streamCameraName",fontWeight=FontWeight.Bold)
                    AndroidView(
                        modifier=Modifier.fillMaxWidth().height(220.dp),
                        factory={ viewContext -> PlayerView(viewContext).apply { useController=true; player=streamPlayer } },
                        update={ it.player=streamPlayer }
                    )
                    Text(streamStatus,color=MaterialTheme.colorScheme.secondary)
                    OutlinedButton(onClick={
                        streamPlayer=null
                        streamStatus="Stream stopped."
                    }) { Text("Stop Stream") }
                }
            }
        } else if(streamStatus.isNotBlank()) {
            Text(streamStatus,color=MaterialTheme.colorScheme.secondary)
        }
        HorizontalDivider()
        Text("Compatibility & security",fontWeight=FontWeight.Bold)
        Text("This is a general IP-camera configuration layer, not a guarantee every camera can stream. RTSP, ONVIF and MJPEG are common standards; cameras using private cloud/P2P apps or proprietary protocols may not allow direct local connection.")
        Text("Test Network checks only whether the IP/port accepts a TCP connection. It does not confirm video, login, ONVIF discovery or stream decoding.")
        Text("Camera and phone/tablet should share a reachable LAN. Router client isolation, VLAN/firewall rules, disabled services or changed ports can block access.")
        Text("ONVIF WS-Discovery can search the current LAN. For devices that expose an HTTPS ONVIF endpoint, the app can use WS-Security credentials to retrieve a media profile and RTSP URI. Cleartext HTTP camera control is blocked by the app's network security policy.")
        Text("This app can play a camera's direct RTSP stream when the camera exposes a compatible local RTSP endpoint. It forces RTP over TCP for networks where UDP media is blocked. Proprietary V380 cloud/P2P login is not implemented; V380 works only if that exact model/firmware exposes a direct compatible RTSP stream.")
        Text("RTSP credentials entered above are held only in this screen's memory and are not written to SharedPreferences. They are cleared when this screen is destroyed. Use a dedicated camera account with view-only permission.")
        Text("Camera credentials are used only for the active preview and are not persisted by the app. Do not expose camera ports to the public internet; prefer a trusted VPN. Use cameras only in authorized school areas and inform staff/guardians as required.")
    }
}
