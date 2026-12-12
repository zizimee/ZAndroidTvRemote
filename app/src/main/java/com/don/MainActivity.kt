package com.don

import android.os.Bundle
import android.view.HapticFeedbackConstants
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private lateinit var discoveryManager: TvDiscoveryManager
    private lateinit var remoteClient: TvRemoteClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val certManager = CertificateManager(this)
        discoveryManager = TvDiscoveryManager(this)
        remoteClient = TvRemoteClient(certManager)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF121212),
                    surface = Color(0xFF1E1E1E),
                    primary = Color(0xFF38BDF8),
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    ZAndroidTvRemoteApp(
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
fun ZAndroidTvRemoteApp(
    discoveryManager: TvDiscoveryManager,
    remoteClient: TvRemoteClient
) {
    val connectionState by remoteClient.state.collectAsState()
    val discoveredTvs by discoveryManager.discoveredTvs.collectAsState()

    when (val state = connectionState) {
        is ConnectionState.Disconnected, is ConnectionState.Error -> {
            DeviceDiscoveryScreen(
                tvList = discoveredTvs,
                errorMessage = (state as? ConnectionState.Error)?.message,
                onSelectTv = { remoteClient.connectToTv(it) },
                onRefresh = {
                    discoveryManager.stopDiscovery()
                    discoveryManager.startDiscovery()
                }
            )
        }
        is ConnectionState.Connecting -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color(0xFF38BDF8))
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("Android TV에 연결 중...", color = Color.White, fontSize = 16.sp)
                }
            }
        }
        is ConnectionState.PairingRequired -> {
            PairingPinDialogScreen(
                tvName = state.tvName,
                onSubmitPin = { pin -> remoteClient.submitPairingPin(pin) },
                onCancel = { remoteClient.disconnect() }
            )
        }
        is ConnectionState.Connected -> {
            RemoteControlScreen(
                tvName = state.tvName,
                onSendKey = { key -> remoteClient.sendKey(key) },
                onSendText = { text -> remoteClient.sendText(text) },
                onDisconnect = { remoteClient.disconnect() }
            )
        }
    }
}

@Composable
fun DeviceDiscoveryScreen(
    tvList: List<DiscoveredTv>,
    errorMessage: String?,
    onSelectTv: (DiscoveredTv) -> Unit,
    onRefresh: () -> Unit
) {
    var showManualIpDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "ZAndroidTvRemote",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "같은 Wi-Fi의 Android TV를 선택하세요",
                    fontSize = 13.sp,
                    color = Color.Gray
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "새로고침", tint = Color(0xFF38BDF8))
            }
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
                    Text("주변 Android TV 검색 중...", color = Color.LightGray)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "TV와 스마트폰이 동일한 Wi-Fi에 연결되어 있어야 합니다.",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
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
                                .padding(18.dp)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Tv,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tv.name,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "${tv.host}:${tv.port}",
                                    fontSize = 13.sp,
                                    color = Color.LightGray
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
            Text("IP 주소 직접 입력", color = Color(0xFF38BDF8))
        }
    }

    if (showManualIpDialog) {
        var ipInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            title = { Text("TV IP 주소 입력") },
            text = {
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("예: 192.168.0.15") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ipInput.isNotBlank()) {
                        showManualIpDialog = false
                        onSelectTv(DiscoveredTv("Android TV (${ipInput.trim()})", ipInput.trim(), 6466))
                    }
                }) {
                    Text("연결")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualIpDialog = false }) {
                    Text("취소")
                }
            }
        )
    }
}

