package com.don

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private lateinit var discoveryManager: MultiProtocolDiscoveryManager
    private lateinit var remoteClient: UniversalTvClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val certManager = CertificateManager(this)
        discoveryManager = MultiProtocolDiscoveryManager(this)
        remoteClient = UniversalTvClient(this, certManager)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF1E293B),
                    primary = Color(0xFF38BDF8),
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    OmniRemoteApp(
                        discoveryManager = discoveryManager,
                        remoteClient = remoteClient
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        discoveryManager.startDiscovery()
    }

    override fun onPause() {
        super.onPause()
        discoveryManager.stopDiscovery()
    }

    override fun onDestroy() {
        super.onDestroy()
        remoteClient.disconnect()
    }
}

@Composable
fun OmniRemoteApp(
    discoveryManager: MultiProtocolDiscoveryManager,
    remoteClient: UniversalTvClient
) {
    val connectionState by remoteClient.state.collectAsState()
    val discoveredTvs by discoveryManager.discoveredTvs.collectAsState()
    val lastTv = remember { remoteClient.getLastConnectedTv() }

    when (val state = connectionState) {
        is ConnectionState.Disconnected, is ConnectionState.Error -> {
            DeviceDiscoveryScreen(
                tvList = discoveredTvs,
                lastConnectedTv = lastTv,
                errorMessage = (state as? ConnectionState.Error)?.message,
                onSelectTv = { remoteClient.connectToTv(it) },
                onRefresh = {
                    discoveryManager.stopDiscovery()
                    discoveryManager.startDiscovery()
                }
            )
        }
        is ConnectionState.Connecting -> {
            StatusLoadingScreen(
                title = "Connecting to ${state.tvName}...",
                subtitle = "Establishing secure local Wi-Fi session"
            )
        }
        is ConnectionState.Reconnecting -> {
            StatusLoadingScreen(
                title = "Reconnecting to ${state.tvName}...",
                subtitle = "Auto-recovery attempt ${state.attempt} of 4"
            )
        }
        is ConnectionState.PairingRequired -> {
            PairingPinScreen(
                tv = state.tv,
                onSubmitPin = { pin -> remoteClient.submitPairingPin(pin) },
                onCancel = { remoteClient.disconnect() }
            )
        }
        is ConnectionState.Connected -> {
            RemoteControlScreen(
                tv = state.tv,
                onSendKey = { key -> remoteClient.sendKey(key) },
                onSendText = { text -> remoteClient.sendText(text) },
                onLaunchOtt = { app -> remoteClient.launchOttApp(app) },
                onDisconnect = { remoteClient.disconnect() }
            )
        }
    }
}

@Composable
fun StatusLoadingScreen(title: String, subtitle: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            CircularProgressIndicator(color = Color(0xFF38BDF8))
            Spacer(modifier = Modifier.height(18.dp))
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(subtitle, color = Color.Gray, fontSize = 13.sp)
        }
    }
}

