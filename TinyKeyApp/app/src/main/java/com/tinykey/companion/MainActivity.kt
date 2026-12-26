package com.tinykey.companion

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.rgb(14, 14, 16))
        )
        val app = application as TinyKeyApplication
        setContent {
            TinyKeyRootApp(app)
        }
    }
}

private enum class AppTab(val route: String, val label: String) {
    HOME("home", "My TinyKey"),
    FACES("faces", "Face Maker"),
    DRAW("draw", "Draw"),
    MORE("utilities", "Utilities")
}

private enum class MoreSubPage(val route: String) {
    HUB("utilities"),
    FIND_KEY("utilities/findkey"),
    REMINDERS("utilities/reminders"),
    NOTIFICATIONS("utilities/notifications"),
    THEMES("utilities/themes"),
    GAMES("utilities/games"),
    BLUETOOTH("utilities/bluetooth")
}

@Composable
fun TinyKeyRootApp(app: TinyKeyApplication) {
    val ble = app.bleManager
    val phoneFinder = app.phoneFinder
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("tinykey_app", Context.MODE_PRIVATE) }

    val connState by ble.connState.collectAsState()
    val statusLog by ble.statusLog.collectAsState()
    val bonded by ble.bondedDevice.collectAsState()
    val isRinging by phoneFinder.isRinging.collectAsState()
    val isKeyRinging by ble.findKeyRinging.collectAsState()
    val recentNotifs by app.recentNotifs.collectAsState()
    val isConnected = connState == TinyKeyBleManager.ConnState.CONNECTED

    var theme by remember {
        val savedId = prefs.getString("theme", AppThemePalette.WATCH_ORANGE.id)
        mutableStateOf(AppThemePalette.entries.firstOrNull { it.id == savedId } ?: AppThemePalette.WATCH_ORANGE)
    }
    var activeFace by remember {
        val id = prefs.getInt("face_id", WatchFaceStyle.DIGITAL.id)
        mutableStateOf(WatchFaceStyle.entries.firstOrNull { it.id == id } ?: WatchFaceStyle.DIGITAL)
    }
    var activeAnim by remember {
        val id = prefs.getInt("anim_id", HomeAnimStyle.STARS.id)
        mutableStateOf(HomeAnimStyle.entries.firstOrNull { it.id == id } ?: HomeAnimStyle.STARS)
    }
    var use24h by remember { mutableStateOf(prefs.getBoolean("use_24h", false)) }
    var gamesMask by remember {
        val mask = if (prefs.contains("games_mask24")) {
            prefs.getInt("games_mask24", DEFAULT_GAMES_MASK) and ALL_GAMES_MASK
        } else {
            val legacyBonus = prefs.getInt("extra_games", 0) and 0x0F
            DEFAULT_GAMES_MASK or (legacyBonus shl 20)
        }
        mutableIntStateOf(mask)
    }

    var customBytes by remember {
        val b64 = prefs.getString("custom_img_b64", null)
        val arr = if (b64 != null) Base64.decode(b64, Base64.DEFAULT) else null
        mutableStateOf(arr)
    }

    val savedFaces = remember {
        mutableStateListOf<SavedFaceItem>().apply {
            add(SavedFaceItem("Digital", WatchFaceStyle.DIGITAL, HomeAnimStyle.STARS, null))
            add(SavedFaceItem("Analog", WatchFaceStyle.ANALOG, HomeAnimStyle.NONE, null))
            add(SavedFaceItem("Flip", WatchFaceStyle.FLIP, HomeAnimStyle.NONE, null))
            add(SavedFaceItem("Classic", WatchFaceStyle.CLASSIC, HomeAnimStyle.SPARK, null))
            val json = prefs.getString("saved_faces", null)
            if (json != null) {
                runCatching {
                    val arr = JSONArray(json)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val bytes = Base64.decode(o.getString("b64"), Base64.DEFAULT)
                        val fs = WatchFaceStyle.entries.firstOrNull { it.id == o.getInt("face") } ?: WatchFaceStyle.CUSTOM_CLOCK
                        val an = HomeAnimStyle.entries.firstOrNull { it.id == o.getInt("anim") } ?: HomeAnimStyle.NONE
                        add(SavedFaceItem(o.getString("name"), fs, an, bytes))
                    }
                }
            }
        }
    }

    val reminders = remember {
        mutableStateListOf<ReminderItem>().apply {
            val json = prefs.getString("reminders", null)
            if (json != null) {
                runCatching {
                    val arr = JSONArray(json)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(ReminderItem(o.getLong("id"), o.getString("time"), o.getString("text"), o.getBoolean("done")))
                    }
                }
            } else {
                add(ReminderItem(1L, "09:00", "Daily Check-In", false))
                add(ReminderItem(2L, "17:30", "Study Timer 25m", false))
            }
        }
    }

    fun persistPrefs() {
        val remArr = JSONArray()
        reminders.forEach { r ->
            remArr.put(JSONObject().apply {
                put("id", r.id); put("time", r.timeStr); put("text", r.text); put("done", r.done)
            })
        }
        val faceArr = JSONArray()
        savedFaces.filter { it.customBytes != null }.forEach { f ->
            faceArr.put(JSONObject().apply {
                put("name", f.name); put("face", f.faceStyle.id); put("anim", f.animStyle.id)
                put("b64", Base64.encodeToString(f.customBytes, Base64.NO_WRAP))
            })
        }
        prefs.edit()
            .putString("theme", theme.id)
            .putInt("face_id", activeFace.id)
            .putInt("anim_id", activeAnim.id)
            .putBoolean("use_24h", use24h)
            .putInt("games_mask24", gamesMask and ALL_GAMES_MASK)
            .putString("reminders", remArr.toString())
            .putString("saved_faces", faceArr.toString())
            .apply {
                customBytes?.let { putString("custom_img_b64", Base64.encodeToString(it, Base64.NO_WRAP)) }
            }
            .apply()
    }

    // Full real-time sync whenever TinyKey connects or wakes up
    var lastUploadedImgBytes by remember { mutableStateOf<ByteArray?>(null) }
    var lastFullSyncMs by remember { mutableLongStateOf(0L) }

    fun syncAllToTinyKey() {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastFullSyncMs < 1500L) return
        lastFullSyncMs = nowMs
        ble.syncTime()
        if (activeFace == WatchFaceStyle.CUSTOM_IMG || activeFace == WatchFaceStyle.CUSTOM_CLOCK) {
            customBytes?.let {
                ble.sendCustomImage128x64(it)
                lastUploadedImgBytes = it
            }
        }
        ble.syncFaceConfig(activeFace, activeAnim, use24h, gamesMask)
        ble.syncReminders(reminders)
        TinyKeyNotificationListener.syncActiveSelected(context)
    }

    val latestSyncAll by rememberUpdatedState(::syncAllToTinyKey)

    // Bidirectional reminder updates + persistent onReadyForSync on every connect/reconnect
    DisposableEffect(Unit) {
        ble.onReadyForSync = { latestSyncAll() }
        ble.onRemoteRemindersReceived = { blob ->
            val parsed = blob.lines().filter { it.contains("|") }.mapIndexedNotNull { idx, line ->
                val parts = line.split("|", limit = 3)
                if (parts.size == 3) ReminderItem(1000L + idx, parts[1], parts[2], parts[0] == "1") else null
            }
            if (parsed.isNotEmpty()) {
                reminders.clear()
                reminders.addAll(parsed)
                persistPrefs()
            }
        }
        onDispose {
            ble.onReadyForSync = null
            ble.onRemoteRemindersReceived = null
        }
    }

    // Auto-connect bonded TinyKey on app launch/resume + sync clock immediately on resume or time change
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ble.tryAutoConnectIfPermitted()
                if (ble.connState.value == TinyKeyBleManager.ConnState.CONNECTED) {
                    ble.syncTime(silent = true)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        val timeReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (ble.connState.value == TinyKeyBleManager.ConnState.CONNECTED) {
                    ble.syncTime(silent = true)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(timeReceiver, filter)
        onDispose { runCatching { context.unregisterReceiver(timeReceiver) } }
    }

    LaunchedEffect(isConnected) {
        if (!isConnected) {
            ble.tryAutoConnectIfPermitted()
        } else {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                if (ble.connState.value == TinyKeyBleManager.ConnState.CONNECTED) {
                    ble.syncTime(silent = true)
                }
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            ble.startScanAndConnect()
        } else {
            Toast.makeText(context, "Bluetooth permission needed to connect TinyKey", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestConnect() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        permLauncher.launch(perms)
    }

    val navController = rememberNavController()
    val backStackEntryState = navController.currentBackStackEntryAsState()
    val currentRouteState = remember {
        derivedStateOf { backStackEntryState.value?.destination?.route ?: AppTab.HOME.route }
    }

    // Keep Drawing Board state alive in memory across Android NavHost transitions
    var drawPixels by remember { mutableStateOf(BooleanArray(OledBitmapEngine.W * OledBitmapEngine.H)) }
    val drawTextBoxes = remember { mutableStateListOf<OledTextBox>() }

    fun navigateTopTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val animatedBg by animateColorAsState(
        targetValue = theme.bg,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "scaffoldBg"
    )
    val animatedAccent by animateColorAsState(
        targetValue = theme.accent,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "scaffoldAccent"
    )

    fun tabOrder(route: String): Int = when {
        route == AppTab.HOME.route -> 0
        route == AppTab.FACES.route -> 1
        route == AppTab.DRAW.route -> 2
        route == MoreSubPage.HUB.route -> 3
        else -> 4
    }
    var lastBaseTabIndex by remember { mutableIntStateOf(0) }
    var tabSlideDir by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        snapshotFlow { currentRouteState.value }.collect { route ->
            val idx = tabOrder(route)
            if (idx != lastBaseTabIndex) {
                tabSlideDir = if (idx > lastBaseTabIndex) 1 else -1
                lastBaseTabIndex = idx
            }
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = animatedAccent,
            background = animatedBg,
            surface = theme.card
        )
    ) {
        Scaffold(
            containerColor = animatedBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                val activeRoute = currentRouteState.value
                NavigationBar(containerColor = Color(0xFF0E0E10)) {
                    AppTab.entries.forEach { tab ->
                        val selected = if (tab == AppTab.MORE) {
                            activeRoute.startsWith(AppTab.MORE.route)
                        } else {
                            activeRoute == tab.route
                        }
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
                            label = "navIcon_${tab.route}"
                        )
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (tab == AppTab.MORE && activeRoute.startsWith("utilities/")) {
                                    navController.popBackStack(AppTab.MORE.route, inclusive = false)
                                } else {
                                    navigateTopTab(tab.route)
                                }
                            },
                            icon = {
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                    contentAlignment = Alignment.Center
                                ) {
                                    when (tab) {
                                        AppTab.HOME -> Icon(
                                            painter = painterResource(id = R.drawable.ic_tinykey_nav),
                                            contentDescription = tab.label
                                        )
                                        AppTab.FACES -> Icon(Icons.Default.Style, contentDescription = tab.label)
                                        AppTab.DRAW -> Icon(Icons.Default.Brush, contentDescription = tab.label)
                                        AppTab.MORE -> Icon(Icons.Default.Tune, contentDescription = tab.label)
                                    }
                                }
                            },
                            label = { Text(tab.label, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = animatedAccent,
                                selectedTextColor = animatedAccent,
                                unselectedIconColor = Color(0xFF8E8E93),
                                unselectedTextColor = Color(0xFF8E8E93),
                                indicatorColor = animatedAccent.copy(alpha = 0.14f)
                            )
                        )
                    }
                }
            }
        ) { innerPad ->
            // Stagger page preloading one-by-one after launch frame so UI stays responsive on low-end CPUs
            val preloadOrder = remember {
                listOf(
                    AppTab.FACES.route,
                    AppTab.DRAW.route,
                    MoreSubPage.HUB.route,
                    MoreSubPage.GAMES.route,
                    MoreSubPage.REMINDERS.route,
                    MoreSubPage.THEMES.route,
                    MoreSubPage.BLUETOOTH.route,
                    MoreSubPage.FIND_KEY.route,
                    MoreSubPage.NOTIFICATIONS.route
                )
            }
            var preloadedStage by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(450)
                for (i in 1..preloadOrder.size) {
                    preloadedStage = i
                    kotlinx.coroutines.delay(180)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPad)
                    .background(animatedBg)
            ) {
                // Opaque touch-shield between hidden preloaded slots (z=0) and active visible slot (z=2)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .background(animatedBg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                )

                @Composable
                fun PreloadedTabSlot(
                    tabRoute: String,
                    allowPreload: Boolean,
                    content: @Composable (() -> Boolean) -> Unit
                ) {
                    val active by remember(tabRoute) {
                        derivedStateOf { currentRouteState.value == tabRoute }
                    }
                    val activeProvider = remember(tabRoute) { { currentRouteState.value == tabRoute } }
                    val progressState = animateFloatAsState(
                        targetValue = if (active) 1f else 0f,
                        animationSpec = tween(110, easing = FastOutSlowInEasing),
                        label = "tabProg_$tabRoute"
                    )
                    if (active || allowPreload) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(if (active) 2f else 0f)
                                .graphicsLayer {
                                    val p = progressState.value
                                    alpha = if (active) p else 0f
                                    translationX = if (active && p < 0.999f) (1f - p) * 16f * tabSlideDir else 0f
                                }
                        ) {
                            content(activeProvider)
                        }
                    }
                }

                PreloadedTabSlot(AppTab.HOME.route, allowPreload = true) { _ ->
                    MyTinyKeyScreen(
                        theme = theme,
                        connState = connState,
                        statusLog = statusLog,
                        bonded = bonded,
                        isRinging = isRinging,
                        activeFace = activeFace,
                        activeAnim = activeAnim,
                        use24h = use24h,
                        enabledGamesCount = Integer.bitCount(gamesMask and ALL_GAMES_MASK),
                        customBytes = customBytes,
                        savedFaces = savedFaces,
                        minuteBucketFlow = app.minuteBucket,
                        preloadedFaces = app.preloadedFacePreviews,
                        onConnectClick = { if (isConnected) ble.disconnect() else requestConnect() },
                        onStopRinging = { phoneFinder.stopRinging() },
                        onSyncTime = {
                            if (isConnected) {
                                ble.syncTime()
                                Toast.makeText(context, "Time synced to TinyKey", Toast.LENGTH_SHORT).show()
                            } else {
                                requestConnect()
                            }
                        },
                        onSelectSavedFace = { item ->
                            activeFace = item.faceStyle
                            activeAnim = item.animStyle
                            if (item.customBytes != null) customBytes = item.customBytes
                            persistPrefs()
                            if (isConnected) {
                                item.customBytes?.let { ble.sendCustomImage128x64(it) }
                                ble.syncFaceConfig(activeFace, activeAnim, use24h, gamesMask)
                                Toast.makeText(context, "Applied ${item.name} to TinyKey", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Previewing ${item.name} (Connect BT to send)", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDeleteSavedFace = { idx ->
                            if (idx in savedFaces.indices && savedFaces[idx].customBytes != null) {
                                val removed = savedFaces.removeAt(idx)
                                if (removed.customBytes != null && customBytes != null && removed.customBytes.contentEquals(customBytes)) {
                                    customBytes = savedFaces.lastOrNull { it.customBytes != null }?.customBytes
                                    if (customBytes == null && (activeFace == WatchFaceStyle.CUSTOM_IMG || activeFace == WatchFaceStyle.CUSTOM_CLOCK)) {
                                        activeFace = WatchFaceStyle.DIGITAL
                                    }
                                }
                                persistPrefs()
                                Toast.makeText(context, "Deleted '${removed.name}'", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onNavigateTab = { navigateTopTab(it.route) },
                        onNavigateMore = { sub -> navController.navigate(sub.route) }
                    )
                }

                PreloadedTabSlot(AppTab.FACES.route, allowPreload = preloadedStage >= 1) { isActiveFn ->
                    FaceMakerScreen(
                        theme = theme,
                        activeFace = activeFace,
                        activeAnim = activeAnim,
                        use24h = use24h,
                        customBytes = customBytes,
                        tickMsFlow = app.tickMs,
                        minuteBucketFlow = app.minuteBucket,
                        isActiveProvider = isActiveFn,
                        isConnected = isConnected,
                        onFaceChange = { f ->
                            activeFace = f
                            persistPrefs()
                            if (isConnected) {
                                // Do not auto-apply an unapplied newly imported custom photo; wait for Apply to TinyKey
                                val customPendingUpload = (f == WatchFaceStyle.CUSTOM_IMG || f == WatchFaceStyle.CUSTOM_CLOCK) &&
                                    customBytes != null && !customBytes.contentEquals(lastUploadedImgBytes)
                                if (!customPendingUpload) {
                                    ble.syncFaceConfig(f, activeAnim, use24h, gamesMask)
                                }
                            }
                        },
                        onAnimChange = { an ->
                            activeAnim = an
                            persistPrefs()
                            if (isConnected) ble.syncFaceConfig(activeFace, an, use24h, gamesMask)
                        },
                        onUse24hChange = { u24 ->
                            use24h = u24
                            persistPrefs()
                            if (isConnected) ble.syncFaceConfig(activeFace, activeAnim, u24, gamesMask)
                        },
                        onCustomBytesChange = { bytes ->
                            // Preview imported/dithered/inverted photo locally; send only when Apply to TinyKey is clicked
                            customBytes = bytes
                            persistPrefs()
                        },
                        onSaveToFaces = { name, f, a, bytes ->
                            savedFaces.add(SavedFaceItem(name, f, a, bytes))
                            persistPrefs()
                            Toast.makeText(context, "Saved '$name' to My Faces", Toast.LENGTH_SHORT).show()
                        },
                        onApplyToTinyKey = {
                            if (!isConnected) {
                                requestConnect()
                            } else {
                                ble.syncTime()
                                if (activeFace == WatchFaceStyle.CUSTOM_IMG || activeFace == WatchFaceStyle.CUSTOM_CLOCK) {
                                    customBytes?.let {
                                        ble.sendCustomImage128x64(it)
                                        lastUploadedImgBytes = it
                                    }
                                }
                                ble.syncFaceConfig(activeFace, activeAnim, use24h, gamesMask)
                                Toast.makeText(context, "Sent Watch Face to TinyKey!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }

                PreloadedTabSlot(AppTab.DRAW.route, allowPreload = preloadedStage >= 2) { isActiveFn ->
                    DrawingBoardScreen(
                        theme = theme,
                        animStyle = activeAnim,
                        use24h = use24h,
                        tickMsFlow = app.tickMs,
                        isConnected = isConnected,
                        pixels = drawPixels,
                        onPixelsChange = { drawPixels = it },
                        textBoxes = drawTextBoxes,
                        onAnimChange = { an ->
                            activeAnim = an
                            persistPrefs()
                            if (isConnected) ble.syncFaceConfig(activeFace, an, use24h, gamesMask)
                        },
                        onSaveFace = { name, bytes1024, withClock ->
                            val style = if (withClock) WatchFaceStyle.CUSTOM_CLOCK else WatchFaceStyle.CUSTOM_IMG
                            customBytes = bytes1024
                            activeFace = style
                            savedFaces.add(SavedFaceItem(name, style, activeAnim, bytes1024))
                            persistPrefs()
                            Toast.makeText(context, "Saved '$name'", Toast.LENGTH_SHORT).show()
                        },
                        onApplyToTinyKey = { bytes1024, withClock ->
                            val style = if (withClock) WatchFaceStyle.CUSTOM_CLOCK else WatchFaceStyle.CUSTOM_IMG
                            customBytes = bytes1024
                            activeFace = style
                            persistPrefs()
                            if (!isConnected) {
                                requestConnect()
                            } else {
                                ble.syncTime()
                                ble.sendCustomImage128x64(bytes1024)
                                ble.syncFaceConfig(style, activeAnim, use24h, gamesMask)
                                Toast.makeText(context, "Sent Custom Drawing to TinyKey!", Toast.LENGTH_SHORT).show()
                            }
                        },
                        isActiveProvider = isActiveFn
                    )
                }

                MoreSubPage.entries.forEach { subPage ->
                    val stageIdx = preloadOrder.indexOf(subPage.route) + 1
                    val allowPre = stageIdx > 0 && preloadedStage >= stageIdx
                    PreloadedTabSlot(subPage.route, allowPreload = allowPre) { isActiveFn ->
                        MoreHubScreen(
                            app = app,
                            ble = ble,
                            theme = theme,
                            page = subPage,
                            isActiveProvider = isActiveFn,
                            onNavigatePage = { next -> navController.navigate(next.route) },
                            onBackPress = { navController.popBackStack() },
                            reminders = reminders,
                            recentNotifs = recentNotifs,
                            use24h = use24h,
                            gamesMask = gamesMask,
                            isConnected = isConnected,
                            bonded = bonded,
                            isRinging = isRinging,
                            isKeyRinging = isKeyRinging,
                            statusLog = statusLog,
                            onRemindersMutated = {
                                persistPrefs()
                                if (isConnected) ble.syncReminders(reminders)
                            },
                            onThemeChange = {
                                theme = it
                                persistPrefs()
                            },
                            onGamesMaskChange = { newMask ->
                                gamesMask = newMask and ALL_GAMES_MASK
                                persistPrefs()
                                if (isConnected) ble.syncGamesMask(gamesMask)
                            },
                            onConnectClick = { if (isConnected) ble.disconnect() else requestConnect() },
                            onStopRinging = { phoneFinder.stopRinging() },
                            onToggleFindKey = { ring ->
                                if (!isConnected) {
                                    Toast.makeText(context, "Connect to TinyKey first", Toast.LENGTH_SHORT).show()
                                    requestConnect()
                                } else {
                                    ble.sendFindKeyCommand(ring)
                                }
                            }
                        )
                    }
                }

                // Android Navigation manages back stack and route state with zero recreation overhead
                NavHost(
                    navController = navController,
                    startDestination = AppTab.HOME.route,
                    modifier = Modifier.size(0.dp)
                ) {
                    composable(AppTab.HOME.route) {}
                    composable(AppTab.FACES.route) {}
                    composable(AppTab.DRAW.route) {}
                    MoreSubPage.entries.forEach { subPage ->
                        composable(subPage.route) {}
                    }
                }
            }
        }
    }
}

@Composable
private fun MyTinyKeyScreen(
    theme: AppThemePalette,
    connState: TinyKeyBleManager.ConnState,
    statusLog: String,
    bonded: Boolean,
    isRinging: Boolean,
    activeFace: WatchFaceStyle,
    activeAnim: HomeAnimStyle,
    use24h: Boolean,
    enabledGamesCount: Int,
    customBytes: ByteArray?,
    savedFaces: List<SavedFaceItem>,
    minuteBucketFlow: StateFlow<Long>,
    preloadedFaces: Map<WatchFaceStyle, Bitmap>,
    onConnectClick: () -> Unit,
    onStopRinging: () -> Unit,
    onSyncTime: () -> Unit,
    onSelectSavedFace: (SavedFaceItem) -> Unit,
    onDeleteSavedFace: (Int) -> Unit,
    onNavigateTab: (AppTab) -> Unit,
    onNavigateMore: (MoreSubPage) -> Unit
) {
    val isConnected = connState == TinyKeyBleManager.ConnState.CONNECTED
    var editingFaces by remember { mutableStateOf(false) }
    BackHandler(enabled = editingFaces) { editingFaces = false }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Watch-style Header with White TinyKey Hero Render
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("My TinyKey", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val pillColor by animateColorAsState(
                        targetValue = when (connState) {
                            TinyKeyBleManager.ConnState.CONNECTED -> Color(0xFF1E3A24)
                            TinyKeyBleManager.ConnState.SCANNING,
                            TinyKeyBleManager.ConnState.CONNECTING -> Color(0xFF3A2D12)
                            else -> Color(0xFF2C2C2E)
                        },
                        animationSpec = tween(160),
                        label = "blePillBg"
                    )
                    val dotColor by animateColorAsState(
                        targetValue = when (connState) {
                            TinyKeyBleManager.ConnState.CONNECTED -> Color(0xFF30D158)
                            TinyKeyBleManager.ConnState.SCANNING,
                            TinyKeyBleManager.ConnState.CONNECTING -> Color(0xFFFF9F0A)
                            else -> Color(0xFF8E8E93)
                        },
                        animationSpec = tween(160),
                        label = "bleDotColor"
                    )
                    Surface(
                        color = pillColor,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.clickable(onClick = onConnectClick)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Spacer(Modifier.width(6.dp))
                            AnimatedContent(
                                targetState = when (connState) {
                                    TinyKeyBleManager.ConnState.CONNECTED -> "Connected"
                                    TinyKeyBleManager.ConnState.SCANNING -> "Scanning..."
                                    TinyKeyBleManager.ConnState.CONNECTING -> "Connecting..."
                                    else -> "Tap to Connect"
                                },
                                transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(100)) },
                                label = "bleLabelAnim"
                            ) { labelText ->
                                Text(
                                    labelText,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(statusLog, color = Color(0xFF8E8E93), fontSize = 11.sp)
            }

            Image(
                painter = painterResource(id = R.drawable.tinykey_logo),
                contentDescription = "TinyKey Logo",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(86.dp)
            )
        }

        // Quick Sync Bar
        AnimatedVisibility(
            visible = isRinging,
            enter = fadeIn(tween(200)) + expandVertically(tween(220)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(180))
        ) {
            Button(
                onClick = onStopRinging,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF3B30), contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Find My Phone Ringing - Tap to Stop", fontWeight = FontWeight.Bold)
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onSyncTime,
                colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isConnected) "Sync Clock Now" else "Connect & Sync", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = { onNavigateTab(AppTab.FACES) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(0.9f)
            ) {
                Text("Preview Face", color = Color.White, fontSize = 13.sp)
            }
        }

        // My Faces Horizontal Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("My Faces", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (editingFaces) "Done" else "Edit",
                color = theme.accent,
                fontSize = 14.sp,
                fontWeight = if (editingFaces) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clickable { editingFaces = !editingFaces }
            )
        }

        val minuteBucket by minuteBucketFlow.collectAsState()
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            savedFaces.forEachIndexed { idx, item ->
                val isSel = item.faceStyle == activeFace &&
                    (item.customBytes == null || item.customBytes.contentEquals(customBytes))
                val thumbBmp = remember(item, minuteBucket, use24h) {
                    if (minuteBucket == 0L && item.customBytes == null && item.animStyle == HomeAnimStyle.NONE && !use24h) {
                        preloadedFaces[item.faceStyle] ?: OledBitmapEngine.renderWatchFacePreview(item.faceStyle, item.animStyle, use24h, item.customBytes)
                    } else {
                        OledBitmapEngine.renderWatchFacePreview(item.faceStyle, item.animStyle, use24h, item.customBytes, System.currentTimeMillis())
                    }
                }
                val faceInteraction = remember { MutableInteractionSource() }
                val facePressed by faceInteraction.collectIsPressedAsState()
                val faceScale by animateFloatAsState(
                    targetValue = if (facePressed) 0.97f else 1f,
                    animationSpec = tween(durationMillis = 80, easing = FastOutSlowInEasing),
                    label = "faceCardScale_$idx"
                )
                val borderCol by animateColorAsState(
                    targetValue = if (isSel) theme.accent else Color(0xFF2C2C2E),
                    animationSpec = tween(140),
                    label = "faceCardBorder_$idx"
                )
                Box(
                    modifier = Modifier
                        .width(108.dp)
                        .graphicsLayer {
                            scaleX = faceScale
                            scaleY = faceScale
                        }
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(theme.card)
                            .border(if (isSel) 2.dp else 1.dp, borderCol, RoundedCornerShape(14.dp))
                            .clickable(
                                interactionSource = faceInteraction,
                                indication = androidx.compose.foundation.LocalIndication.current
                            ) {
                                if (!editingFaces) onSelectSavedFace(item)
                            }
                            .padding(8.dp)
                    ) {
                        Image(
                            bitmap = thumbBmp.asImageBitmap(),
                            contentDescription = item.name,
                            filterQuality = FilterQuality.None,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxWidth().aspectRatio(2f).clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(item.name, color = Color.White, fontSize = 12.sp, maxLines = 1)
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = editingFaces && item.customBytes != null,
                        enter = fadeIn(tween(180)) + scaleIn(tween(180)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFF3B30))
                                .clickable { onDeleteSavedFace(idx) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Delete Face", tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }

        // Grouped Menu Rows
        SectionCard(theme.card) {
            SettingsListRow(
                icon = Icons.Default.Brush,
                iconBg = Color(0xFFFF9F0A),
                title = "Drawing Board",
                subtitle = "Create 128x64 pixel art & text",
                onClick = { onNavigateTab(AppTab.DRAW) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            SettingsListRow(
                icon = Icons.Default.Style,
                iconBg = Color(0xFFBF5AF2),
                title = "Face Maker & Custom Photo",
                subtitle = "Preview on White TinyKey before send",
                trailing = activeFace.label,
                onClick = { onNavigateTab(AppTab.FACES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            SettingsListRow(
                icon = Icons.Default.Alarm,
                iconBg = Color(0xFFFF3B30),
                title = "Reminders",
                subtitle = "Synced with TinyKey Reminders menu",
                onClick = { onNavigateMore(MoreSubPage.REMINDERS) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            SettingsListRow(
                icon = Icons.Default.Notifications,
                iconBg = Color(0xFF30D158),
                title = "App Notifications",
                subtitle = "Forward selected phone apps to TinyKey",
                onClick = { onNavigateMore(MoreSubPage.NOTIFICATIONS) }
            )
        }

        SectionCard(theme.card) {
            SettingsListRow(
                icon = Icons.Default.Palette,
                iconBg = Color(0xFF0A84FF),
                title = "App Themes",
                trailing = theme.title,
                onClick = { onNavigateMore(MoreSubPage.THEMES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            SettingsListRow(
                icon = Icons.Default.SportsEsports,
                iconBg = Color(0xFF30D158),
                title = "Games",
                subtitle = "$enabledGamesCount/24 enabled via BLE",
                onClick = { onNavigateMore(MoreSubPage.GAMES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            SettingsListRow(
                icon = Icons.Default.Bluetooth,
                iconBg = Color(0xFF5E5CE6),
                title = "Bluetooth, Music & Camera",
                subtitle = if (bonded) "Bonded HID active even if app closed" else "Pair for app-closed Music & Shutter",
                onClick = { onNavigateMore(MoreSubPage.BLUETOOTH) }
            )
        }
    }
}

@Composable
private fun FaceMakerScreen(
    theme: AppThemePalette,
    activeFace: WatchFaceStyle,
    activeAnim: HomeAnimStyle,
    use24h: Boolean,
    customBytes: ByteArray?,
    tickMsFlow: StateFlow<Long>,
    minuteBucketFlow: StateFlow<Long>,
    isActiveProvider: () -> Boolean,
    isConnected: Boolean,
    onFaceChange: (WatchFaceStyle) -> Unit,
    onAnimChange: (HomeAnimStyle) -> Unit,
    onUse24hChange: (Boolean) -> Unit,
    onCustomBytesChange: (ByteArray) -> Unit,
    onSaveToFaces: (String, WatchFaceStyle, HomeAnimStyle, ByteArray?) -> Unit,
    onApplyToTinyKey: () -> Unit
) {
    val context = LocalContext.current
    var sourcePhoto by remember { mutableStateOf<Bitmap?>(null) }
    var pendingCropPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var cropL by remember { mutableFloatStateOf(0f) }
    var cropT by remember { mutableFloatStateOf(0f) }
    var cropR by remember { mutableFloatStateOf(1f) }
    var cropB by remember { mutableFloatStateOf(1f) }
    var hasCustomCrop by remember { mutableStateOf(false) }
    var dither by remember { mutableStateOf(true) }
    var invert by remember { mutableStateOf(false) }

    fun recomputePhoto(
        bmp: Bitmap?,
        useDither: Boolean,
        useInvert: Boolean,
        explicitCrop: Boolean = hasCustomCrop,
        l: Float = cropL,
        t: Float = cropT,
        r: Float = cropR,
        b: Float = cropB
    ) {
        if (bmp == null) return
        val packed = OledBitmapEngine.bitmapToOled128x64(
            src = bmp,
            dither = useDither,
            invert = useInvert,
            cropL = l,
            cropT = t,
            cropR = r,
            cropB = b,
            useExplicitCrop = explicitCrop
        )
        onCustomBytesChange(packed)
        if (activeFace != WatchFaceStyle.CUSTOM_IMG && activeFace != WatchFaceStyle.CUSTOM_CLOCK) {
            onFaceChange(WatchFaceStyle.CUSTOM_CLOCK)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { dec, _, _ ->
                        dec.isMutableRequired = true
                    }
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
                }
                pendingCropPhoto = bmp
            }.onFailure {
                Toast.makeText(context, "Could not load image", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val liveTicksNeeded by remember(activeAnim, activeFace) {
        derivedStateOf { isActiveProvider() && (activeAnim != HomeAnimStyle.NONE || activeFace == WatchFaceStyle.SECONDS) }
    }
    val tickMs = if (liveTicksNeeded) tickMsFlow.collectAsState().value else System.currentTimeMillis()
    val minuteVal = if (!liveTicksNeeded) minuteBucketFlow.collectAsState().value else 0L
    val tickBucket = if (liveTicksNeeded) tickMs / 250L else minuteVal
    val livePreviewBmp = remember(activeFace, activeAnim, use24h, customBytes, tickBucket) {
        OledBitmapEngine.renderWatchFacePreview(activeFace, activeAnim, use24h, customBytes, tickMs)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Face Maker & Preview", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        Text("Preview how TinyKey will look on the 128x64 OLED before sending.", color = Color(0xFF8E8E93), fontSize = 12.sp, modifier = Modifier.fillMaxWidth())

        // Live White TinyKey Front Preview
        TinyKeyDevicePreview(oledBitmap = livePreviewBmp, sizeDp = 260.dp)

        // Clock Style Selector
        Text("Clock Style", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WatchFaceStyle.entries.forEach { st ->
                FilterChip(
                    selected = st == activeFace,
                    onClick = { onFaceChange(st) },
                    label = { Text(st.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = theme.accent,
                        selectedLabelColor = Color.Black,
                        containerColor = theme.card,
                        labelColor = Color.White
                    )
                )
            }
        }

        // Home Animations Selector
        Text("Home Animation", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HomeAnimStyle.entries.forEach { an ->
                FilterChip(
                    selected = an == activeAnim,
                    onClick = { onAnimChange(an) },
                    label = { Text(an.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = theme.accent,
                        selectedLabelColor = Color.Black,
                        containerColor = theme.card,
                        labelColor = Color.White
                    )
                )
            }
        }

        // Custom Photo Import (exact 128x64 fit) + Options
        SectionCard(theme.card) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("24-Hour Clock", color = Color.White, fontSize = 14.sp)
                Switch(
                    checked = use24h,
                    onCheckedChange = onUse24hChange,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = theme.accent)
                )
            }
            HorizontalDivider(color = Color(0xFF2C2C2E))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { picker.launch("image/*") }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Upload Custom Image (128x64 Fit)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Auto-crops 2:1 & previews live above", color = Color(0xFF8E8E93), fontSize = 11.sp)
                }
                Icon(Icons.Default.Upload, contentDescription = null, tint = theme.accent)
            }
            if (sourcePhoto != null) {
                HorizontalDivider(color = Color(0xFF2C2C2E))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = dither, onCheckedChange = { dither = it; recomputePhoto(sourcePhoto, it, invert) })
                        Text("Dither", color = Color.White, fontSize = 13.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = invert, onCheckedChange = { invert = it; recomputePhoto(sourcePhoto, dither, it) })
                        Text("Invert", color = Color.White, fontSize = 13.sp)
                    }
                    TextButton(onClick = { pendingCropPhoto = sourcePhoto }) {
                        Text("Crop Area", color = theme.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { onSaveToFaces("${activeFace.label}", activeFace, activeAnim, customBytes) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(0.8f).height(50.dp)
            ) { Text("Save Preset", color = Color.White) }

            Button(
                onClick = onApplyToTinyKey,
                colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1.2f).height(50.dp)
            ) {
                Text(if (isConnected) "Apply to TinyKey" else "Connect & Apply", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }

    pendingCropPhoto?.let { cropBmp ->
        ImageCropDialog(
            theme = theme,
            bitmap = cropBmp,
            onDismiss = { pendingCropPhoto = null },
            onConfirmCrop = { l, t, r, b ->
                sourcePhoto = cropBmp
                cropL = l; cropT = t; cropR = r; cropB = b
                hasCustomCrop = true
                recomputePhoto(cropBmp, dither, invert, true, l, t, r, b)
                pendingCropPhoto = null
            }
        )
    }
}

@Composable
private fun ImageCropDialog(
    theme: AppThemePalette,
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirmCrop: (Float, Float, Float, Float) -> Unit
) {
    val imgW = bitmap.width.toFloat().coerceAtLeast(1f)
    val imgH = bitmap.height.toFloat().coerceAtLeast(1f)
    val imgAspect = imgW / imgH

    var lockDisplayRatio by remember { mutableStateOf(true) }

    // Normalized crop box [0..1]
    fun initial2to1(): List<Float> {
        val wNorm: Float
        val hNorm: Float
        if (imgAspect > 2.0f) {
            hNorm = 0.85f
            wNorm = (hNorm * 2.0f / imgAspect).coerceAtMost(0.95f)
        } else {
            wNorm = 0.85f
            hNorm = (wNorm * imgAspect / 2.0f).coerceAtMost(0.95f)
        }
        val l = (1f - wNorm) / 2f
        val t = (1f - hNorm) / 2f
        return listOf(l, t, l + wNorm, t + hNorm)
    }

    val init = remember(bitmap) { initial2to1() }
    var left by remember(bitmap) { mutableFloatStateOf(init[0]) }
    var top by remember(bitmap) { mutableFloatStateOf(init[1]) }
    var right by remember(bitmap) { mutableFloatStateOf(init[2]) }
    var bottom by remember(bitmap) { mutableFloatStateOf(init[3]) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(color = Color(0xFF141416), shape = RoundedCornerShape(20.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Select Crop Area", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = lockDisplayRatio,
                        onClick = {
                            lockDisplayRatio = true
                            val targetH = ((right - left) * imgAspect / 2.0f).coerceIn(0.1f, 1f - top)
                            val targetW = (targetH * 2.0f / imgAspect).coerceIn(0.1f, 1f - left)
                            right = left + targetW
                            bottom = top + (targetW * imgAspect / 2.0f).coerceAtMost(1f - top)
                        },
                        label = { Text("Display 2:1 (128x64)", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = theme.accent,
                            selectedLabelColor = Color.Black,
                            containerColor = theme.card,
                            labelColor = Color.White
                        )
                    )
                    FilterChip(
                        selected = !lockDisplayRatio,
                        onClick = { lockDisplayRatio = false },
                        label = { Text("Custom Ratio", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = theme.accent,
                            selectedLabelColor = Color.Black,
                            containerColor = theme.card,
                            labelColor = Color.White
                        )
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(imgAspect.coerceIn(0.55f, 2.2f))
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black)
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Crop Preview",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    val curLock by rememberUpdatedState(lockDisplayRatio)
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(bitmap) {
                                var mode = 0 // 1=move, 2=resize
                                detectDragGestures(
                                    onDragStart = { start ->
                                        val nx = start.x / size.width
                                        val ny = start.y / size.height
                                        mode = if (kotlin.math.abs(nx - right) < 0.12f && kotlin.math.abs(ny - bottom) < 0.12f) {
                                            2
                                        } else if (nx in left..right && ny in top..bottom) {
                                            1
                                        } else 0
                                    },
                                    onDrag = { change, drag ->
                                        change.consume()
                                        val dx = drag.x / size.width
                                        val dy = drag.y / size.height
                                        if (mode == 1) {
                                            val w = right - left
                                            val h = bottom - top
                                            val nl = (left + dx).coerceIn(0f, 1f - w)
                                            val nt = (top + dy).coerceIn(0f, 1f - h)
                                            left = nl; top = nt; right = nl + w; bottom = nt + h
                                        } else if (mode == 2) {
                                            if (curLock) {
                                                var nw = (right - left + dx).coerceIn(0.15f, 1f - left)
                                                var nh = nw * imgAspect / 2.0f
                                                if (top + nh > 1f) {
                                                    nh = 1f - top
                                                    nw = nh * 2.0f / imgAspect
                                                }
                                                right = left + nw
                                                bottom = top + nh
                                            } else {
                                                right = (right + dx).coerceIn(left + 0.1f, 1f)
                                                bottom = (bottom + dy).coerceIn(top + 0.1f, 1f)
                                            }
                                        }
                                    }
                                )
                            }
                    ) {
                        val lPx = left * size.width
                        val tPx = top * size.height
                        val rPx = right * size.width
                        val bPx = bottom * size.height
                        // Dim outside crop area
                        val dim = Color(0x88000000)
                        drawRect(dim, Offset(0f, 0f), Size(size.width, tPx))
                        drawRect(dim, Offset(0f, bPx), Size(size.width, size.height - bPx))
                        drawRect(dim, Offset(0f, tPx), Size(lPx, bPx - tPx))
                        drawRect(dim, Offset(rPx, tPx), Size(size.width - rPx, bPx - tPx))
                        // Crop frame & corner resize handle
                        drawRect(theme.accent, Offset(lPx, tPx), Size(rPx - lPx, bPx - tPx), style = Stroke(width = 3f))
                        drawCircle(theme.accent, radius = 14f, center = Offset(rPx, bPx))
                    }
                }
                Text("Drag box to move  |  Drag corner dot to resize", color = Color(0xFF8E8E93), fontSize = 11.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("Cancel", color = Color.White)
                    }
                    Button(
                        onClick = { onConfirmCrop(left, top, right, bottom) },
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Import Crop", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreHubScreen(
    app: TinyKeyApplication,
    ble: TinyKeyBleManager,
    theme: AppThemePalette,
    page: MoreSubPage,
    isActiveProvider: () -> Boolean,
    onNavigatePage: (MoreSubPage) -> Unit,
    onBackPress: () -> Unit,
    reminders: MutableList<ReminderItem>,
    recentNotifs: List<NotifEntry>,
    use24h: Boolean,
    gamesMask: Int,
    isConnected: Boolean,
    bonded: Boolean,
    isRinging: Boolean,
    isKeyRinging: Boolean,
    statusLog: String,
    onRemindersMutated: () -> Unit,
    onThemeChange: (AppThemePalette) -> Unit,
    onGamesMaskChange: (Int) -> Unit,
    onConnectClick: () -> Unit,
    onStopRinging: () -> Unit,
    onToggleFindKey: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val useLazyList = page == MoreSubPage.GAMES || page == MoreSubPage.NOTIFICATIONS
    Column(
        modifier = if (useLazyList) {
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)
        } else {
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        },
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (page != MoreSubPage.HUB) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable(onClick = onBackPress)
            ) {
                Icon(Icons.Default.ArrowBackIosNew, contentDescription = "Back", tint = theme.accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Utilities", color = theme.accent, fontSize = 15.sp)
            }
        }

        when (page) {
            MoreSubPage.HUB -> {
                Text("Utilities & Add-ons", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                SectionCard(theme.card) {
                    SettingsListRow(
                        icon = Icons.Default.Explore,
                        iconBg = if (isKeyRinging) Color(0xFFFF3B30) else Color(0xFFFF9F0A),
                        title = "Find My Key",
                        subtitle = if (isKeyRinging) "Ringing TinyKey • Tap to locate" else "Direction Arrow & Ring TinyKey",
                        trailing = if (isKeyRinging) "ON" else null,
                        onClick = { onNavigatePage(MoreSubPage.FIND_KEY) }
                    )
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    SettingsListRow(Icons.Default.Alarm, Color(0xFFFF3B30), "Reminders", "${reminders.size} items synced", onClick = { onNavigatePage(MoreSubPage.REMINDERS) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    SettingsListRow(Icons.Default.Notifications, Color(0xFF30D158), "App Notifications", "${recentNotifs.size} active forwarded", onClick = { onNavigatePage(MoreSubPage.NOTIFICATIONS) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    SettingsListRow(Icons.Default.Palette, Color(0xFF0A84FF), "App Themes", theme.title, onClick = { onNavigatePage(MoreSubPage.THEMES) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    SettingsListRow(Icons.Default.SportsEsports, Color(0xFFFF9F0A), "Games", "${Integer.bitCount(gamesMask and ALL_GAMES_MASK)}/24 enabled", onClick = { onNavigatePage(MoreSubPage.GAMES) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    SettingsListRow(Icons.Default.Bluetooth, Color(0xFF5E5CE6), "Bluetooth, Music & Finder", if (isConnected) "Connected" else "Tap to setup", onClick = { onNavigatePage(MoreSubPage.BLUETOOTH) })
                }
            }

            MoreSubPage.FIND_KEY -> {
                FindMyKeyRadarPage(
                    ble = ble,
                    theme = theme,
                    isActiveProvider = isActiveProvider,
                    isConnected = isConnected,
                    isKeyRinging = isKeyRinging,
                    onConnectClick = onConnectClick,
                    onToggleFindKey = onToggleFindKey
                )
            }

            MoreSubPage.REMINDERS -> {
                var newText by remember { mutableStateOf("") }
                var newTime by remember { mutableStateOf("18:00") }
                var showDialPicker by remember { mutableStateOf(false) }

                Text("Reminders", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Tap time to pick from clock dial. Press Right on TinyKey for full text.", color = Color(0xFF8E8E93), fontSize = 12.sp)

                SectionCard(theme.card) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = Color(0xFF262629),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .height(56.dp)
                                    .clickable { showDialPicker = true }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Default.Schedule, contentDescription = "Pick Time", tint = theme.accent, modifier = Modifier.size(18.dp))
                                    Text(newTime, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            OutlinedTextField(
                                value = newText,
                                onValueChange = { newText = it.take(80) },
                                label = { Text("Reminder (max 80 chars)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(
                            onClick = {
                                if (newText.isNotBlank() && reminders.size < 10) {
                                    reminders.add(ReminderItem(System.currentTimeMillis(), newTime.ifBlank { "12:00" }, newText.trim(), false))
                                    newText = ""
                                    onRemindersMutated()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Add & Sync Reminder", fontWeight = FontWeight.Bold) }
                    }
                }

                if (showDialPicker) {
                    ReminderTimeDialDialog(
                        initialHHMM = newTime,
                        is24Hour = use24h,
                        accentColor = theme.accent,
                        onDismiss = { showDialPicker = false },
                        onConfirm = { picked ->
                            newTime = picked
                            showDialPicker = false
                        }
                    )
                }

                SectionCard(theme.card) {
                    if (reminders.isEmpty()) {
                        Text("No reminders yet.", color = Color(0xFF8E8E93), modifier = Modifier.padding(16.dp))
                    } else {
                        reminders.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = item.done,
                                    onCheckedChange = {
                                        reminders[idx] = item.copy(done = it)
                                        onRemindersMutated()
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.text, color = Color.White, fontSize = 14.sp)
                                    Text(item.timeStr, color = Color(0xFF8E8E93), fontSize = 11.sp)
                                }
                                IconButton(onClick = {
                                    reminders.removeAt(idx)
                                    onRemindersMutated()
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFFF453A))
                                }
                            }
                            if (idx < reminders.lastIndex) HorizontalDivider(color = Color(0xFF2C2C2E))
                        }
                    }
                }
            }

            MoreSubPage.NOTIFICATIONS -> {
                var selectedPkgs by remember { mutableStateOf(app.getSelectedNotifPackages()) }
                var searchQuery by remember { mutableStateOf("") }
                var notifAccessOn by remember { mutableStateOf(TinyKeyNotificationListener.isPermissionGranted(context)) }
                val installedApps by app.installedApps.collectAsState()
                val visibleApps = remember(installedApps, selectedPkgs, searchQuery) {
                    installedApps
                        .filter { (pkg, lbl) ->
                            searchQuery.isBlank() || lbl.contains(searchQuery, ignoreCase = true) || pkg.contains(searchQuery, ignoreCase = true)
                        }
                        .sortedWith(compareByDescending<Pair<String, String>> { it.first in selectedPkgs }.thenBy { it.second.lowercase() })
                        .take(35)
                }

                Text("App Notifications", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Selected app notifications appear in TinyKey's NOTIFS menu (Right: Full popup, Left: Back, A: Clear).", color = Color(0xFF8E8E93), fontSize = 12.sp)

                SectionCard(theme.card) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (notifAccessOn) "Notification Access: Enabled" else "Notification Access: Disabled",
                            color = if (notifAccessOn) Color(0xFF30D158) else Color(0xFFFF9F0A),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                                modifier = Modifier.weight(1f)
                            ) { Text(if (notifAccessOn) "Permission Settings" else "Enable Access", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            OutlinedButton(
                                onClick = {
                                    notifAccessOn = TinyKeyNotificationListener.isPermissionGranted(context)
                                    TinyKeyNotificationListener.syncActiveSelected(context)
                                    Toast.makeText(context, "Synced notifications", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(0.8f)
                            ) { Text("Refresh & Sync", color = Color.White, fontSize = 12.sp) }
                        }
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Search installed apps (${selectedPkgs.size} selected)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(theme.card)
                ) {
                    itemsIndexed(visibleApps, key = { _, it -> it.first }) { idx, (pkg, label) ->
                        val checked = pkg in selectedPkgs
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = selectedPkgs.toMutableSet()
                                    if (checked) next.remove(pkg) else next.add(pkg)
                                    selectedPkgs = next
                                    app.setSelectedNotifPackages(next)
                                    TinyKeyNotificationListener.syncActiveSelected(context)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { on ->
                                    val next = selectedPkgs.toMutableSet()
                                    if (on) next.add(pkg) else next.remove(pkg)
                                    selectedPkgs = next
                                    app.setSelectedNotifPackages(next)
                                    TinyKeyNotificationListener.syncActiveSelected(context)
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(label, color = Color.White, fontSize = 14.sp, maxLines = 1)
                                Text(pkg, color = Color(0xFF8E8E93), fontSize = 10.sp, maxLines = 1)
                            }
                        }
                        if (idx < visibleApps.lastIndex) HorizontalDivider(color = Color(0xFF2C2C2E))
                    }
                }
            }

            MoreSubPage.THEMES -> {
                Text("App Themes", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                SectionCard(theme.card) {
                    AppThemePalette.entries.forEachIndexed { idx, pal ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onThemeChange(pal) }
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(26.dp).clip(CircleShape).background(pal.accent))
                            Spacer(Modifier.width(12.dp))
                            Text(pal.title, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            if (pal == theme) Icon(Icons.Default.Check, contentDescription = null, tint = pal.accent)
                        }
                        if (idx < AppThemePalette.entries.lastIndex) HorizontalDivider(color = Color(0xFF2C2C2E))
                    }
                }
            }

            MoreSubPage.GAMES -> {
                val enabledCount = Integer.bitCount(gamesMask and ALL_GAMES_MASK)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Games", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    TextButton(
                        onClick = {
                            val next = if (enabledCount == ALL_GAMES.size) 0 else ALL_GAMES_MASK
                            onGamesMaskChange(next)
                        }
                    ) {
                        Text(
                            if (enabledCount == ALL_GAMES.size) "Disable All" else "Enable All",
                            color = theme.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Text(
                    "$enabledCount/24 enabled • Choose which games appear on TinyKey.",
                    color = Color(0xFF8E8E93),
                    fontSize = 12.sp
                )
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(theme.card)
                ) {
                    itemsIndexed(ALL_GAMES, key = { _, g -> g.bitIndex }) { idx, g ->
                        val enabled = (gamesMask and (1 shl g.bitIndex)) != 0
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(g.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text("${g.description} • ${g.controls}", color = Color(0xFF8E8E93), fontSize = 11.sp)
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { on ->
                                    val next = if (on) (gamesMask or (1 shl g.bitIndex)) else (gamesMask and (1 shl g.bitIndex).inv())
                                    onGamesMaskChange(next and ALL_GAMES_MASK)
                                },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = theme.accent)
                            )
                        }
                        if (idx < ALL_GAMES.lastIndex) HorizontalDivider(color = Color(0xFF2C2C2E))
                    }
                }
            }

            MoreSubPage.BLUETOOTH -> {
                Text("Bluetooth & Controls", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                SectionCard(theme.card) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Device: TinyKey", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("Status: $statusLog", color = Color(0xFF8E8E93), fontSize = 13.sp)
                        Text(
                            if (bonded) "System HID Input Bonded: Music Control & Camera Shutter work even when this app is closed."
                            else "Tip: Turn Bluetooth ON in TinyKey menu, then tap Connect below to pair & enable HID Input.",
                            color = theme.accent,
                            fontSize = 12.sp
                        )
                        Button(
                            onClick = onConnectClick,
                            colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isConnected) "Disconnect" else "Scan & Pair TinyKey", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                SectionCard(theme.card) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Works Even When App Is Closed", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("• Music Control: Up/Dn = Volume, L/R = Track, A = Play/Pause", color = Color(0xFFD1D1D6), fontSize = 13.sp)
                        Text("• Camera Shutter: Open phone Camera app, press A on TinyKey to snap!", color = Color(0xFFD1D1D6), fontSize = 13.sp)
                        Text("• Find My Phone: Open FIND PHONE on TinyKey & press A to ring phone!", color = Color(0xFFD1D1D6), fontSize = 13.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Find My Key & Ring TinyKey", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            TextButton(onClick = { onNavigatePage(MoreSubPage.FIND_KEY) }) {
                                Text("Open Finder", color = theme.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (isRinging) {
                            Button(
                                onClick = onStopRinging,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF3B30), contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Stop Phone Ring", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderTimeDialDialog(
    initialHHMM: String,
    is24Hour: Boolean,
    accentColor: Color,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val parts = initialHHMM.split(":")
    val initH = parts.getOrNull(0)?.trim()?.toIntOrNull()?.coerceIn(0, 23) ?: 18
    val initM = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceIn(0, 59) ?: 0
    val pickerState = rememberTimePickerState(
        initialHour = initH,
        initialMinute = initM,
        is24Hour = is24Hour
    )
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Color(0xFF1C1C1E),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Select Reminder Time",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth()
                )
                TimePicker(
                    state = pickerState,
                    colors = TimePickerDefaults.colors(
                        clockDialColor = Color(0xFF2C2C2E),
                        clockDialSelectedContentColor = Color.Black,
                        clockDialUnselectedContentColor = Color.White,
                        selectorColor = accentColor,
                        containerColor = Color(0xFF1C1C1E),
                        periodSelectorBorderColor = Color(0xFF48484A),
                        periodSelectorSelectedContainerColor = accentColor.copy(alpha = 0.25f),
                        periodSelectorSelectedContentColor = accentColor,
                        periodSelectorUnselectedContentColor = Color(0xFFAEAEB2),
                        timeSelectorSelectedContainerColor = accentColor.copy(alpha = 0.25f),
                        timeSelectorUnselectedContainerColor = Color(0xFF2C2C2E),
                        timeSelectorSelectedContentColor = accentColor,
                        timeSelectorUnselectedContentColor = Color.White
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color(0xFF8E8E93))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm("%02d:%02d".format(pickerState.hour, pickerState.minute)) },
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color.Black)
                    ) {
                        Text("Set Time", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun FindMyKeyRadarPage(
    ble: TinyKeyBleManager,
    theme: AppThemePalette,
    isActiveProvider: () -> Boolean,
    isConnected: Boolean,
    isKeyRinging: Boolean,
    onConnectClick: () -> Unit,
    onToggleFindKey: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val engine = remember { TinyKeyFinderEngine(context) }
    val rawPhoneRssi by ble.rssi.collectAsState()
    val rawKeyRssi by ble.tinyKeyRssi.collectAsState()
    val dualSignalActive by ble.dualSignalActive.collectAsState()
    val finderState by engine.state.collectAsState()
    val isActiveTab by remember { derivedStateOf { isActiveProvider() } }

    DisposableEffect(isActiveTab, isConnected) {
        if (!isActiveTab) {
            onDispose {}
        } else {
            engine.start()
            if (isConnected) {
                ble.startRssiPolling()
                ble.setDualFinderEnabled(true)
            }
            onDispose {
                ble.setDualFinderEnabled(false)
                ble.stopRssiPolling()
                engine.stop()
            }
        }
    }

    LaunchedEffect(isActiveTab, rawPhoneRssi, rawKeyRssi, dualSignalActive, isConnected) {
        if (!isActiveTab) return@LaunchedEffect
        if (isConnected) {
            engine.onRssiSamples(rawPhoneRssi, rawKeyRssi, dualSignalActive)
        } else {
            engine.onRssiSamples(null, null, false)
        }
    }

    // Subtle proximity haptic pulse when signal is strong or key is ringing
    LaunchedEffect(isActiveTab, isConnected, isKeyRinging, finderState.zoneLabel) {
        if (!isActiveTab || !isConnected) return@LaunchedEffect
        while (true) {
            val intervalMs = when {
                finderState.zoneLabel == "HERE" -> 320L
                finderState.zoneLabel == "CLOSE" -> 620L
                isKeyRinging -> 900L
                else -> 1400L
            }
            if (isKeyRinging || finderState.zoneLabel == "HERE" || finderState.zoneLabel == "CLOSE") {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            kotlinx.coroutines.delay(intervalMs)
        }
    }

    // Smoothly unwrap arrow angle across +/-180 deg so needle never spins the long way round
    var smoothRelDeg by remember { mutableFloatStateOf(0f) }
    val diff = (((finderState.arrowRelDeg - smoothRelDeg + 180f) % 360f) + 360f) % 360f - 180f
    smoothRelDeg += diff
    val animatedArrowDeg by animateFloatAsState(
        targetValue = smoothRelDeg,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "finderArrowDeg"
    )

    val isHere = finderState.zoneLabel == "HERE"
    val radarColor by animateColorAsState(
        targetValue = when {
            !isConnected -> Color(0xFF636366)
            isHere -> Color(0xFF30D158)
            finderState.zoneLabel == "CLOSE" -> Color(0xFF34C759)
            else -> theme.accent
        },
        animationSpec = tween(260),
        label = "radarColorAnim"
    )
    val sonarPhase = if (isActiveTab && isConnected) {
        val sonarInf = rememberInfiniteTransition(label = "sonarRipple")
        val p by sonarInf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (isHere || isKeyRinging) 1100 else 1800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sonarWave"
        )
        p
    } else 0f
    val bellTilt = if (isActiveTab && isKeyRinging) {
        val bellInf = rememberInfiniteTransition(label = "bellShake")
        val r by bellInf.animateFloat(
            initialValue = -16f,
            targetValue = 16f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 150, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "bellDeg"
        )
        r
    } else 0f

    Text("Find My Key", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)

    // Top Card with two separate toggles: Find My Key (dual return signals) + Ring TinyKey
    SectionCard(theme.card) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = isConnected) { ble.setDualFinderEnabled(!dualSignalActive) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (dualSignalActive && isConnected) Color(0xFF30D158) else Color(0xFF3A3A3C)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Explore, contentDescription = null, tint = Color.Black, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Find My Key", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (!isConnected) "Connect TinyKey to enable return signal"
                    else if (dualSignalActive) "Two-way tracking active for better accuracy"
                    else "Turn ON for TinyKey return signals",
                    color = if (dualSignalActive && isConnected) Color(0xFF30D158) else Color(0xFF8E8E93),
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = dualSignalActive && isConnected,
                enabled = isConnected,
                onCheckedChange = { ble.setDualFinderEnabled(it) },
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Color(0xFF30D158))
            )
        }
        HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleFindKey(!isKeyRinging) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (isKeyRinging) Color(0xFFFF3B30) else theme.accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.NotificationsActive,
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier
                        .size(19.dp)
                        .graphicsLayer { rotationZ = bellTilt }
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Ring TinyKey", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (!isConnected) "Tap to connect TinyKey first"
                    else if (isKeyRinging) "Ringing TinyKey • Tap to stop"
                    else "Turn ON to play sound on TinyKey",
                    color = if (isKeyRinging) Color(0xFFFF9F0A) else Color(0xFF8E8E93),
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = isKeyRinging,
                onCheckedChange = onToggleFindKey,
                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Color(0xFFFF3B30))
            )
        }
    }

    // Clean Precision Finder Card (full circular guidance + emerald proximity lock)
    val cardGlowBg by animateColorAsState(
        targetValue = when {
            !isConnected -> theme.card
            isHere -> Color(0xFF0D2E18)
            finderState.zoneLabel == "CLOSE" -> Color(0xFF102417)
            else -> Color(0xFF151518)
        },
        animationSpec = tween(240),
        label = "finderCardGlowBg"
    )
    Surface(
        color = cardGlowBg,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!isConnected) {
                Button(
                    onClick = onConnectClick,
                    colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Connect TinyKey to Start Finder", fontWeight = FontWeight.Bold)
                }
            }

            // Precision Circular Dial
            Box(
                modifier = Modifier.size(236.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val rMax = size.minDimension / 2f - 10f

                    // Soft radial halo when close or right here
                    drawCircle(
                        color = radarColor.copy(alpha = if (isHere) 0.24f else if (isConnected) 0.08f else 0.04f),
                        radius = rMax,
                        center = Offset(cx, cy)
                    )
                    // Subtle inner precision rings
                    listOf(0.92f, 0.64f, 0.36f).forEach { frac ->
                        drawCircle(
                            color = radarColor.copy(alpha = if (isHere) 0.38f else 0.20f),
                            radius = rMax * frac,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.0f)
                        )
                    }

                    // 12 outer directional scan segments
                    for (sec in 0 until 12) {
                        val scanned = (finderState.sectorMask and (1 shl sec)) != 0
                        val startDeg = (sec * 30f) - finderState.phoneYawDeg - 90f - 12f
                        drawArc(
                            color = if (scanned) radarColor.copy(alpha = 0.88f) else Color(0xFF2C2C2E),
                            startAngle = startDeg,
                            sweepAngle = 22f,
                            useCenter = false,
                            topLeft = Offset(cx - rMax, cy - rMax),
                            size = Size(rMax * 2f, rMax * 2f),
                            style = Stroke(width = if (scanned) 7f else 3.5f, cap = StrokeCap.Round)
                        )
                    }

                    // Expanding pulse wave while actively tracking
                    if (isConnected) {
                        listOf(sonarPhase, (sonarPhase + 0.5f) % 1f).forEach { wave ->
                            val waveAlpha = (1f - wave) * if (isHere || isKeyRinging) 0.48f else 0.28f
                            drawCircle(
                                color = radarColor.copy(alpha = waveAlpha),
                                radius = rMax * (0.18f + 0.82f * wave),
                                center = Offset(cx, cy),
                                style = Stroke(width = 3.5f)
                            )
                        }
                    }

                    // Precision directional pointer or center proximity beacon
                    if (!isConnected) {
                        drawCircle(color = Color(0xFF3A3A3C), radius = 16f, center = Offset(cx, cy))
                    } else if (isHere) {
                        drawCircle(color = Color(0xFF30D158).copy(alpha = 0.32f), radius = rMax * 0.36f, center = Offset(cx, cy))
                        drawCircle(color = Color(0xFF30D158), radius = 24f, center = Offset(cx, cy))
                    } else {
                        rotate(degrees = animatedArrowDeg, pivot = Offset(cx, cy)) {
                            val arrowLen = rMax * (0.54f + finderState.confidence * 0.18f)
                            val headW = 34f
                            val arrowColor = radarColor.copy(alpha = (0.48f + finderState.confidence * 0.52f).coerceIn(0.48f, 1f))
                            val path = Path().apply {
                                moveTo(cx, cy - arrowLen)
                                lineTo(cx + headW, cy - arrowLen + 44f)
                                lineTo(cx + 12f, cy - arrowLen + 34f)
                                lineTo(cx + 12f, cy + arrowLen * 0.46f)
                                lineTo(cx - 12f, cy + arrowLen * 0.46f)
                                lineTo(cx - 12f, cy - arrowLen + 34f)
                                lineTo(cx - headW, cy - arrowLen + 44f)
                                close()
                            }
                            drawPath(path = path, color = arrowColor)
                        }
                    }
                }
            }

            // Giant high-contrast Distance + Status + Coaching text
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    finderState.estimatedMeters?.let {
                        if (it < 0.65f) "Here" else if (it < 1.0f) "< 1 m" else "${"%.1f".format(it)} m"
                    } ?: "--",
                    color = Color.White,
                    fontSize = 38.sp,
                    fontWeight = FontWeight.Bold
                )
                AnimatedContent(
                    targetState = finderState.zoneLabel,
                    transitionSpec = {
                        (fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 }) togetherWith
                            (fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 })
                    },
                    label = "finderZoneAnim"
                ) { zone ->
                    Text(
                        when (zone) {
                            "HERE" -> "WITHIN REACH"
                            "CLOSE" -> "VERY CLOSE"
                            "NEAR" -> "NEARBY"
                            "FAR" -> "FAR AWAY"
                            else -> "DISCONNECTED"
                        },
                        color = radarColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    )
                }
            }

            AnimatedContent(
                targetState = finderState.hintText,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(130)) },
                label = "finderHintAnim"
            ) { hint ->
                Text(
                    hint,
                    color = if (isHere) Color(0xFF30D158) else if (finderState.isWallBlocked) Color(0xFFFF9F0A) else Color(0xFFD1D1D6),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(Modifier.height(2.dp))

            var showCalDialog by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { showCalDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent.copy(alpha = 0.16f),
                        contentColor = theme.accent
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Recalibrate", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { engine.resetScan() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(0.75f)
                ) {
                    Text("Reset Scan", color = Color.White, fontSize = 13.sp)
                }
            }

            if (showCalDialog) {
                FindKeyCalibrateDialog(
                    theme = theme,
                    isConnected = isConnected,
                    dualSignalActive = dualSignalActive,
                    rawPhoneRssi = rawPhoneRssi,
                    rawKeyRssi = rawKeyRssi,
                    onDismiss = { showCalDialog = false },
                    onCalibrated20cm = { phoneMedian, keyMedian ->
                        engine.setCalibrated20cm(phoneMedian, keyMedian)
                    },
                    onCalibrated2m = { phoneMedian, keyMedian ->
                        engine.setCalibrated2m(phoneMedian, keyMedian)
                        showCalDialog = false
                        Toast.makeText(context, "Room & 20 cm calibrated!", Toast.LENGTH_SHORT).show()
                    },
                    onFinishQuick = {
                        showCalDialog = false
                        Toast.makeText(context, "TinyKey calibrated!", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

@Composable
private fun FindKeyCalibrateDialog(
    theme: AppThemePalette,
    isConnected: Boolean,
    dualSignalActive: Boolean,
    rawPhoneRssi: Int?,
    rawKeyRssi: Int?,
    onDismiss: () -> Unit,
    onCalibrated20cm: (Float, Float?) -> Unit,
    onCalibrated2m: (Float, Float?) -> Unit,
    onFinishQuick: () -> Unit
) {
    // step 1 = 20 cm anchor, step 2 = optional 2 m room/wall fit
    var calStep by remember { mutableIntStateOf(1) }
    var sampling by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val phoneSamples = remember { mutableStateListOf<Int>() }
    val keySamples = remember { mutableStateListOf<Int>() }
    val latestPhoneRssi by rememberUpdatedState(rawPhoneRssi)
    val latestKeyRssi by rememberUpdatedState(rawKeyRssi)

    LaunchedEffect(sampling, isConnected, calStep) {
        if (!sampling || !isConnected) return@LaunchedEffect
        phoneSamples.clear()
        keySamples.clear()
        val targetCount = 12
        for (i in 1..targetCount) {
            latestPhoneRssi?.let { phoneSamples.add(it) }
            if (dualSignalActive) latestKeyRssi?.let { keySamples.add(it) }
            progress = i / targetCount.toFloat()
            kotlinx.coroutines.delay(180L)
        }
        val phoneMedian = if (phoneSamples.isNotEmpty()) {
            val s = phoneSamples.sorted()
            s[s.size / 2].toFloat()
        } else {
            (latestPhoneRssi ?: if (calStep == 1) -50 else -74).toFloat()
        }
        val keyMedian = if (dualSignalActive && keySamples.isNotEmpty()) {
            val s = keySamples.sorted()
            s[s.size / 2].toFloat()
        } else null
        sampling = false
        if (calStep == 1) {
            onCalibrated20cm(phoneMedian, keyMedian)
            calStep = 2
            progress = 0f
        } else {
            onCalibrated2m(phoneMedian, keyMedian)
        }
    }

    Dialog(onDismissRequest = { if (!sampling) onDismiss() }) {
        Surface(
            color = Color(0xFF1C1C1E),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    if (calStep == 1) "Step 1: Close Reference (20 cm)" else "Step 2: Room Accuracy (2 m)",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                if (calStep == 1) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_calibrate_20cm),
                        contentDescription = "Place TinyKey 20 cm above upper side of phone",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(160.dp)
                    )
                    Text(
                        "Place TinyKey 20 cm directly above the top edge of your phone and keep both still.",
                        color = Color(0xFFD1D1D6),
                        fontSize = 13.sp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(theme.accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, tint = theme.accent, modifier = Modifier.size(40.dp))
                    }
                    Text(
                        "20 cm saved! Optionally step ~2 m away (normal room distance) and measure for exact wall/room accuracy, or finish now.",
                        color = Color(0xFFD1D1D6),
                        fontSize = 13.sp
                    )
                }
                Text(
                    if (!isConnected) "Connect TinyKey first to calibrate"
                    else if (sampling) "Hold steady while measuring..."
                    else if (calStep == 1) "Ready to measure 20 cm"
                    else "Stand ~2 m from TinyKey, or tap Done",
                    color = if (isConnected) theme.accent else Color(0xFFFF453A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (sampling) {
                    LinearProgressIndicator(
                        progress = { progress },
                        color = theme.accent,
                        trackColor = Color(0xFF2C2C2E),
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (calStep == 1) {
                        TextButton(onClick = onDismiss, enabled = !sampling) {
                            Text("Cancel", color = Color(0xFF8E8E93))
                        }
                    } else {
                        TextButton(onClick = onFinishQuick, enabled = !sampling) {
                            Text("Done (Skip 2 m)", color = Color(0xFF8E8E93))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { sampling = true },
                        enabled = isConnected && !sampling,
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black)
                    ) {
                        Text(
                            if (sampling) "Measuring..."
                            else if (calStep == 1) "Measure 20 cm"
                            else "Measure 2 m",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
