package com.don.omniremotetv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.play.core.review.ReviewManagerFactory
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private lateinit var discoveryManager: MultiProtocolDiscoveryManager
    private lateinit var remoteClient: UniversalTvClient
    private lateinit var monetizationManager: MonetizationManager
    private lateinit var telemetryLogger: TelemetryLogger

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val certManager = CertificateManager(this)
        telemetryLogger = TelemetryLogger(this)
        discoveryManager = MultiProtocolDiscoveryManager(this)
        remoteClient = UniversalTvClient(this, certManager, telemetryLogger)
        monetizationManager = MonetizationManager(this, telemetryLogger).apply { initialize() }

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
                        remoteClient = remoteClient,
                        monetizationManager = monetizationManager,
                        telemetryLogger = telemetryLogger
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        discoveryManager.startDiscovery()
        monetizationManager.restorePurchases()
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

fun triggerInAppReviewIfEligible(activity: Activity?, context: Context) {
    if (activity == null) return
    val prefs = context.getSharedPreferences("omni_remote_prefs", Context.MODE_PRIVATE)
    val keyCount = prefs.getInt("successful_key_count", 0) + 1
    prefs.edit().putInt("successful_key_count", keyCount).apply()

    if (keyCount == 15 && !prefs.getBoolean("review_requested", false)) {
        prefs.edit().putBoolean("review_requested", true).apply()
        val manager = ReviewManagerFactory.create(context)
        manager.requestReviewFlow().addOnCompleteListener { task ->
            if (task.isSuccessful) {
                manager.launchReviewFlow(activity, task.result)
            }
        }
    }
}

@Composable
fun AdBannerFooter(isProUser: Boolean) {
    if (isProUser) return
    val context = LocalContext.current
    val adView = remember {
        AdView(context).apply {
            setAdSize(AdSize.BANNER)
            adUnitId = MonetizationManager.BANNER_AD_UNIT_ID
            loadAd(AdRequest.Builder().build())
        }
    }

    DisposableEffect(adView) {
        onDispose {
            adView.destroy()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0B1120))
            .padding(top = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { adView }
        )
    }
}