@Composable
fun DeviceDiscoveryScreen(
    tvList: List<DiscoveredTv>,
    lastConnectedTv: DiscoveredTv?,
    errorMessage: String?,
    onSelectTv: (DiscoveredTv) -> Unit,
    onRefresh: () -> Unit
) {
    var showManualIpDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(22.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "OmniRemote TV",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Universal Smart TV & Streaming Controller",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
            }
            IconButton(
                onClick = onRefresh,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xFF1E293B))
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Scan Again", tint = Color(0xFF38BDF8))
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Supported Protocols Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PlatformPill("Android TV", Color(0xFF38BDF8))
            PlatformPill("Roku", Color(0xFFA855F7))
            PlatformPill("Samsung", Color(0xFF3B82F6))
            PlatformPill("webOS", Color(0xFFEC4899))
            PlatformPill("Fire TV", Color(0xFFF59E0B))
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (errorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF451A1A)),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            ) {
                Text(
                    text = errorMessage,
                    color = Color(0xFFFCA5A5),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Quick Reconnect Card if previously paired
        if (lastConnectedTv != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .clickable { onSelectTv(lastConnectedTv) },
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.History, contentDescription = null, tint = Color(0xFF38BDF8))
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Quick Reconnect", color = Color(0xFF38BDF8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(lastConnectedTv.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text("CONNECT", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (tvList.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        color = Color(0xFF38BDF8),
                        strokeWidth = 3.dp
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("Scanning Wi-Fi for Smart TVs...", color = Color.LightGray, fontSize = 15.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Make sure your phone and TV are connected to the same Wi-Fi network.",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(tvList) { tv ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectTv(tv) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(16.dp)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(tv.platform.badgeColor).copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Tv,
                                    contentDescription = null,
                                    tint = Color(tv.platform.badgeColor),
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tv.name,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "${tv.platform.displayName} · ${tv.host}",
                                    fontSize = 12.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = Color.Gray
                            )
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { showManualIpDialog = true },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF38BDF8))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add TV Manually by IP", color = Color(0xFF38BDF8))
        }
    }

    if (showManualIpDialog) {
        var ipInput by remember { mutableStateOf("") }
        var selectedPlatform by remember { mutableStateOf(TvPlatform.ANDROID_TV) }

        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            title = { Text("Manual TV Connection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        label = { Text("TV IP Address (e.g. 192.168.1.25)") },
                        singleLine = true
                    )
                    Text("Select TV System:", fontSize = 12.sp, color = Color.Gray)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TvPlatform.entries.forEach { platform ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedPlatform = platform }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selectedPlatform == platform,
                                    onClick = { selectedPlatform = platform }
                                )
                                Text(platform.displayName, fontSize = 14.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ipInput.isNotBlank()) {
                        showManualIpDialog = false
                        onSelectTv(
                            DiscoveredTv(
                                name = "${selectedPlatform.displayName} (${ipInput.trim()})",
                                host = ipInput.trim(),
                                port = selectedPlatform.defaultPort,
                                platform = selectedPlatform
                            )
                        )
                    }
                }) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualIpDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun PlatformPill(name: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(text = name, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun PairingPinScreen(
    tv: DiscoveredTv,
    onSubmitPin: (String) -> Unit,
    onCancel: () -> Unit
) {
    var pinCode by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Default.LockOpen,
            contentDescription = null,
            tint = Color(0xFF38BDF8),
            modifier = Modifier.size(48.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Pair with ${tv.name}",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Enter the 6-character code displayed on your TV screen.",
            fontSize = 14.sp,
            color = Color.LightGray,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))

        OutlinedTextField(
            value = pinCode,
            onValueChange = { if (it.length <= 6) pinCode = it.uppercase() },
            label = { Text("6-Digit Code (e.g. A1B2C3)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Cancel")
            }
            Button(
                onClick = { onSubmitPin(pinCode) },
                enabled = pinCode.length == 6,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
            ) {
                Text("Pair Now", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun RemoteControlScreen(
    tv: DiscoveredTv,
    onSendKey: (TvKeyCode) -> Unit,
    onSendText: (String) -> Unit,
    onLaunchOtt: (OttApp) -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    var isTouchpadMode by remember { mutableStateOf(false) }
    var showKeyboardDialog by remember { mutableStateOf(false) }

    fun triggerHaptic() {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    fun triggerKey(key: TvKeyCode) {
        triggerHaptic()
        onSendKey(key)
    }

    fun openScreenMirroring() {
        triggerHaptic()
        try {
            context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        } catch (e: Exception) {
            Toast.makeText(context, "Open Quick Settings > Screen Cast to mirror", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // 1. Top Header Bar (Power, Connected Device Switcher, Keyboard)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { triggerKey(TvKeyCode.POWER) },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF7F1D1D))
            ) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = "Power", tint = Color(0xFFFCA5A5))
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onDisconnect() }
            ) {
                Text(
                    text = tv.name,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Connected · Tap to Switch TV",
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp
                )
            }

            IconButton(
                onClick = {
                    triggerHaptic()
                    showKeyboardDialog = true
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E293B))
            ) {
                Icon(Icons.Default.Keyboard, contentDescription = "Fast Keyboard", tint = Color.White)
            }
        }

        // 2. Differentiator Strip: Input, D-Pad/Touchpad Toggle, Screen Mirroring (Cast)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallPillButton(icon = Icons.Default.Input, label = "Source") {
                triggerKey(TvKeyCode.TV_INPUT)
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1E293B))
                    .padding(4.dp)
            ) {
                ModeChip("D-Pad", !isTouchpadMode) {
                    triggerHaptic()
                    isTouchpadMode = false
                }
                ModeChip("Touchpad", isTouchpadMode) {
                    triggerHaptic()
                    isTouchpadMode = true
                }
            }

            SmallPillButton(icon = Icons.Default.Cast, label = "Cast") {
                openScreenMirroring()
            }
        }

        // 3. One-Touch OTT App Launchers (Netflix, YouTube, Prime Video, Disney+)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OttApp.entries.forEach { app ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(app.accentColor).copy(alpha = 0.2f))
                        .border(1.dp, Color(app.accentColor).copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .clickable {
                            triggerHaptic()
                            onLaunchOtt(app)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = app.label,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // 4. Center Navigation Pad (D-Pad or Swipe Touchpad)
        if (!isTouchpadMode) {
            DPadView(onKey = { triggerKey(it) })
        } else {
            TouchpadView(onKey = { triggerKey(it) })
        }

        // 5. Primary Navigation Row (Back / Home / Mute)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            CircleNavButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") {
                triggerKey(TvKeyCode.BACK)
            }
            CircleNavButton(Icons.Default.Home, "Home", isHighlighted = true) {
                triggerKey(TvKeyCode.HOME)
            }
            CircleNavButton(Icons.AutoMirrored.Filled.VolumeOff, "Mute") {
                triggerKey(TvKeyCode.MUTE)
            }
        }

        // 6. Volume & Channel Rockers + Media Playback
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RockerControl(
                title = "VOL",
                onUp = { triggerKey(TvKeyCode.VOLUME_UP) },
                onDown = { triggerKey(TvKeyCode.VOLUME_DOWN) }
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                IconButton(
                    onClick = { triggerKey(TvKeyCode.MEDIA_PLAY_PAUSE) },
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play/Pause", tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_REWIND) },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                    ) {
                        Icon(Icons.Default.FastRewind, contentDescription = "Rewind", tint = Color.LightGray)
                    }
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_FAST_FORWARD) },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                    ) {
                        Icon(Icons.Default.FastForward, contentDescription = "Fast Forward", tint = Color.LightGray)
                    }
                }
            }

            RockerControl(
                title = "CH",
                onUp = { triggerKey(TvKeyCode.CHANNEL_UP) },
                onDown = { triggerKey(TvKeyCode.CHANNEL_DOWN) }
            )
        }
    }

    if (showKeyboardDialog) {
        var textInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showKeyboardDialog = false },
            title = { Text("Fast TV Keyboard") },
            text = {
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    label = { Text("Type search query or password...") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSendText(textInput)
                    showKeyboardDialog = false
                }) {
                    Text("Send to TV")
                }
            },
            dismissButton = {
                TextButton(onClick = { showKeyboardDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
fun DPadView(onKey: (TvKeyCode) -> Unit) {
    Box(
        modifier = Modifier
            .size(236.dp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF1E293B), Color(0xFF0F172A))
                )
            )
            .border(1.5.dp, Color(0xFF334155), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_UP) },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(54.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Up", tint = Color.White, modifier = Modifier.size(34.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_DOWN) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).size(54.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Down", tint = Color.White, modifier = Modifier.size(34.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_LEFT) },
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp).size(54.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "Left", tint = Color.White, modifier = Modifier.size(34.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_RIGHT) },
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(54.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Right", tint = Color.White, modifier = Modifier.size(34.dp))
        }

        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(Color(0xFF334155))
                .border(1.5.dp, Color(0xFF38BDF8), CircleShape)
                .clickable { onKey(TvKeyCode.DPAD_CENTER) },
            contentAlignment = Alignment.Center
        ) {
            Text("OK", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
}

@Composable
fun TouchpadView(onKey: (TvKeyCode) -> Unit) {
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val threshold = 65f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.5f), RoundedCornerShape(28.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onKey(TvKeyCode.DPAD_CENTER) }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        dragX = 0f
                        dragY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragX += dragAmount.x
                        dragY += dragAmount.y

                        if (abs(dragX) > threshold || abs(dragY) > threshold) {
                            if (abs(dragX) > abs(dragY)) {
                                if (dragX > 0) onKey(TvKeyCode.DPAD_RIGHT) else onKey(TvKeyCode.DPAD_LEFT)
                            } else {
                                if (dragY > 0) onKey(TvKeyCode.DPAD_DOWN) else onKey(TvKeyCode.DPAD_UP)
                            }
                            dragX = 0f
                            dragY = 0f
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.TouchApp, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(36.dp))
            Spacer(modifier = Modifier.height(8.dp))
            Text("Swipe to Navigate · Tap to Select", color = Color(0xFF94A3B8), fontSize = 13.sp)
        }
    }
}

