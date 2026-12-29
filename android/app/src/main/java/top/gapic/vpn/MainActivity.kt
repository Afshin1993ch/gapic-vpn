package top.gapic.vpn

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.gapic.vpn.data.ServerRepository
import top.gapic.vpn.model.CountrySummary
import top.gapic.vpn.model.InstalledAppInfo
import top.gapic.vpn.model.LiveTunnelCheckResult
import top.gapic.vpn.model.PersonalSubInfo
import top.gapic.vpn.model.ProVpnSettings
import top.gapic.vpn.model.ServerItem
import top.gapic.vpn.ui.theme.AccentAmber
import top.gapic.vpn.ui.theme.AccentEmerald
import top.gapic.vpn.ui.theme.AccentIndigo
import top.gapic.vpn.ui.theme.AccentRose
import top.gapic.vpn.ui.theme.BgMidnight
import top.gapic.vpn.ui.theme.BorderSubtle
import top.gapic.vpn.ui.theme.GapicVpnTheme
import top.gapic.vpn.ui.theme.SurfaceCard
import top.gapic.vpn.ui.theme.SurfaceCardElevated
import top.gapic.vpn.ui.theme.TextPrimary
import top.gapic.vpn.ui.theme.TextSecondary
import top.gapic.vpn.vpn.ConnectionStatus
import top.gapic.vpn.vpn.VpnStateHolder
import top.gapic.vpn.vpn.VpnTunnelService
import top.gapic.vpn.vpn.XrayCoreEnv
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var pendingCountryCode: String = "AUTO"
    private var pendingSpecificServer: ServerItem? = null
    private var pendingExcludeServerId: String? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            VpnTunnelService.startConnect(this, pendingCountryCode, pendingSpecificServer, pendingExcludeServerId)
        } else {
            VpnStateHolder.setDisconnected("برای اتصال VPN باید مجوز سیستم را تایید کنید.")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServerRepository.init(applicationContext)
        requestNotificationPermissionIfNeeded()

        setContent {
            GapicVpnTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    GapicVpnScreen(
                        onConnectRequested = { countryCode, specificServer, excludeId ->
                            initiateConnection(countryCode, specificServer, excludeId)
                        },
                        onDisconnectRequested = {
                            VpnTunnelService.stopConnect(this)
                        }
                    )
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun initiateConnection(
        countryCode: String,
        specificServer: ServerItem?,
        excludeServerId: String? = null
    ) {
        pendingCountryCode = countryCode
        pendingSpecificServer = specificServer
        pendingExcludeServerId = excludeServerId
        val prepIntent = VpnService.prepare(this)
        if (prepIntent != null) {
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            VpnTunnelService.startConnect(this, countryCode, specificServer, excludeServerId)
        }
    }
}

@Composable
private fun GapicVpnScreen(
    onConnectRequested: (countryCode: String, specificServer: ServerItem?, excludeId: String?) -> Unit,
    onDisconnectRequested: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val vpnState by VpnStateHolder.state.collectAsStateWithLifecycle()
    val payload by ServerRepository.payload.collectAsStateWithLifecycle()
    val personalServers by ServerRepository.personalServers.collectAsStateWithLifecycle()
    val personalSubInfo by ServerRepository.personalSubInfo.collectAsStateWithLifecycle()
    val proSettings by ServerRepository.proSettings.collectAsStateWithLifecycle()
    val turboBridgeEnabled by ServerRepository.turboBridgeEnabled.collectAsStateWithLifecycle()
    val localPings by ServerRepository.localPings.collectAsStateWithLifecycle()
    val iranOpenIds by ServerRepository.iranOpenIds.collectAsStateWithLifecycle()
    val isRefreshing by ServerRepository.isRefreshing.collectAsStateWithLifecycle()
    val isRefreshingSub by ServerRepository.isRefreshingSub.collectAsStateWithLifecycle()
    val isPinging by ServerRepository.isPinging.collectAsStateWithLifecycle()
    val lastSyncError by ServerRepository.lastSyncError.collectAsStateWithLifecycle()
    val selectedCountry by ServerRepository.selectedCountry.collectAsStateWithLifecycle()

    var expandedCountry by remember { mutableStateOf<String?>(null) }
    var showAddServerDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAppBypassDialog by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableLongStateOf(0L) }

    var isTestingLiveSpeed by remember { mutableStateOf(false) }
    var liveTestResult by remember { mutableStateOf<LiveTunnelCheckResult?>(null) }
    var liveTestError by remember { mutableStateOf<String?>(null) }

    // Reset live speed readout when disconnected or server changes
    LaunchedEffect(vpnState.status, vpnState.activeServer?.id) {
        if (vpnState.status != ConnectionStatus.CONNECTED) {
            liveTestResult = null
            liveTestError = null
        }
    }

    // Live foreground auto-refresh + automatic initial scan
    LaunchedEffect(Unit) {
        var didInitialScan = false
        while (true) {
            ServerRepository.refreshServers()
            if (ServerRepository.personalSubInfo.value != null) {
                ServerRepository.refreshPersonalSubscription()
            }
            if (!didInitialScan && VpnStateHolder.state.value.status == ConnectionStatus.DISCONNECTED) {
                didInitialScan = true
                ServerRepository.pingAllRepresentativeServers()
            }
            val mins = ServerRepository.getRefreshIntervalMinutes().coerceAtLeast(5L)
            delay(mins * 60_000L)
        }
    }

    // Live connection timer
    LaunchedEffect(vpnState.status, vpnState.connectedAtMs) {
        if (vpnState.status == ConnectionStatus.CONNECTED && vpnState.connectedAtMs > 0L) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - vpnState.connectedAtMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        } else {
            elapsedSeconds = 0L
        }
    }

    val allServers = payload?.servers.orEmpty()
    val serversByCountry = remember(allServers, localPings, iranOpenIds) {
        allServers.groupBy { it.countryCode }.mapValues { (_, list) ->
            list.sortedWith(
                compareByDescending<ServerItem> { srv ->
                    val p = localPings[srv.id]
                    when {
                        p != null && p > 0 -> 2000.0 - (p.coerceAtMost(2000L) / 2.0)
                        srv.id in iranOpenIds -> 900.0
                        p != null && p < 0 -> -5000.0
                        else -> srv.qualityScore.toDouble()
                    }
                }
            )
        }
    }
    val countries = remember(payload, localPings, iranOpenIds, serversByCountry, turboBridgeEnabled, personalServers) {
        val raw = payload?.countries.orEmpty()
        raw.sortedWith(
            compareByDescending<CountrySummary> { c ->
                val list = serversByCountry[c.code].orEmpty()
                val greenCount = list.count { (localPings[it.id] ?: 0L) > 0L }
                val tcpOpenCount = list.count { it.id in iranOpenIds }
                when {
                    greenCount > 0 -> 2000 + greenCount * 10
                    tcpOpenCount > 0 -> 1000 + tcpOpenCount * 5
                    else -> 0
                }
            }.thenBy { c ->
                val list = serversByCountry[c.code].orEmpty()
                list.mapNotNull { localPings[it.id] }.filter { it > 0L }.minOrNull() ?: (c.bestDelayMs.toLong() + 10000L)
            }
        )
    }

    Scaffold(
        containerColor = BgMidnight,
        topBar = {
            Surface(color = BgMidnight) {
                TopHeaderBar(
                    totalServers = allServers.size,
                    updatedEpoch = payload?.updatedEpoch ?: 0L,
                    isRefreshing = isRefreshing,
                    isPinging = isPinging,
                    onRefresh = {
                        scope.launch {
                            ServerRepository.refreshServers()
                            ServerRepository.refreshPersonalSubscription()
                        }
                    },
                    onPingTest = { scope.launch { ServerRepository.pingAllRepresentativeServers() } },
                    onAddPersonal = { showAddServerDialog = true },
                    onOpenSettings = { showSettingsDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Hero connect/disconnect section
            item {
                HeroConnectCard(
                    vpnStatus = vpnState.status,
                    statusMessage = vpnState.statusMessage,
                    activeServer = vpnState.activeServer,
                    activeRealPingMs = vpnState.activeRealPingMs,
                    elapsedSeconds = elapsedSeconds,
                    uplinkBps = vpnState.uplinkBps,
                    downlinkBps = vpnState.downlinkBps,
                    totalUpBytes = vpnState.totalUpBytes,
                    totalDownBytes = vpnState.totalDownBytes,
                    selectedCountryLabel = resolveSelectionLabel(selectedCountry, countries, personalServers),
                    isTestingLiveSpeed = isTestingLiveSpeed,
                    liveTestResult = liveTestResult,
                    liveTestError = liveTestError,
                    onPowerClick = {
                        when (vpnState.status) {
                            ConnectionStatus.DISCONNECTED -> onConnectRequested(selectedCountry, null, null)
                            ConnectionStatus.CONNECTING, ConnectionStatus.CONNECTED -> onDisconnectRequested()
                        }
                    },
                    onSwitchFasterClick = {
                        onConnectRequested(selectedCountry, null, vpnState.activeServer?.id)
                    },
                    onTestLiveTunnel = {
                        scope.launch {
                            isTestingLiveSpeed = true
                            liveTestError = null
                            val res = ServerRepository.testActiveTunnelRealSpeedAndIp()
                            isTestingLiveSpeed = false
                            res.onSuccess { liveTestResult = it }
                            res.onFailure { liveTestError = it.message }
                        }
                    }
                )
            }

            // Active PRO Protection Badges strip
            item {
                ProBadgesRow(
                    settings = proSettings,
                    onOpenSettings = { showSettingsDialog = true }
                )
            }

            // Error banner
            val errMsg = vpnState.lastError ?: lastSyncError
            if (!errMsg.isNullOrBlank()) {
                item {
                    ErrorBanner(
                        message = errMsg,
                        onDismiss = {
                            VpnStateHolder.clearError()
                            ServerRepository.clearSyncError()
                        }
                    )
                }
            }

            // VIP Subscription Quota Card (when personal subscription is imported!)
            if (personalSubInfo != null) {
                item {
                    PersonalSubscriptionQuotaCard(
                        subInfo = personalSubInfo!!,
                        serverCount = personalServers.size,
                        isRefreshing = isRefreshingSub,
                        onRefresh = {
                            scope.launch {
                                ServerRepository.refreshPersonalSubscription()
                            }
                        }
                    )
                }
            }

            // Turbo Bridge card
            item {
                TurboBridgeCard(
                    hasPersonalServer = personalServers.isNotEmpty(),
                    enabled = turboBridgeEnabled,
                    onToggle = { enabled ->
                        ServerRepository.setTurboBridgeEnabled(enabled)
                        scope.launch { ServerRepository.pingAllRepresentativeServers() }
                    },
                    onAddPersonalClick = { showAddServerDialog = true }
                )
            }

            // Personal VIP servers (right at top when present!)
            if (personalServers.isNotEmpty()) {
                item {
                    SectionTitle(
                        title = "سرورهای اختصاصی من (${personalServers.size} مسیر)",
                        trailing = if (isPinging) "در حال تست پینگ..." else "اتصال مستقیم پرسرعت"
                    )
                }
                items(personalServers, key = { it.id }) { srv ->
                    val ping = localPings[srv.id]
                    PersonalServerRow(
                        server = srv,
                        isActive = vpnState.activeServer?.id == srv.id && vpnState.status == ConnectionStatus.CONNECTED,
                        measuredPing = ping,
                        onConnect = { onConnectRequested("CUSTOM", srv, null) },
                        onDelete = { ServerRepository.removePersonalServer(srv.id) }
                    )
                }
            }

            // Auto Fastest option
            item {
                SectionTitle(
                    title = if (turboBridgeEnabled && personalServers.isNotEmpty()) {
                        "تغییر کشور با پل توربو ⚡"
                    } else {
                        "انتخاب موقعیت و سرور"
                    },
                    trailing = if (isPinging) "در حال تست..." else null
                )
                Spacer(modifier = Modifier.height(8.dp))
                AutoFastestCard(
                    isSelected = selectedCountry == "AUTO",
                    totalServers = allServers.size,
                    isTurbo = turboBridgeEnabled && personalServers.isNotEmpty(),
                    onClick = {
                        ServerRepository.setSelectedCountry("AUTO")
                        if (vpnState.status == ConnectionStatus.CONNECTED) {
                            onConnectRequested("AUTO", null, null)
                        }
                    }
                )
            }

            // Country list with flags
            if (countries.isEmpty() && isRefreshing) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = AccentEmerald, strokeWidth = 3.dp)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "در حال دریافت لیست سرورهای تست‌شده...",
                                color = TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            } else if (countries.isEmpty()) {
                item {
                    EmptyServerCard(onRetry = { scope.launch { ServerRepository.refreshServers() } })
                }
            } else {
                item {
                    SectionTitle(
                        title = "کشورهای فعال (${countries.size} کشور)",
                        trailing = "به‌روزرسانی هر ${ServerRepository.getRefreshIntervalMinutes()} دقیقه"
                    )
                }
                items(countries, key = { it.code }) { country ->
                    val countryServers = serversByCountry[country.code].orEmpty()
                    val bestLocalPing = countryServers.mapNotNull { localPings[it.id] }.filter { it > 0 }.minOrNull()
                    val isSelected = selectedCountry.equals(country.code, ignoreCase = true)
                    val isExpanded = expandedCountry == country.code

                    CountryAccordionCard(
                        country = country,
                        servers = countryServers,
                        localPings = localPings,
                        iranOpenCount = countryServers.count { it.id in iranOpenIds || (localPings[it.id] ?: 0L) > 0L },
                        bestLocalPing = bestLocalPing,
                        isSelected = isSelected,
                        isExpanded = isExpanded,
                        activeServerId = if (vpnState.status == ConnectionStatus.CONNECTED) vpnState.activeServer?.id else null,
                        onSelectCountry = {
                            ServerRepository.setSelectedCountry(country.code)
                            if (vpnState.status == ConnectionStatus.CONNECTED) {
                                onConnectRequested(country.code, null, null)
                            }
                        },
                        onToggleExpand = {
                            expandedCountry = if (isExpanded) null else country.code
                        },
                        onSelectSpecificServer = { srv ->
                            ServerRepository.setSelectedCountry(country.code)
                            onConnectRequested(country.code, srv, null)
                        }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "گپیک VPN نسخه حرفه‌ای ۳.۱ · مجهز به تست سرعت واقعی ایران (ضد سرورهای کند) + پل توربو.",
                    color = TextSecondary.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                )
            }
        }
    }

    if (showAddServerDialog) {
        AddPersonalServerDialog(
            onDismiss = { showAddServerDialog = false },
            onAddSuspend = { rawText, label ->
                val res = ServerRepository.importPersonalInput(rawText, label, replaceExistingFromSub = true)
                if (res.isSuccess) {
                    showAddServerDialog = false
                    scope.launch { ServerRepository.pingAllRepresentativeServers() }
                }
                res
            }
        )
    }

    if (showSettingsDialog) {
        ProSettingsDialog(
            coreVersion = remember { XrayCoreEnv.getCoreVersion(context) },
            settings = proSettings,
            currentUrl = ServerRepository.getServersUrl(),
            currentInterval = ServerRepository.getRefreshIntervalMinutes(),
            onOpenAppBypass = {
                showSettingsDialog = false
                showAppBypassDialog = true
            },
            onDismiss = { showSettingsDialog = false },
            onSave = { newSettings, newUrl, newInterval ->
                ServerRepository.updateProSettings { newSettings }
                if (newUrl.isNotBlank()) {
                    ServerRepository.setCustomServersUrl(newUrl)
                }
                ServerRepository.setRefreshIntervalMinutes(newInterval)
                showSettingsDialog = false
                scope.launch { ServerRepository.refreshServers() }
            }
        )
    }

    if (showAppBypassDialog) {
        AppBypassPickerDialog(
            initialSelected = proSettings.customBypassPackages,
            bypassIranAppsEnabled = proSettings.bypassIranApps,
            onDismiss = { showAppBypassDialog = false },
            onSave = { newCustomSet ->
                ServerRepository.updateProSettings { it.copy(customBypassPackages = newCustomSet) }
                showAppBypassDialog = false
            }
        )
    }
}

@Composable
private fun PersonalSubscriptionQuotaCard(
    subInfo: PersonalSubInfo,
    serverCount: Int,
    isRefreshing: Boolean,
    onRefresh: () -> Unit
) {
    val pct = subInfo.progressFraction
    val barColor = when {
        pct >= 0.90f -> AccentRose
        pct >= 0.75f -> AccentAmber
        else -> AccentEmerald
    }
    val expireText = remember(subInfo.expireEpoch) {
        if (subInfo.expireEpoch <= 0L) {
            "نامحدود ∞"
        } else {
            val daysLeft = ((subInfo.expireEpoch - System.currentTimeMillis() / 1000L) / 86400L)
            if (daysLeft > 0L) "$daysLeft روز مانده" else "منقضی‌شده"
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, AccentIndigo.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "💎", fontSize = 20.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = subInfo.title,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "$serverCount مسیر اختصاصی · انقضا: $expireText",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    modifier = Modifier.size(36.dp)
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            color = AccentEmerald,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "به‌روزرسانی حجم",
                            tint = AccentEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (subInfo.totalBytes > 0L) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "مصرف‌شده: ${formatBytes(subInfo.usedBytes)} از ${formatBytes(subInfo.totalBytes)}",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "مانده: ${formatBytes(subInfo.remainingBytes)}",
                        color = barColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Spacer(modifier = Modifier.height(7.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(BgMidnight)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(pct.coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(barColor.copy(alpha = 0.75f), barColor)
                                )
                            )
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "↓ دانلود: ${formatBytes(subInfo.downloadBytes)}",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = "↑ آپلود: ${formatBytes(subInfo.uploadBytes)}",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = "${(pct * 100).toInt()}٪",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ProBadgesRow(
    settings: ProVpnSettings,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenSettings() },
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        MiniFeatureBadge(
            text = if (settings.blockQuic) "🎬 ضدتیک یوتیوب" else "QUIC باز",
            active = settings.blockQuic,
            modifier = Modifier.weight(1f)
        )
        MiniFeatureBadge(
            text = if (settings.adBlockEnabled) "🛡️ تبلیغ‌شکن" else "تبلیغات باز",
            active = settings.adBlockEnabled,
            modifier = Modifier.weight(1f)
        )
        MiniFeatureBadge(
            text = if (settings.bypassIranApps || settings.bypassIranDomains) "🇮🇷 ایران مستقیم" else "همه VPN",
            active = settings.bypassIranApps || settings.bypassIranDomains,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MiniFeatureBadge(text: String, active: Boolean, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (active) AccentEmerald.copy(alpha = 0.12f) else SurfaceCard,
        border = BorderStroke(1.dp, if (active) AccentEmerald.copy(alpha = 0.4f) else BorderSubtle)
    ) {
        Text(
            text = text,
            color = if (active) AccentEmerald else TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun TopHeaderBar(
    totalServers: Int,
    updatedEpoch: Long,
    isRefreshing: Boolean,
    isPinging: Boolean,
    onRefresh: () -> Unit,
    onPingTest: () -> Unit,
    onAddPersonal: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "refreshSpin")
    val spinAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "گپیک VPN",
                color = TextPrimary,
                fontSize = 20.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val updatedText = formatRelativeTime(updatedEpoch)
            Text(
                text = if (totalServers > 0) "$totalServers سرور فعال · $updatedText" else "به‌روزرسانی خودکار سرورها",
                color = TextSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPingTest, enabled = !isPinging && totalServers > 0, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = "تست پینگ",
                    tint = if (isPinging) AccentAmber else AccentEmerald
                )
            }
            IconButton(onClick = onRefresh, enabled = !isRefreshing, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "به‌روزرسانی",
                    tint = TextPrimary,
                    modifier = Modifier.rotate(if (isRefreshing) spinAngle else 0f)
                )
            }
            IconButton(onClick = onAddPersonal, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "افزودن سرور شخصی",
                    tint = TextPrimary
                )
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "تنظیمات حرفه‌ای",
                    tint = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun HeroConnectCard(
    vpnStatus: ConnectionStatus,
    statusMessage: String,
    activeServer: ServerItem?,
    activeRealPingMs: Long?,
    elapsedSeconds: Long,
    uplinkBps: Long,
    downlinkBps: Long,
    totalUpBytes: Long,
    totalDownBytes: Long,
    selectedCountryLabel: String,
    isTestingLiveSpeed: Boolean,
    liveTestResult: LiveTunnelCheckResult?,
    liveTestError: String?,
    onPowerClick: () -> Unit,
    onSwitchFasterClick: () -> Unit,
    onTestLiveTunnel: () -> Unit
) {
    val ringColor by animateColorAsState(
        targetValue = when (vpnStatus) {
            ConnectionStatus.CONNECTED -> AccentEmerald
            ConnectionStatus.CONNECTING -> AccentAmber
            ConnectionStatus.DISCONNECTED -> AccentIndigo
        },
        animationSpec = tween(400),
        label = "ringColor"
    )

    val pulseTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (vpnStatus == ConnectionStatus.DISCONNECTED) 1f else 1.09f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, ringColor.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(172.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(164.dp)
                        .scale(pulseScale)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    ringColor.copy(alpha = 0.28f),
                                    ringColor.copy(alpha = 0.04f),
                                    Color.Transparent
                                )
                            )
                        )
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(132.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    ringColor.copy(alpha = 0.92f),
                                    ringColor.copy(alpha = 0.65f)
                                )
                            )
                        )
                        .border(2.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable { onPowerClick() }
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (vpnStatus == ConnectionStatus.CONNECTING) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(34.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = "اتصال / قطع",
                                tint = Color.White,
                                modifier = Modifier.size(42.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = when (vpnStatus) {
                                ConnectionStatus.CONNECTED -> "متصل"
                                ConnectionStatus.CONNECTING -> "در حال اتصال"
                                ConnectionStatus.DISCONNECTED -> "اتصال"
                            },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (vpnStatus == ConnectionStatus.CONNECTED) {
                            Text(
                                text = formatTimer(elapsedSeconds),
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = if (vpnStatus == ConnectionStatus.DISCONNECTED) {
                    "موقعیت انتخابی: $selectedCountryLabel"
                } else {
                    statusMessage
                },
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )

            if (vpnStatus == ConnectionStatus.CONNECTED && activeServer != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SurfaceCardElevated)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatBadge(label = "دانلود", value = "↓ ${formatSpeed(downlinkBps)}", color = AccentEmerald)
                    StatBadge(label = "آپلود", value = "↑ ${formatSpeed(uplinkBps)}", color = AccentIndigo)
                    StatBadge(label = "مصرف نشست", value = formatBytes(totalDownBytes + totalUpBytes), color = TextPrimary)
                    StatBadge(
                        label = "پینگ",
                        value = activeRealPingMs?.let { "${it}ms" } ?: "فعال",
                        color = AccentAmber
                    )
                }

                // Live verified exit IP & speed readout
                if (liveTestResult != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AccentEmerald.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "🌐 ${liveTestResult.countryCode} ${liveTestResult.city} (${liveTestResult.exitIp})",
                                color = TextPrimary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "⚡ ${String.format(Locale.US, "%.2f", liveTestResult.speedMbps)} Mbps",
                                color = AccentEmerald,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else if (!liveTestError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = liveTestError, color = AccentRose, fontSize = 11.sp)
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onTestLiveTunnel,
                        enabled = !isTestingLiveSpeed,
                        border = BorderStroke(1.dp, AccentIndigo.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isTestingLiveSpeed) {
                            CircularProgressIndicator(
                                color = AccentIndigo,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = AccentIndigo,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isTestingLiveSpeed) "تست سرعت..." else "تست آی‌پی و سرعت",
                            color = TextPrimary,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }

                    if (!activeServer.isPersonal) {
                        OutlinedButton(
                            onClick = onSwitchFasterClick,
                            border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = AccentEmerald,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "سرور سریع‌تر بعدی",
                                color = TextPrimary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatBadge(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = TextSecondary, fontSize = 10.sp)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TurboBridgeCard(
    hasPersonalServer: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onAddPersonalClick: () -> Unit
) {
    val active = hasPersonalServer && enabled
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { if (!hasPersonalServer) onAddPersonalClick() else onToggle(!enabled) },
        shape = RoundedCornerShape(16.dp),
        color = if (active) AccentEmerald.copy(alpha = 0.14f) else SurfaceCard,
        border = BorderStroke(1.dp, if (active) AccentEmerald.copy(alpha = 0.7f) else BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = if (active) "⚡" else "🛡️", fontSize = 24.sp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasPersonalServer) "پل توربو (همه کشورها با سرعت بالا)" else "افزودن سرور شخصی / سابسکریپشن",
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = when {
                        !hasPersonalServer -> "لینک اشتراک فنلاند/آلمان خودت رو اضافه کن تا حجم مصرفی + ۱۸ کشور پرسرعت فعال بشه"
                        active -> "فعال — پرچم‌های آمریکا/انگلیس/هلند از روی سرور اختصاصی تو عبور می‌کنن"
                        else -> "خاموش — اتصال مستقیم به سرورهای رایگان عمومی"
                    },
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
            if (hasPersonalServer) {
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = AccentEmerald
                    )
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "افزودن",
                    tint = AccentEmerald,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun AutoFastestCard(
    isSelected: Boolean,
    totalServers: Int,
    isTurbo: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) AccentIndigo.copy(alpha = 0.22f) else SurfaceCard,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) AccentIndigo else BorderSubtle
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "🚀", fontSize = 26.sp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "انتخاب خودکار (سریع‌ترین سرور)",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = when {
                        totalServers == 0 -> "در انتظار دریافت لیست سرورها"
                        isTurbo -> "انتخاب بهترین کشور از روی پل توربوی اختصاصی"
                        else -> "تست واقعی از اینترنت شما و اتصال به بهترین سرور"
                    },
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "انتخاب شده",
                    tint = AccentEmerald,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun PersonalServerRow(
    server: ServerItem,
    isActive: Boolean,
    measuredPing: Long?,
    onConnect: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onConnect() },
        shape = RoundedCornerShape(14.dp),
        color = if (isActive) AccentEmerald.copy(alpha = 0.16f) else SurfaceCard,
        border = BorderStroke(1.dp, if (isActive) AccentEmerald else BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = AccentAmber,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = server.name,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${server.protoLabel} · ${server.host}:${server.port}",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (measuredPing != null) {
                PingPill(pingMs = measuredPing)
                Spacer(modifier = Modifier.width(6.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "حذف",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CountryAccordionCard(
    country: CountrySummary,
    servers: List<ServerItem>,
    localPings: Map<String, Long>,
    iranOpenCount: Int,
    bestLocalPing: Long?,
    isSelected: Boolean,
    isExpanded: Boolean,
    activeServerId: String?,
    onSelectCountry: () -> Unit,
    onToggleExpand: () -> Unit,
    onSelectSpecificServer: (ServerItem) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) SurfaceCardElevated else SurfaceCard,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) AccentEmerald else BorderSubtle
        )
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectCountry() }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = country.flag, fontSize = 28.sp)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = country.nameFa,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "(${country.code})",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    val speedHint = if (country.bestSpeedMbps > 0.0) {
                        " · تا ${String.format(Locale.US, "%.0f", country.bestSpeedMbps)} Mbps"
                    } else {
                        ""
                    }
                    val openHint = if (iranOpenCount > 0) "$iranOpenCount سرور باز" else "${country.count} سرور"
                    Text(
                        text = "$openHint$speedHint",
                        color = if (iranOpenCount > 0) AccentEmerald else TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val shownPing = bestLocalPing ?: country.bestDelayMs.toLong()
                PingPill(pingMs = shownPing, isLocal = bestLocalPing != null)

                Spacer(modifier = Modifier.width(6.dp))
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "انتخاب شده",
                        tint = AccentEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "نمایش سرورها",
                        tint = TextSecondary
                    )
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = BorderSubtle, thickness = 0.8.dp)
                    Spacer(modifier = Modifier.height(2.dp))
                    servers.forEach { srv ->
                        val localMs = localPings[srv.id]
                        val isSrvActive = activeServerId == srv.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isSrvActive) AccentEmerald.copy(alpha = 0.16f)
                                    else BgMidnight.copy(alpha = 0.55f)
                                )
                                .clickable { onSelectSpecificServer(srv) }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = srv.name,
                                    color = if (isSrvActive) AccentEmerald else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = buildString {
                                        append(srv.protoLabel)
                                        if (srv.speedMbps > 0.0) {
                                            append(" · ")
                                            append(String.format(Locale.US, "%.0f", srv.speedMbps))
                                            append(" Mbps")
                                        }
                                        if (srv.isResidential) {
                                            append(" · مسکونی")
                                        } else if (srv.cleanIp) {
                                            append(" · تمیز")
                                        }
                                    },
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            PingPill(
                                pingMs = localMs ?: srv.delayMs.toLong(),
                                isLocal = localMs != null
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PingPill(pingMs: Long, isLocal: Boolean = true) {
    val (bg, fg, txt) = when {
        pingMs < 0 -> Triple(AccentRose.copy(alpha = 0.18f), AccentRose, "ناموفق")
        pingMs == 0L -> Triple(BorderSubtle.copy(alpha = 0.4f), TextSecondary, "—")
        pingMs < 350 -> Triple(AccentEmerald.copy(alpha = 0.18f), AccentEmerald, "${pingMs}ms")
        pingMs < 900 -> Triple(AccentAmber.copy(alpha = 0.18f), AccentAmber, "${pingMs}ms")
        else -> Triple(BorderSubtle.copy(alpha = 0.5f), TextSecondary, "${pingMs}ms")
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = if (isLocal || pingMs <= 0) txt else "~$txt",
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = AccentRose.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, AccentRose.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = AccentRose,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                color = TextPrimary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "بستن",
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyServerCard(onRetry: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "لیست سرورها هنوز دریافت نشده",
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "از اتصال اینترنت مطمئن شوید و دکمه دریافت لیست را بزنید.",
                color = TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald)
            ) {
                Text(text = "دریافت لیست سرورها", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                color = TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun AddPersonalServerDialog(
    onDismiss: () -> Unit,
    onAddSuspend: suspend (rawText: String, label: String?) -> Result<Int>
) {
    val scope = rememberCoroutineScope()
    var uriText by remember { mutableStateOf("") }
    var nameText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isLoading) onDismiss() },
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "افزودن سرور شخصی یا سابسکریپشن",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "لینک کامل سابسکریپشن (https://... برای نمایش حجم و کل مسیرها) یا کانفیگ مستقیم (vless://) را وارد کنید:",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = nameText,
                    onValueChange = { nameText = it },
                    label = { Text("نام دلخواه (اختیاری)") },
                    singleLine = true,
                    enabled = !isLoading,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uriText,
                    onValueChange = {
                        uriText = it
                        errorText = null
                    },
                    label = { Text("لینک سابسکریپشن یا vless://...") },
                    minLines = 3,
                    maxLines = 5,
                    enabled = !isLoading,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = AccentEmerald, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = "در حال دریافت سرورها و حجم اشتراک...", color = TextSecondary, fontSize = 12.sp)
                    }
                }
                if (!errorText.isNullOrBlank()) {
                    Text(text = errorText!!, color = AccentRose, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isLoading,
                onClick = {
                    scope.launch {
                        isLoading = true
                        errorText = null
                        val res = onAddSuspend(uriText, nameText.ifBlank { null })
                        isLoading = false
                        if (res.isFailure) {
                            errorText = res.exceptionOrNull()?.message ?: "لینک نامعتبر است"
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald)
            ) {
                Text("ذخیره و فعال‌سازی", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(enabled = !isLoading, onClick = onDismiss) {
                Text("انصراف", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun ProSettingsDialog(
    coreVersion: String,
    settings: ProVpnSettings,
    currentUrl: String,
    currentInterval: Long,
    onOpenAppBypass: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (ProVpnSettings, url: String, intervalMinutes: Long) -> Unit
) {
    var draft by remember { mutableStateOf(settings) }
    var urlInput by remember { mutableStateOf(currentUrl) }
    var selectedInterval by remember { mutableLongStateOf(currentInterval) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "تنظیمات حرفه‌ای شبکه",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingToggleRow(
                    title = "بلاک QUIC (UDP 443)",
                    subtitle = "جلوگیری از گیر کردن یوتیوب و اینستاگرام روی UDP",
                    checked = draft.blockQuic,
                    onCheckedChange = { draft = draft.copy(blockQuic = it) }
                )
                SettingToggleRow(
                    title = "تبلیغ‌شکن داخلی (AdBlock)",
                    subtitle = "حذف تبلیغات و ردیاب‌ها در کل گوشی بدون اپ اضافه",
                    checked = draft.adBlockEnabled,
                    onCheckedChange = { draft = draft.copy(adBlockEnabled = it) }
                )
                SettingToggleRow(
                    title = "عبور مستقیم اپ‌های ایرانی",
                    subtitle = "اسنپ، دیجی‌کالا، روبیکا، بله، ایتا، نوبیتکس و بانک‌ها بدون VPN",
                    checked = draft.bypassIranApps,
                    onCheckedChange = { draft = draft.copy(bypassIranApps = it) }
                )
                SettingToggleRow(
                    title = "عبور مستقیم سایت‌های .ir",
                    subtitle = "باز شدن سریع سایت‌های داخلی بدون افت سرعت",
                    checked = draft.bypassIranDomains,
                    onCheckedChange = { draft = draft.copy(bypassIranDomains = it) }
                )
                SettingToggleRow(
                    title = "بازیابی خودکار بعد از تماس تلفنی",
                    subtitle = "وصل شدن مجدد تونل پس از قطع تماس یا تغییر وای‌فای/دیتا",
                    checked = draft.autoCallRecovery,
                    onCheckedChange = { draft = draft.copy(autoCallRecovery = it) }
                )
                SettingToggleRow(
                    title = "تکه‌تکه‌سازی TLS (Fragment)",
                    subtitle = "فقط برای مسیرهای CDN/WS در شرایط فیلترینگ شدید",
                    checked = draft.tlsFragmentForCdn,
                    onCheckedChange = { draft = draft.copy(tlsFragmentForCdn = it) }
                )

                OutlinedButton(
                    onClick = onOpenAppBypass,
                    border = BorderStroke(1.dp, AccentIndigo.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = null, tint = AccentIndigo, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "انتخاب دستی اپ‌های بدون VPN (${draft.customBypassPackages.size})",
                        color = TextPrimary,
                        fontSize = 12.sp
                    )
                }

                HorizontalDivider(color = BorderSubtle)

                Text(
                    text = "سرور DNS اختصاصی:",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("CLOUDFLARE" to "1.1.1.1", "GOOGLE" to "8.8.8.8", "ADGUARD" to "AdGuard").forEach { (id, label) ->
                        FilterChip(
                            selected = draft.dnsPreset == id,
                            onClick = { draft = draft.copy(dnsPreset = id) },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentEmerald.copy(alpha = 0.25f),
                                selectedLabelColor = AccentEmerald
                            )
                        )
                    }
                }

                Text(
                    text = "بازه آپدیت خودکار لیست کشورها:",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5L to "۵ دقیقه", 15L to "۱۵ دقیقه", 30L to "۳۰ دقیقه").forEach { (mins, label) ->
                        FilterChip(
                            selected = selectedInterval == mins,
                            onClick = { selectedInterval = mins },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentEmerald.copy(alpha = 0.25f),
                                selectedLabelColor = AccentEmerald
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("آدرس بک‌اند servers.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "هسته VPN: $coreVersion · نسخه برنامه ۳.۰.۰",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draft, urlInput, selectedInterval) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald)
            ) {
                Text("ذخیره تنظیمات", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("بستن", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = TextSecondary, fontSize = 10.sp, lineHeight = 14.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = AccentEmerald
            )
        )
    }
}

@Composable
private fun AppBypassPickerDialog(
    initialSelected: Set<String>,
    bypassIranAppsEnabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit
) {
    val allApps = remember { ServerRepository.listLaunchableApps() }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(initialSelected) }

    val filtered = remember(allApps, search) {
        if (search.isBlank()) allApps
        else allApps.filter {
            it.label.contains(search, ignoreCase = true) ||
                it.packageName.contains(search, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "اپ‌های مستثنا از VPN",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("جستجوی نام برنامه...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { it.packageName }) { app: InstalledAppInfo ->
                        val isPreset = bypassIranAppsEnabled && app.isIranianPreset
                        val isChecked = isPreset || app.packageName in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !isPreset) {
                                    selected = if (app.packageName in selected) {
                                        selected - app.packageName
                                    } else {
                                        selected + app.packageName
                                    }
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                enabled = !isPreset,
                                onCheckedChange = { checked ->
                                    selected = if (checked) selected + app.packageName else selected - app.packageName
                                },
                                colors = CheckboxDefaults.colors(checkedColor = AccentEmerald)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isPreset) "اپ ایرانی (خودکار بدون VPN)" else app.packageName,
                                    color = if (isPreset) AccentEmerald else TextSecondary,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selected) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald)
            ) {
                Text("ذخیره", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("بستن", color = TextSecondary)
            }
        }
    )
}

private fun resolveSelectionLabel(
    code: String,
    countries: List<CountrySummary>,
    personal: List<ServerItem>
): String {
    if (code == "AUTO") return "🚀 سریع‌ترین خودکار"
    if (code == "CUSTOM") return "⭐ سرور اختصاصی (${personal.size})"
    val found = countries.firstOrNull { it.code.equals(code, ignoreCase = true) }
    return if (found != null) "${found.flag} ${found.nameFa}" else code
}

private fun formatTimer(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}

private fun formatSpeed(bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
        bytesPerSec >= 1_024 -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1_024.0)
        else -> "$bytesPerSec B/s"
    }
}

private fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", safe / 1_073_741_824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.0f KB", safe / 1_024.0)
        else -> "$safe B"
    }
}

private fun formatRelativeTime(epochSec: Long): String {
    if (epochSec <= 0L) return "آماده"
    val diffMin = ((System.currentTimeMillis() / 1000L) - epochSec) / 60L
    return when {
        diffMin < 1 -> "هم‌اکنون آپدیت شد"
        diffMin < 60 -> "آپدیت $diffMin دقیقه پیش"
        diffMin < 1440 -> "آپدیت ${diffMin / 60} ساعت پیش"
        else -> "آپدیت ${diffMin / 1440} روز پیش"
    }
}
