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
    var extraGamesMask by remember { mutableIntStateOf(prefs.getInt("extra_games", 0)) }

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
            .putInt("extra_games", extraGamesMask)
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
        ble.syncFaceConfig(activeFace, activeAnim, use24h, extraGamesMask)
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
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AppTab.HOME.route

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
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "scaffoldBg"
    )
    val animatedAccent by animateColorAsState(
        targetValue = theme.accent,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "scaffoldAccent"
    )

    fun tabOrder(route: String): Int = when {
        route == AppTab.HOME.route -> 0
        route == AppTab.FACES.route -> 1
        route == AppTab.DRAW.route -> 2
        else -> 3
    }
    var lastBaseTabIndex by remember { mutableIntStateOf(0) }
    var tabSlideDir by remember { mutableIntStateOf(1) }
    LaunchedEffect(currentRoute) {
        val idx = tabOrder(currentRoute)
        if (idx != lastBaseTabIndex) {
            tabSlideDir = if (idx > lastBaseTabIndex) 1 else -1
            lastBaseTabIndex = idx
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
                NavigationBar(containerColor = Color(0xFF0E0E10)) {
                    AppTab.entries.forEach { tab ->
                        val selected = if (tab == AppTab.MORE) {
                            currentRoute.startsWith(AppTab.MORE.route)
                        } else {
                            currentRoute == tab.route
                        }
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.14f else 1f,
                            animationSpec = spring(dampingRatio = 0.56f, stiffness = 460f),
                            label = "navIcon_${tab.route}"
                        )
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (tab == AppTab.MORE && currentRoute.startsWith("utilities/")) {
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
            // Preload all 4 main tab composables in RAM after first frame so tab switching is instant
            var preloadTabsInMemory by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(90)
                preloadTabsInMemory = true
            }
            val isOnBaseTab = currentRoute == AppTab.HOME.route ||
                currentRoute == AppTab.FACES.route ||
                currentRoute == AppTab.DRAW.route ||
                currentRoute == MoreSubPage.HUB.route

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPad)
                    .background(animatedBg)
            ) {
                @Composable
                fun PreloadedTabSlot(tabRoute: String, content: @Composable (Boolean) -> Unit) {
                    val active = currentRoute == tabRoute
                    val progress by animateFloatAsState(
                        targetValue = if (active) 1f else 0f,
                        animationSpec = tween(190, easing = FastOutSlowInEasing),
                        label = "tabProg_$tabRoute"
                    )
                    val shouldCompose = active || preloadTabsInMemory
                    if (shouldCompose) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    if (!active && progress <= 0.01f) {
                                        layout(0, 0) {}
                                    } else {
                                        layout(placeable.width, placeable.height) {
                                            placeable.placeWithLayer(0, 0) {
                                                val sign = if (active) tabSlideDir else -tabSlideDir
                                                val s = 0.985f + 0.015f * progress
                                                alpha = progress
                                                translationX = (1f - progress) * 32f * sign
                                                scaleX = s
                                                scaleY = s
                                            }
                                        }
                                    }
                                }
                        ) {
                            content(active)
                        }
                    }
                }

                PreloadedTabSlot(AppTab.HOME.route) { isActive ->
                    MyTinyKeyScreen(
                        theme = theme,
                        connState = connState,
                        statusLog = statusLog,
                        bonded = bonded,
                        isRinging = isRinging,
                        activeFace = activeFace,
                        activeAnim = activeAnim,
                        use24h = use24h,
                        customBytes = customBytes,
                        savedFaces = savedFaces,
                        tickMsFlow = app.tickMs,
                        preloadedFaces = app.preloadedFacePreviews,
                        isActiveTab = isActive,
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
                                ble.syncFaceConfig(activeFace, activeAnim, use24h, extraGamesMask)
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

                PreloadedTabSlot(AppTab.FACES.route) { isActive ->
                    FaceMakerScreen(
                        theme = theme,
                        activeFace = activeFace,
                        activeAnim = activeAnim,
                        use24h = use24h,
                        customBytes = customBytes,
                        tickMsFlow = app.tickMs,
                        isActiveTab = isActive,
                        isConnected = isConnected,
                        onFaceChange = { f ->
                            activeFace = f
                            persistPrefs()
                            if (isConnected) {
                                // Do not auto-apply an unapplied newly imported custom photo; wait for Apply to TinyKey
                                val customPendingUpload = (f == WatchFaceStyle.CUSTOM_IMG || f == WatchFaceStyle.CUSTOM_CLOCK) &&
                                    customBytes != null && !customBytes.contentEquals(lastUploadedImgBytes)
                                if (!customPendingUpload) {
                                    ble.syncFaceConfig(f, activeAnim, use24h, extraGamesMask)
                                }
                            }
                        },
                        onAnimChange = { an ->
                            activeAnim = an
                            persistPrefs()
                            if (isConnected) ble.syncFaceConfig(activeFace, an, use24h, extraGamesMask)
                        },
                        onUse24hChange = { u24 ->
                            use24h = u24
                            persistPrefs()
                            if (isConnected) ble.syncFaceConfig(activeFace, activeAnim, u24, extraGamesMask)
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
                                ble.syncFaceConfig(activeFace, activeAnim, use24h, extraGamesMask)
                                Toast.makeText(context, "Sent Watch Face to TinyKey!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }

                PreloadedTabSlot(AppTab.DRAW.route) { _ ->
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
                            if (isConnected) ble.syncFaceConfig(activeFace, an, use24h, extraGamesMask)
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
                                ble.syncFaceConfig(style, activeAnim, use24h, extraGamesMask)
                                Toast.makeText(context, "Sent Custom Drawing to TinyKey!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }

                PreloadedTabSlot(MoreSubPage.HUB.route) { _ ->
                    MoreHubScreen(
                        app = app,
                        ble = ble,
                        theme = theme,
                        page = MoreSubPage.HUB,
                        onNavigatePage = { next -> navController.navigate(next.route) },
                        onBackPress = { navController.popBackStack() },
                        reminders = reminders,
                        recentNotifs = recentNotifs,
                        use24h = use24h,
                        extraGamesMask = extraGamesMask,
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
                            extraGamesMask = newMask
                            persistPrefs()
                            if (isConnected) ble.syncExtraGames(newMask)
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

                // Android Navigation handles route back-stack & pushes Utilities subpages smoothly
                NavHost(
                    navController = navController,
                    startDestination = AppTab.HOME.route,
                    modifier = if (isOnBaseTab) Modifier.size(0.dp) else Modifier.fillMaxSize().background(theme.bg),
                    enterTransition = {
                        fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 12 }
                    },
                    exitTransition = {
                        fadeOut(tween(140, easing = FastOutSlowInEasing)) +
                            slideOutHorizontally(tween(140, easing = FastOutSlowInEasing)) { -it / 16 }
                    },
                    popEnterTransition = {
                        fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 12 }
                    },
                    popExitTransition = {
                        fadeOut(tween(140, easing = FastOutSlowInEasing)) +
                            slideOutHorizontally(tween(140, easing = FastOutSlowInEasing)) { it / 12 }
                    }
                ) {
                    composable(AppTab.HOME.route) {}
                    composable(AppTab.FACES.route) {}
                    composable(AppTab.DRAW.route) {}
                    composable(MoreSubPage.HUB.route) {}
                    MoreSubPage.entries.filter { it != MoreSubPage.HUB }.forEach { subPage ->
                        composable(subPage.route) {
                            MoreHubScreen(
                                app = app,
                                ble = ble,
                                theme = theme,
                                page = subPage,
                                onNavigatePage = { next -> navController.navigate(next.route) },
                                onBackPress = { navController.popBackStack() },
                                reminders = reminders,
                                recentNotifs = recentNotifs,
                                use24h = use24h,
                                extraGamesMask = extraGamesMask,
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
                                    extraGamesMask = newMask
                                    persistPrefs()
                                    if (isConnected) ble.syncExtraGames(newMask)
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
    customBytes: ByteArray?,
    savedFaces: List<SavedFaceItem>,
    tickMsFlow: StateFlow<Long>,
    preloadedFaces: Map<WatchFaceStyle, Bitmap>,
    isActiveTab: Boolean,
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
        // Apple Watch-inspired Header with White TinyKey Hero Render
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
                        animationSpec = tween(240),
                        label = "blePillBg"
                    )
                    val dotColor by animateColorAsState(
                        targetValue = when (connState) {
                            TinyKeyBleManager.ConnState.CONNECTED -> Color(0xFF30D158)
                            TinyKeyBleManager.ConnState.SCANNING,
                            TinyKeyBleManager.ConnState.CONNECTING -> Color(0xFFFF9F0A)
                            else -> Color(0xFF8E8E93)
                        },
                        animationSpec = tween(240),
                        label = "bleDotColor"
                    )
                    val dotPulse = if (isActiveTab && connState != TinyKeyBleManager.ConnState.DISCONNECTED) {
                        val inf = rememberInfiniteTransition(label = "bleDotPulse")
                        val p by inf.animateFloat(
                            initialValue = 0.85f,
                            targetValue = 1.22f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(if (isConnected) 1500 else 650, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "bleDotScale"
                        )
                        p
                    } else 1f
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
                                    .graphicsLayer {
                                        scaleX = dotPulse
                                        scaleY = dotPulse
                                    }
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
                                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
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

        val minuteBucket = if (isActiveTab) (tickMsFlow.collectAsState().value / 60000L) else 0L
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
                    targetValue = if (facePressed) 0.95f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 620f),
                    label = "faceCardScale_$idx"
                )
                val borderCol by animateColorAsState(
                    targetValue = if (isSel) theme.accent else Color(0xFF2C2C2E),
                    animationSpec = tween(220),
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

        // Grouped Apple Watch-style Menu Rows
        SectionCard(theme.card) {
            AppleSettingsRow(
                icon = Icons.Default.Brush,
                iconBg = Color(0xFFFF9F0A),
                title = "Drawing Board",
                subtitle = "Create 128x64 pixel art & text",
                onClick = { onNavigateTab(AppTab.DRAW) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            AppleSettingsRow(
                icon = Icons.Default.Style,
                iconBg = Color(0xFFBF5AF2),
                title = "Face Maker & Custom Photo",
                subtitle = "Preview on White TinyKey before send",
                trailing = activeFace.label,
                onClick = { onNavigateTab(AppTab.FACES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            AppleSettingsRow(
                icon = Icons.Default.Alarm,
                iconBg = Color(0xFFFF3B30),
                title = "Reminders",
                subtitle = "Synced with TinyKey Reminders menu",
                onClick = { onNavigateMore(MoreSubPage.REMINDERS) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            AppleSettingsRow(
                icon = Icons.Default.Notifications,
                iconBg = Color(0xFF30D158),
                title = "App Notifications",
                subtitle = "Forward selected phone apps to TinyKey",
                onClick = { onNavigateMore(MoreSubPage.NOTIFICATIONS) }
            )
        }

        SectionCard(theme.card) {
            AppleSettingsRow(
                icon = Icons.Default.Palette,
                iconBg = Color(0xFF0A84FF),
                title = "App Themes",
                trailing = theme.title,
                onClick = { onNavigateMore(MoreSubPage.THEMES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            AppleSettingsRow(
                icon = Icons.Default.SportsEsports,
                iconBg = Color(0xFF30D158),
                title = "Games & Add-ons",
                subtitle = "Add bonus mini-games via BLE",
                onClick = { onNavigateMore(MoreSubPage.GAMES) }
            )
            HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
            AppleSettingsRow(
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
    isActiveTab: Boolean,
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

    val tickMs = if (isActiveTab) tickMsFlow.collectAsState().value else System.currentTimeMillis()
    val livePreviewBmp = remember(activeFace, activeAnim, use24h, customBytes, tickMs / 250L) {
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
    onNavigatePage: (MoreSubPage) -> Unit,
    onBackPress: () -> Unit,
    reminders: MutableList<ReminderItem>,
    recentNotifs: List<NotifEntry>,
    use24h: Boolean,
    extraGamesMask: Int,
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
                    AppleSettingsRow(
                        icon = Icons.Default.Explore,
                        iconBg = if (isKeyRinging) Color(0xFFFF3B30) else Color(0xFFFF9F0A),
                        title = "Find My Key",
                        subtitle = if (isKeyRinging) "Ringing TinyKey • Tap to locate" else "Direction Arrow & Ring TinyKey",
                        trailing = if (isKeyRinging) "ON" else null,
                        onClick = { onNavigatePage(MoreSubPage.FIND_KEY) }
                    )
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    AppleSettingsRow(Icons.Default.Alarm, Color(0xFFFF3B30), "Reminders", "${reminders.size} items synced", onClick = { onNavigatePage(MoreSubPage.REMINDERS) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    AppleSettingsRow(Icons.Default.Notifications, Color(0xFF30D158), "App Notifications", "${recentNotifs.size} active forwarded", onClick = { onNavigatePage(MoreSubPage.NOTIFICATIONS) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    AppleSettingsRow(Icons.Default.Palette, Color(0xFF0A84FF), "App Themes", theme.title, onClick = { onNavigatePage(MoreSubPage.THEMES) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    AppleSettingsRow(Icons.Default.SportsEsports, Color(0xFFFF9F0A), "Add More Games", "${Integer.bitCount(extraGamesMask)}/4 bonus enabled", onClick = { onNavigatePage(MoreSubPage.GAMES) })
                    HorizontalDivider(color = Color(0xFF2C2C2E), modifier = Modifier.padding(start = 56.dp))
                    AppleSettingsRow(Icons.Default.Bluetooth, Color(0xFF5E5CE6), "Bluetooth, Music & Finder", if (isConnected) "Connected" else "Tap to setup", onClick = { onNavigatePage(MoreSubPage.BLUETOOTH) })
                }
            }

            MoreSubPage.FIND_KEY -> {
                FindMyKeyRadarPage(
                    ble = ble,
                    theme = theme,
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

                SectionCard(theme.card) {
                    visibleApps.forEachIndexed { idx, (pkg, label) ->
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
                Text("Add More Games", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Enable bonus mini-games and push them to TinyKey's Games menu.", color = Color(0xFF8E8E93), fontSize = 12.sp)
                SectionCard(theme.card) {
                    BONUS_GAMES.forEachIndexed { idx, g ->
                        val enabled = (extraGamesMask and (1 shl g.bitIndex)) != 0
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(g.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text("${g.description} • ${g.controls}", color = Color(0xFF8E8E93), fontSize = 11.sp)
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { on ->
                                    val next = if (on) (extraGamesMask or (1 shl g.bitIndex)) else (extraGamesMask and (1 shl g.bitIndex).inv())
                                    onGamesMaskChange(next)
                                },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = theme.accent)
                            )
                        }
                        if (idx < BONUS_GAMES.lastIndex) HorizontalDivider(color = Color(0xFF2C2C2E))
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

    DisposableEffect(isConnected) {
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

    LaunchedEffect(rawPhoneRssi, rawKeyRssi, dualSignalActive, isConnected) {
        if (isConnected) {
            engine.onRssiSamples(rawPhoneRssi, rawKeyRssi, dualSignalActive)
        } else {
            engine.onRssiSamples(null, null, false)
        }
    }

    // Subtle proximity haptic pulse when signal is strong or key is ringing
    LaunchedEffect(isConnected, isKeyRinging, finderState.zoneLabel) {
        if (!isConnected) return@LaunchedEffect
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
    val sonarPhase = if (isConnected) {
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
    val bellTilt = if (isKeyRinging) {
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

    // AirTag-Inspired Signal Radar + Directional Arrow Card
    SectionCard(theme.card) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isConnected) {
                Button(
                    onClick = onConnectClick,
                    colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Connect TinyKey to Start Finder", fontWeight = FontWeight.Bold)
                }
            }

            Box(
                modifier = Modifier
                    .size(198.dp)
                    .padding(2.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val rMax = size.minDimension / 2f - 8f

                    // Ambient proximity glow background
                    drawCircle(
                        color = radarColor.copy(alpha = if (isHere) 0.16f else 0.06f),
                        radius = rMax,
                        center = Offset(cx, cy)
                    )
                    // Concentric proximity rings
                    listOf(1.0f, 0.70f, 0.42f).forEach { frac ->
                        drawCircle(
                            color = radarColor.copy(alpha = 0.28f),
                            radius = rMax * frac,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.5f)
                        )
                    }

                    // 12 x 30-deg scan coverage arcs on outer ring
                    for (sec in 0 until 12) {
                        val scanned = (finderState.sectorMask and (1 shl sec)) != 0
                        val startDeg = (sec * 30f) - finderState.phoneYawDeg - 90f - 13f
                        drawArc(
                            color = if (scanned) radarColor.copy(alpha = 0.85f) else Color(0xFF3A3A3C),
                            startAngle = startDeg,
                            sweepAngle = 24f,
                            useCenter = false,
                            topLeft = Offset(cx - rMax, cy - rMax),
                            size = Size(rMax * 2f, rMax * 2f),
                            style = Stroke(width = if (scanned) 6f else 3f, cap = StrokeCap.Round)
                        )
                    }

                    // Expanding GPU sonar pulse rings when connected
                    if (isConnected) {
                        listOf(sonarPhase, (sonarPhase + 0.5f) % 1f).forEach { wave ->
                            val waveAlpha = (1f - wave) * if (isHere || isKeyRinging) 0.44f else 0.30f
                            drawCircle(
                                color = radarColor.copy(alpha = waveAlpha),
                                radius = rMax * (0.16f + 0.84f * wave),
                                center = Offset(cx, cy),
                                style = Stroke(width = 3.5f)
                            )
                        }
                    }

                    // Rotating AirTag-style directional arrow
                    if (isConnected) {
                        rotate(degrees = animatedArrowDeg, pivot = Offset(cx, cy)) {
                            val arrowLen = rMax * (0.48f + finderState.confidence * 0.22f)
                            val headW = 28f
                            val arrowColor = radarColor.copy(alpha = (0.42f + finderState.confidence * 0.58f).coerceIn(0.42f, 1f))
                            val path = Path().apply {
                                moveTo(cx, cy - arrowLen)
                                lineTo(cx + headW, cy - arrowLen + 38f)
                                lineTo(cx + 10f, cy - arrowLen + 30f)
                                lineTo(cx + 10f, cy + arrowLen * 0.52f)
                                lineTo(cx - 10f, cy + arrowLen * 0.52f)
                                lineTo(cx - 10f, cy - arrowLen + 30f)
                                lineTo(cx - headW, cy - arrowLen + 38f)
                                close()
                            }
                            drawPath(path = path, color = arrowColor)
                        }
                    } else {
                        drawCircle(color = Color(0xFF3A3A3C), radius = 14f, center = Offset(cx, cy))
                    }
                }
            }

            // Clean AirTag-Style Distance + Proximity Zone + Friendly Instructions
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    finderState.estimatedMeters?.let {
                        if (it < 0.8f) "< 0.8 m" else "~${"%.1f".format(it)} m"
                    } ?: "--",
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold
                )
                AnimatedContent(
                    targetState = finderState.zoneLabel,
                    transitionSpec = {
                        (fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                            (fadeOut(tween(140)) + slideOutVertically(tween(140)) { -it / 3 })
                    },
                    label = "finderZoneAnim"
                ) { zone ->
                    Text(
                        when (zone) {
                            "HERE" -> "RIGHT HERE"
                            "CLOSE" -> "CLOSE"
                            "NEAR" -> "NEARBY"
                            "FAR" -> "FAR AWAY"
                            else -> "DISCONNECTED"
                        },
                        color = radarColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            AnimatedContent(
                targetState = finderState.hintText,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                label = "finderHintAnim"
            ) { hint ->
                Text(
                    hint,
                    color = if (isHere) Color(0xFF30D158) else Color(0xFFD1D1D6),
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
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Recalibrate", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { engine.resetScan() },
                    shape = RoundedCornerShape(12.dp),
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
                    onCalibrated = { phoneMedian, keyMedian ->
                        engine.setCalibrated20cm(phoneMedian, keyMedian)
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
    onCalibrated: (Float, Float?) -> Unit
) {
    var sampling by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val phoneSamples = remember { mutableStateListOf<Int>() }
    val keySamples = remember { mutableStateListOf<Int>() }
    val latestPhoneRssi by rememberUpdatedState(rawPhoneRssi)
    val latestKeyRssi by rememberUpdatedState(rawKeyRssi)

    LaunchedEffect(sampling, isConnected) {
        if (!sampling || !isConnected) return@LaunchedEffect
        phoneSamples.clear()
        keySamples.clear()
        val targetCount = 13
        for (i in 1..targetCount) {
            latestPhoneRssi?.let { phoneSamples.add(it) }
            if (dualSignalActive) latestKeyRssi?.let { keySamples.add(it) }
            progress = i / targetCount.toFloat()
            kotlinx.coroutines.delay(190L)
        }
        val phoneMedian = if (phoneSamples.isNotEmpty()) {
            val s = phoneSamples.sorted()
            s[s.size / 2].toFloat()
        } else {
            (latestPhoneRssi ?: -50).toFloat()
        }
        val keyMedian = if (dualSignalActive && keySamples.isNotEmpty()) {
            val s = keySamples.sorted()
            s[s.size / 2].toFloat()
        } else null
        sampling = false
        onCalibrated(phoneMedian, keyMedian)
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
                Text("Calibrate TinyKey (20 cm)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Image(
                    painter = painterResource(id = R.drawable.ic_calibrate_20cm),
                    contentDescription = "Place TinyKey 20 cm above upper side of phone",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(168.dp)
                )
                Text(
                    "Place TinyKey 20 cm directly above the upper edge of your phone, keeping both still.",
                    color = Color(0xFFD1D1D6),
                    fontSize = 13.sp
                )
                Text(
                    if (!isConnected) "Connect TinyKey first to calibrate"
                    else if (sampling) "Hold steady while calibrating..."
                    else "TinyKey connected — ready to calibrate",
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
                    TextButton(onClick = onDismiss, enabled = !sampling) {
                        Text("Cancel", color = Color(0xFF8E8E93))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { sampling = true },
                        enabled = isConnected && !sampling,
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black)
                    ) {
                        Text(if (sampling) "Calibrating..." else "Start Calibration", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