@Composable
fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFF38BDF8) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.Gray,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun SmallPillButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1E293B))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = label, tint = Color.LightGray, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, color = Color.LightGray, fontSize = 12.sp)
    }
}

@Composable
fun CircleNavButton(icon: ImageVector, label: String, isHighlighted: Boolean = false, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(Color(0xFF1E293B))
                .border(
                    width = if (isHighlighted) 1.dp else 0.dp,
                    color = if (isHighlighted) Color(0xFF38BDF8) else Color.Transparent,
                    shape = CircleShape
                )
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, color = Color(0xFF94A3B8), fontSize = 11.sp)
    }
}

@Composable
fun RockerControl(title: String, onUp: () -> Unit, onDown: () -> Unit) {
    Column(
        modifier = Modifier
            .width(66.dp)
            .height(140.dp)
            .clip(RoundedCornerShape(33.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(33.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(onClick = onUp, modifier = Modifier.padding(top = 4.dp)) {
            Icon(Icons.Default.Add, contentDescription = "$title Up", tint = Color.White)
        }
        Text(title, color = Color(0xFF94A3B8), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        IconButton(onClick = onDown, modifier = Modifier.padding(bottom = 4.dp)) {
            Icon(Icons.Default.Remove, contentDescription = "$title Down", tint = Color.White)
        }
    }
}