@Composable
fun OmniRemoteApp(
    discoveryManager: MultiProtocolDiscoveryManager,
    remoteClient: UniversalTvClient,
    monetizationManager: MonetizationManager,
    telemetryLogger: TelemetryLogger
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val connectionState by remoteClient.state.collectAsState()
    val discoveredTvs by discoveryManager.discoveredTvs.collectAsState()
    val isProUser by monetizationManager.isProUser.collectAsState()
    val rewardUntil by monetizationManager.rewardUnlockUntil.collectAsState()

    val hasProAccess by remember(isProUser, rewardUntil) {
        derivedStateOf { isProUser || (System.currentTimeMillis() < rewardUntil) }
    }

    val lastTv = remember { remoteClient.getLastConnectedTv() }
    var showUpgradeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(connectionState) {
        if (connectionState is ConnectionState.Connected) {
            if (!monetizationManager.isFirstPairingCompleted()) {
                monetizationManager.markFirstPairingCompleted()
            } else if (activity != null) {
                monetizationManager.maybeShowSessionConnectInterstitial(activity)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (val state = connectionState) {
                is ConnectionState.Disconnected, is ConnectionState.Error -> {
                    DeviceDiscoveryScreen(
                        tvList = discoveredTvs,
                        lastConnectedTv = lastTv,
                        isProUser = isProUser,
                        errorMessage = (state as? ConnectionState.Error)?.message,
                        onOpenUpgrade = {
                            telemetryLogger.logEvent("paywall_open", mapOf("source" to "home_header"))
                            showUpgradeDialog = true
                        },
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
                        subtitle = state.hint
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
                        hasProAccess = hasProAccess,
                        onRequirePro = {
                            telemetryLogger.logEvent("paywall_open", mapOf("source" to "feature_lock"))
                            showUpgradeDialog = true
                        },
                        onSendKey = { key ->
                            remoteClient.sendKey(key)
                            triggerInAppReviewIfEligible(activity, context)
                        },
                        onSendText = { text -> remoteClient.sendText(text) },
                        onLaunchOtt = { app -> remoteClient.launchOttApp(app) },
                        onDisconnect = { remoteClient.disconnect() }
                    )
                }
            }
        }

        AdBannerFooter(isProUser = isProUser)
    }

    if (showUpgradeDialog) {
        ProUpgradeDialog(
            monetizationManager = monetizationManager,
            onDismiss = { showUpgradeDialog = false }
        )
    }
}

@Composable
fun ProUpgradeDialog(
    monetizationManager: MonetizationManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifetimePrice by monetizationManager.lifetimePrice.collectAsState()
    val annualPrice by monetizationManager.annualPrice.collectAsState()
    val remainingUnlocks = remember { monetizationManager.getRemainingMonthlyUnlocks() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E293B),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.WorkspacePremium, contentDescription = null, tint = Color(0xFFFBBF24))
                Spacer(modifier = Modifier.width(8.dp))
                Text("OmniRemote Pro", color = Color.White, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "One-time purchase. No crazy $40/year subscriptions.",
                    color = Color(0xFF38BDF8),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "• Remove all banner & session ads forever\n" +
                    "• Unlimited One-Touch OTT App Shortcuts\n" +
                    "• Precision Swipe Touchpad Mode\n" +
                    "• Full Samsung Tizen & LG webOS Support",
                    color = Color.LightGray,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )

                Button(
                    onClick = {
                        if (activity != null) {
                            val launched = monetizationManager.launchLifetimePurchase(activity)
                            if (!launched) {
                                Toast.makeText(context, "Store initializing... Try again in a moment.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 4.dp)) {
                        Text("Lifetime Pro — $lifetimePrice", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Pay once, own forever", color = Color(0xFF0F172A), fontSize = 11.sp)
                    }
                }

                OutlinedButton(
                    onClick = {
                        if (activity != null) {
                            val launched = monetizationManager.launchAnnualPurchase(activity)
                            if (!launched) {
                                Toast.makeText(context, "Store initializing... Try again in a moment.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Annual Pass — $annualPrice", color = Color.White, fontSize = 13.sp)
                }

                TextButton(
                    onClick = {
                        if (activity != null) {
                            monetizationManager.showRewardedUnlock(
                                activity = activity,
                                onUnlocked = {
                                    Toast.makeText(context, "Pro features unlocked for 24 hours!", Toast.LENGTH_SHORT).show()
                                    onDismiss()
                                },
                                onUnavailable = { msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            )
                        }
                    },
                    enabled = remainingUnlocks > 0,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.PlayCircleOutline,
                        contentDescription = null,
                        tint = if (remainingUnlocks > 0) Color(0xFFFBBF24) else Color.Gray,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (remainingUnlocks > 0) {
                            "Watch 1 Video for 24h Free ($remainingUnlocks/3 left this month)"
                        } else {
                            "Monthly Free Trial Used (0/3 left)"
                        },
                        color = if (remainingUnlocks > 0) Color(0xFFFBBF24) else Color.Gray,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                monetizationManager.restorePurchases()
                Toast.makeText(context, "Checking previous purchases...", Toast.LENGTH_SHORT).show()
            }) {
                Text("Restore", color = Color.Gray, fontSize = 12.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Later", color = Color.LightGray)
            }
        }
    )
}

@Composable
fun StatusLoadingScreen(title: String, subtitle: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            CircularProgressIndicator(color = Color(0xFF38BDF8))
            Spacer(modifier = Modifier.height(18.dp))
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(8.dp))
            Text(subtitle, color = Color(0xFF94A3B8), fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun DeviceDiscoveryScreen(
    tvList: List<DiscoveredTv>,
    lastConnectedTv: DiscoveredTv?,
    isProUser: Boolean,
    errorMessage: String?,
    onOpenUpgrade: () -> Unit,
    onSelectTv: (DiscoveredTv) -> Unit,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    var showManualIpDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "OmniRemote TV",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Universal Smart TV & Streaming Controller",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!isProUser) {
                    IconButton(
                        onClick = onOpenUpgrade,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                    ) {
                        Icon(Icons.Default.WorkspacePremium, contentDescription = "Go Pro", tint = Color(0xFFFBBF24))
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Scan Again", tint = Color(0xFF38BDF8))
                }
                IconButton(
                    onClick = { showPrivacyDialog = true },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.PrivacyTip, contentDescription = "Privacy Policy", tint = Color(0xFF94A3B8))
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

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

        Spacer(modifier = Modifier.height(14.dp))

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

        if (lastConnectedTv != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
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
            modifier = Modifier.fillMaxWidth().height(48.dp),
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

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            containerColor = Color(0xFF1E293B),
            title = { Text("Privacy Policy & About", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "OmniRemote TV communicates locally over your home Wi-Fi network and never transmits your TV PIN codes, pairing tokens, or keyboard inputs to external servers.\n\n" +
                    "Third-party services (Google AdMob and Google Play Billing) may process advertising identifiers and purchase tokens under Google's Privacy Policy.\n\n" +
                    "Disclaimer: OmniRemote TV is an independent third-party universal remote app and is not affiliated with Google, Samsung, LG, Roku, Amazon, Netflix, or Disney.",
                    color = Color.LightGray,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showPrivacyDialog = false
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://policies.google.com/privacy")))
                    }
                }) {
                    Text("Google Privacy", color = Color(0xFF38BDF8))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPrivacyDialog = false }) {
                    Text("Close", color = Color.LightGray)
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
    hasProAccess: Boolean,
    onRequirePro: () -> Unit,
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
            .padding(horizontal = 20.dp, vertical = 10.dp),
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
                    .size(42.dp)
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
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Connected · Tap to Switch TV",
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!hasProAccess) {
                    IconButton(
                        onClick = {
                            triggerHaptic()
                            onRequirePro()
                        },
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                    ) {
                        Icon(Icons.Default.WorkspacePremium, contentDescription = "Pro", tint = Color(0xFFFBBF24))
                    }
                }
                IconButton(
                    onClick = {
                        triggerHaptic()
                        showKeyboardDialog = true
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.Keyboard, contentDescription = "Fast Keyboard", tint = Color.White)
                }
            }
        }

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
                ModeChip(if (hasProAccess) "Touchpad" else "Touchpad ★", isTouchpadMode) {
                    triggerHaptic()
                    if (hasProAccess) {
                        isTouchpadMode = true
                    } else {
                        onRequirePro()
                    }
                }
            }

            SmallPillButton(icon = Icons.Default.Cast, label = "Cast") {
                openScreenMirroring()
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OttApp.entries.forEach { app ->
                val isFreeOrUnlocked = hasProAccess || app == OttApp.YOUTUBE
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(app.accentColor).copy(alpha = 0.2f))
                        .border(1.dp, Color(app.accentColor).copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .clickable {
                            triggerHaptic()
                            if (isFreeOrUnlocked) {
                                onLaunchOtt(app)
                            } else {
                                onRequirePro()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isFreeOrUnlocked) app.label else "${app.label} ★",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = { triggerKey(TvKeyCode.MEDIA_PLAY_PAUSE) },
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play/Pause", tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_REWIND) },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                    ) {
                        Icon(Icons.Default.FastRewind, contentDescription = "Rewind", tint = Color.LightGray)
                    }
                    IconButton(
                        onClick = { triggerKey(TvKeyCode.MEDIA_FAST_FORWARD) },
                        modifier = Modifier
                            .size(38.dp)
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
            .size(216.dp)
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
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp).size(50.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Up", tint = Color.White, modifier = Modifier.size(32.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_DOWN) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(50.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Down", tint = Color.White, modifier = Modifier.size(32.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_LEFT) },
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp).size(50.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "Left", tint = Color.White, modifier = Modifier.size(32.dp))
        }

        IconButton(
            onClick = { onKey(TvKeyCode.DPAD_RIGHT) },
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).size(50.dp)
        ) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Right", tint = Color.White, modifier = Modifier.size(32.dp))
        }

        Box(
            modifier = Modifier
                .size(78.dp)
                .clip(CircleShape)
                .background(Color(0xFF334155))
                .border(1.5.dp, Color(0xFF38BDF8), CircleShape)
                .clickable { onKey(TvKeyCode.DPAD_CENTER) },
            contentAlignment = Alignment.Center
        ) {
            Text("OK", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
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
            .height(216.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.5f), RoundedCornerShape(26.dp))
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
            Icon(Icons.Default.TouchApp, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(34.dp))
            Spacer(modifier = Modifier.height(6.dp))
            Text("Swipe to Navigate · Tap to Select", color = Color(0xFF94A3B8), fontSize = 12.sp)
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
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.Gray,
            fontSize = 11.sp,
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
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = label, tint = Color.LightGray, modifier = Modifier.size(15.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, color = Color.LightGray, fontSize = 11.sp)
    }
}

@Composable
fun CircleNavButton(icon: ImageVector, label: String, isHighlighted: Boolean = false, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(50.dp)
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
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(label, color = Color(0xFF94A3B8), fontSize = 10.sp)
    }
}

@Composable
fun RockerControl(title: String, onUp: () -> Unit, onDown: () -> Unit) {
    Column(
        modifier = Modifier
            .width(62.dp)
            .height(128.dp)
            .clip(RoundedCornerShape(31.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(31.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(onClick = onUp, modifier = Modifier.padding(top = 2.dp)) {
            Icon(Icons.Default.Add, contentDescription = "$title Up", tint = Color.White)
        }
        Text(title, color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        IconButton(onClick = onDown, modifier = Modifier.padding(bottom = 2.dp)) {
            Icon(Icons.Default.Remove, contentDescription = "$title Down", tint = Color.White)
        }
    }
}
