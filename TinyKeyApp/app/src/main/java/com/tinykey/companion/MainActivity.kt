package com.tinykey.companion

import android.Manifest
import android.content.Context
import android.content.Intent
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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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

    // Handle bidirectional reminder updates from TinyKey device
    DisposableEffect(Unit) {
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
        onDispose { ble.onRemoteRemindersReceived = null }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            ble.startScanAndConnect {
                ble.syncTime()
                ble.syncFaceConfig(activeFace, activeAnim, use24h, extraGamesMask)
                ble.syncReminders(reminders)
                TinyKeyNotificationListener.syncActiveSelected(context)
            }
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

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = theme.accent,
            background = theme.bg,
            surface = theme.card
        )
    ) {
        Scaffold(
            containerColor = theme.bg,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF0E0E10)) {
                    AppTab.entries.forEach { tab ->
                        val icon = when (tab) {
                            AppTab.HOME -> Icons.Default.Watch
                            AppTab.FACES -> Icons.Default.Style
                            AppTab.DRAW -> Icons.Default.Brush
                            AppTab.MORE -> Icons.Default.Tune
                        }
                        val selected = if (tab == AppTab.MORE) {
                            currentRoute.startsWith(AppTab.MORE.route)
                        } else {
                            currentRoute == tab.route
                        }
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (tab == AppTab.MORE && currentRoute.startsWith("utilities/")) {
                                    navController.popBackStack(AppTab.MORE.route, inclusive = false)
                                } else {
                                    navigateTopTab(tab.route)
                                }
                            },
                            icon = { Icon(icon, contentDescription = tab.label) },
                            label = { Text(tab.label, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = theme.accent,
                                selectedTextColor = theme.accent,
                                unselectedIconColor = Color(0xFF8E8E93),
                                unselectedTextColor = Color(0xFF8E8E93),
                                indicatorColor = theme.accent.copy(alpha = 0.14f)
                            )
                        )
                    }
                }
            }
        ) { innerPad ->
            NavHost(
                navController = navController,
                startDestination = AppTab.HOME.route,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPad)
                    .background(theme.bg),
                enterTransition = {
                    fadeIn(tween(210, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(210, easing = FastOutSlowInEasing)) { it / 14 }
                },
                exitTransition = {
                    fadeOut(tween(160, easing = FastOutSlowInEasing)) +
                        slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { -it / 18 }
                },
                popEnterTransition = {
                    fadeIn(tween(210, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(210, easing = FastOutSlowInEasing)) { -it / 14 }
                },
                popExitTransition = {
                    fadeOut(tween(160, easing = FastOutSlowInEasing)) +
                        slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 14 }
                }
            ) {
                composable(AppTab.HOME.route) {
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

                composable(AppTab.FACES.route) {
                    FaceMakerScreen(
                        theme = theme,
                        activeFace = activeFace,
                        activeAnim = activeAnim,
                        use24h = use24h,
                        customBytes = customBytes,
                        tickMsFlow = app.tickMs,
                        isConnected = isConnected,
                        onFaceChange = { activeFace = it; persistPrefs() },
                        onAnimChange = { activeAnim = it; persistPrefs() },
                        onUse24hChange = { use24h = it; persistPrefs() },
                        onCustomBytesChange = { customBytes = it; persistPrefs() },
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
                                    customBytes?.let { ble.sendCustomImage128x64(it) }
                                }
                                ble.syncFaceConfig(activeFace, activeAnim, use24h, extraGamesMask)
                                Toast.makeText(context, "Sent Watch Face to TinyKey!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }

                composable(AppTab.DRAW.route) {
                    DrawingBoardScreen(
                        theme = theme,
                        animStyle = activeAnim,
                        use24h = use24h,
                        tickMsFlow = app.tickMs,
                        isConnected = isConnected,
                        pixels = drawPixels,
                        onPixelsChange = { drawPixels = it },
                        textBoxes = drawTextBoxes,
                        onAnimChange = {
                            activeAnim = it
                            persistPrefs()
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

                MoreSubPage.entries.forEach { subPage ->
                    composable(subPage.route) {
                        MoreHubScreen(
                            app = app,
                            theme = theme,
                            page = subPage,
                            onNavigatePage = { next -> navController.navigate(next.route) },
                            onBackPress = { navController.popBackStack() },
                            reminders = reminders,
                            recentNotifs = recentNotifs,
                            extraGamesMask = extraGamesMask,
                            isConnected = isConnected,
                            bonded = bonded,
                            isRinging = isRinging,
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
                            onStopRinging = { phoneFinder.stopRinging() }
                        )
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
                    val pillColor = when (connState) {
                        TinyKeyBleManager.ConnState.CONNECTED -> Color(0xFF1E3A24)
                        TinyKeyBleManager.ConnState.SCANNING,
                        TinyKeyBleManager.ConnState.CONNECTING -> Color(0xFF3A2D12)
                        else -> Color(0xFF2C2C2E)
                    }
                    val dotColor = when (connState) {
                        TinyKeyBleManager.ConnState.CONNECTED -> Color(0xFF30D158)
                        TinyKeyBleManager.ConnState.SCANNING,
                        TinyKeyBleManager.ConnState.CONNECTING -> Color(0xFFFF9F0A)
                        else -> Color(0xFF8E8E93)
                    }
                    Surface(
                        color = pillColor,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.clickable(onClick = onConnectClick)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when (connState) {
                                    TinyKeyBleManager.ConnState.CONNECTED -> "Connected"
                                    TinyKeyBleManager.ConnState.SCANNING -> "Scanning..."
                                    TinyKeyBleManager.ConnState.CONNECTING -> "Connecting..."
                                    else -> "Tap to Connect"
                                },
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(statusLog, color = Color(0xFF8E8E93), fontSize = 11.sp)
            }

            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black)
                    .border(1.5.dp, Color(0xFF2C2C2E), RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.tinykey_logo),
                    contentDescription = "TinyKey Logo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Quick Sync Bar
        if (isRinging) {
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

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            savedFaces.forEachIndexed { idx, item ->
                val isSel = item.faceStyle == activeFace &&
                    (item.customBytes == null || item.customBytes.contentEquals(customBytes))
                val tickMs by tickMsFlow.collectAsState()
                val thumbBmp = remember(item, tickMs / 1000L, use24h) {
                    OledBitmapEngine.renderWatchFacePreview(item.faceStyle, item.animStyle, use24h, item.customBytes, tickMs)
                }
                Box(modifier = Modifier.width(108.dp)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(theme.card)
                            .border(if (isSel) 2.dp else 1.dp, if (isSel) theme.accent else Color(0xFF2C2C2E), RoundedCornerShape(14.dp))
                            .clickable {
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

    val tickMs by tickMsFlow.collectAsState()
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
    theme: AppThemePalette,
    page: MoreSubPage,
    onNavigatePage: (MoreSubPage) -> Unit,
    onBackPress: () -> Unit,
    reminders: MutableList<ReminderItem>,
    recentNotifs: List<NotifEntry>,
    extraGamesMask: Int,
    isConnected: Boolean,
    bonded: Boolean,
    isRinging: Boolean,
    statusLog: String,
    onRemindersMutated: () -> Unit,
    onThemeChange: (AppThemePalette) -> Unit,
    onGamesMaskChange: (Int) -> Unit,
    onConnectClick: () -> Unit,
    onStopRinging: () -> Unit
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

            MoreSubPage.REMINDERS -> {
                var newText by remember { mutableStateOf("") }
                var newTime by remember { mutableStateOf("18:00") }

                Text("Reminders", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Press Right Arrow on TinyKey to read full text popup; A to check.", color = Color(0xFF8E8E93), fontSize = 12.sp)

                SectionCard(theme.card) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = newTime,
                                onValueChange = { newTime = it.take(5) },
                                label = { Text("Time") },
                                singleLine = true,
                                modifier = Modifier.width(95.dp)
                            )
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