@Composable
fun PairingPinDialogScreen(
    tvName: String,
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
            text = "$tvName 페어링",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "TV 화면 우측 하단에 표시된 6자리 코드를 입력하세요.",
            fontSize = 14.sp,
            color = Color.LightGray,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))

        OutlinedTextField(
            value = pinCode,
            onValueChange = { if (it.length <= 6) pinCode = it.uppercase() },
            label = { Text("6자리 코드 (예: A1B2C3)") },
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
                Text("취소")
            }
            Button(
                onClick = { onSubmitPin(pinCode) },
                enabled = pinCode.length == 6,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
            ) {
                Text("페어링 확인", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun RemoteControlScreen(
    tvName: String,
    onSendKey: (TvKeyCode) -> Unit,
    onSendText: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    val view = LocalView.current
    var isTouchpadMode by remember { mutableStateOf(false) }
    var showKeyboardDialog by remember { mutableStateOf(false) }

    fun triggerKey(key: TvKeyCode) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        onSendKey(key)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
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
                Icon(Icons.Default.PowerSettingsNew, contentDescription = "전원", tint = Color(0xFFFCA5A5))
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onDisconnect() }
            ) {
                Text(
                    text = tvName,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "연결됨 (탭하여 기기 변경)",
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp
                )
            }

            IconButton(
                onClick = { showKeyboardDialog = true },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E293B))
            ) {
                Icon(Icons.Default.Keyboard, contentDescription = "키보드 입력", tint = Color.White)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallPillButton(icon = Icons.Default.Input, label = "외부입력") {
                triggerKey(TvKeyCode.TV_INPUT)
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1E1E1E))
                    .padding(4.dp)
            ) {
                ModeChip("방향키", !isTouchpadMode) { isTouchpadMode = false }
                ModeChip("터치패드", isTouchpadMode) { isTouchpadMode = true }
            }

            SmallPillButton(icon = Icons.Default.Settings, label = "설정") {
                triggerKey(TvKeyCode.SETTINGS)
            }
        }

        if (!isTouchpadMode) {
            DPadView(onKey = { triggerKey(it) })
        } else {
            TouchpadView(onKey = { triggerKey(it) })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            CircleNavButton(Icons.AutoMirrored.Filled.ArrowBack, "뒤로") {
                triggerKey(TvKeyCode.BACK)
            }
            CircleNavButton(Icons.Default.Home, "홈", isHighlighted = true) {
                triggerKey(TvKeyCode.HOME)
            }
            CircleNavButton(Icons.AutoMirrored.Filled.VolumeOff, "음소거") {
                triggerKey(TvKeyCode.MUTE)
            }
        }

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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                IconButton(
                    onClick = { triggerKey(TvKeyCode.MEDIA_PLAY_PAUSE) },
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "재생/일시정지", tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_REWIND) },
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E1E1E))
                    ) {
                        Icon(Icons.Default.FastRewind, contentDescription = "되감기", tint = Color.LightGray)
                    }
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_FAST_FORWARD) },
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E1E1E))
                    ) {
                        Icon(Icons.Default.FastForward, contentDescription = "빨리감기", tint = Color.LightGray)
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
            title = { Text("TV로 텍스트 전송") },
            text = {
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    label = { Text("검색어 또는 텍스트 입력") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSendText(textInput)
                    showKeyboardDialog = false
                }) {
                    Text("전송")
                }
            },
            dismissButton = {
                TextButton(onClick = { showKeyboardDialog = false }) {
                    Text("닫기")
                }
            }
        )
    }
}

@Composable
fun DPadView(onKey: (TvKeyCode) -> Unit) {
    Box(
        modifier = Modifier
            .size(250.dp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF262626), Color(0xFF1A1A1A))
                )
            )
            .border(1.dp, Color(0xFF333333), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_UP) },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(56.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "위", tint = Color.White, modifier = Modifier.size(36.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_DOWN) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).size(56.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "아래", tint = Color.White, modifier = Modifier.size(36.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_LEFT) },
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp).size(56.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "왼쪽", tint = Color.White, modifier = Modifier.size(36.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_RIGHT) },
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).size(56.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "오른쪽", tint = Color.White, modifier = Modifier.size(36.dp))
        }

        Box(
            modifier = Modifier
                .size(88.dp)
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
            .height(250.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(Color(0xFF1C1C1E))
            .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.4f), RoundedCornerShape(28.dp))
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
            Text("스와이프하여 이동 · 탭하여 선택", color = Color.Gray, fontSize = 13.sp)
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
            .background(Color(0xFF1E1E1E))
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
                .size(58.dp)
                .clip(CircleShape)
                .background(if (isHighlighted) Color(0xFF1E293B) else Color(0xFF1E1E1E))
                .border(
                    width = if (isHighlighted) 1.dp else 0.dp,
                    color = if (isHighlighted) Color(0xFF38BDF8) else Color.Transparent,
                    shape = CircleShape
                )
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, color = Color.Gray, fontSize = 11.sp)
    }
}

@Composable
fun RockerControl(title: String, onUp: () -> Unit, onDown: () -> Unit) {
    Column(
        modifier = Modifier
            .width(68.dp)
            .height(148.dp)
            .clip(RoundedCornerShape(34.dp))
            .background(Color(0xFF1E1E1E))
            .border(1.dp, Color(0xFF2C2C2C), RoundedCornerShape(34.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(onClick = onUp, modifier = Modifier.padding(top = 6.dp)) {
            Icon(Icons.Default.Add, contentDescription = "$title 올리기", tint = Color.White)
        }
        Text(title, color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        IconButton(onClick = onDown, modifier = Modifier.padding(bottom = 6.dp)) {
            Icon(Icons.Default.Remove, contentDescription = "$title 내리기", tint = Color.White)
        }
    }
}
