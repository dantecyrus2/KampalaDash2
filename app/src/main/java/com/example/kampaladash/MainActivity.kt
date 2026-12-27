
package com.example.kampaladash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    var glView: GLSurfaceView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                    Kampala3DGameScreen(onAttachGlView = { glView = it })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
    }

    override fun onPause() {
        glView?.onPause()
        super.onPause()
    }
}

// --- PROGRESSION, SHOP & THREAD-SAFE BRIDGE ---

enum class Phase3D { MENU, SHOP, PLAYING, PAUSED, GAME_OVER }
enum class InputCmd { LANE_LEFT, LANE_RIGHT, JUMP, SLIDE, START, PAUSE, RESUME }

data class ShopConfig(
    @Volatile var lvlStamina: Int = 1,
    @Volatile var lvlShield: Int = 1,
    @Volatile var lvlMagnet: Int = 1,
    @Volatile var lvlBoda: Int = 1,
    @Volatile var lvlMult: Int = 1,
    @Volatile var selectedSkin: Int = 0,
    @Volatile var unlockedMask: Int = 1
)

class HudSnapshot {
    @Volatile var phase: Phase3D = Phase3D.MENU
    @Volatile var runId: Int = 0
    @Volatile var score: Int = 0
    @Volatile var coins: Int = 0
    @Volatile var distanceMeters: Int = 0
    @Volatile var multiplier: Int = 1
    @Volatile var thugLead: Float = 78f
    @Volatile var highScore: Int = 0
    @Volatile var actionPrompt: String = ""
    @Volatile var statusText: String = ""
    @Volatile var deathReason: String = "Thugs cornered you in the alley!"
    @Volatile var bodaWarning: Boolean = false
    @Volatile var shieldSec: Float = 0f
    @Volatile var magnetSec: Float = 0f
    @Volatile var bodaRideSec: Float = 0f
    @Volatile var doubleMultSec: Float = 0f
    @Volatile var eventTickCoin: Int = 0
    @Volatile var eventTickHit: Int = 0
}

// --- COMPOSE UI, HUD & SHOP ---

@Composable
fun Kampala3DGameScreen(onAttachGlView: (GLSurfaceView) -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { context.getSharedPreferences("kampala3d_v2", Context.MODE_PRIVATE) }

    val shop = remember {
        ShopConfig(
            lvlStamina = prefs.getInt("u_stam", 1),
            lvlShield = prefs.getInt("u_shld", 1),
            lvlMagnet = prefs.getInt("u_mag", 1),
            lvlBoda = prefs.getInt("u_boda", 1),
            lvlMult = prefs.getInt("u_mult", 1),
            selectedSkin = prefs.getInt("skin_sel", 0),
            unlockedMask = prefs.getInt("skin_mask", 1)
        )
    }

    val hud = remember {
        HudSnapshot().apply { highScore = prefs.getInt("best_score", 0) }
    }
    val inputQueue = remember { ConcurrentLinkedQueue<InputCmd>() }
    val renderer = remember { Kampala3DRenderer(context.applicationContext, hud, shop, inputQueue) }

    var phase by remember { mutableStateOf(Phase3D.MENU) }
    var bankCoins by remember { mutableStateOf(prefs.getInt("bank_coins", 0)) }
    var score by remember { mutableStateOf(0) }
    var coins by remember { mutableStateOf(0) }
    var meters by remember { mutableStateOf(0) }
    var multiplier by remember { mutableStateOf(1) }
    var thugLead by remember { mutableStateOf(78f) }
    var highScore by remember { mutableStateOf(hud.highScore) }
    var actionPrompt by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    var deathReason by remember { mutableStateOf(hud.deathReason) }
    var bodaWarning by remember { mutableStateOf(false) }
    var shieldSec by remember { mutableStateOf(0f) }
    var magnetSec by remember { mutableStateOf(0f) }
    var bodaRideSec by remember { mutableStateOf(0f) }
    var doubleMultSec by remember { mutableStateOf(0f) }
    var shopRefreshTick by remember { mutableStateOf(0) }

    fun saveShopPrefs() {
        prefs.edit()
            .putInt("bank_coins", bankCoins)
            .putInt("u_stam", shop.lvlStamina)
            .putInt("u_shld", shop.lvlShield)
            .putInt("u_mag", shop.lvlMagnet)
            .putInt("u_boda", shop.lvlBoda)
            .putInt("u_mult", shop.lvlMult)
            .putInt("skin_sel", shop.selectedSkin)
            .putInt("skin_mask", shop.unlockedMask)
            .apply()
        shopRefreshTick++
    }

    LaunchedEffect(Unit) {
        var lastCoinTick = 0
        var lastHitTick = 0
        var bankedRunId = 0
        while (true) {
            if (phase != Phase3D.SHOP) {
                phase = hud.phase
            }
            score = hud.score
            coins = hud.coins
            meters = hud.distanceMeters
            multiplier = hud.multiplier
            thugLead = hud.thugLead
            actionPrompt = hud.actionPrompt
            statusText = hud.statusText
            deathReason = hud.deathReason
            bodaWarning = hud.bodaWarning
            shieldSec = hud.shieldSec
            magnetSec = hud.magnetSec
            bodaRideSec = hud.bodaRideSec
            doubleMultSec = hud.doubleMultSec

            if (hud.phase == Phase3D.GAME_OVER && hud.runId != bankedRunId) {
                bankedRunId = hud.runId
                bankCoins += hud.coins
                prefs.edit().putInt("bank_coins", bankCoins).apply()
            }
            if (hud.highScore > highScore) {
                highScore = hud.highScore
                prefs.edit().putInt("best_score", highScore).apply()
            }
            if (hud.eventTickCoin != lastCoinTick) {
                lastCoinTick = hud.eventTickCoin
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            if (hud.eventTickHit != lastHitTick) {
                lastHitTick = hud.eventTickHit
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            delay(50L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    val startY = down.position.y
                    var swiped = false
                    val threshold = 36f

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) {
                            if (!swiped && hud.phase == Phase3D.PLAYING) {
                                inputQueue.add(InputCmd.JUMP)
                            }
                            break
                        }
                        if (!swiped && hud.phase == Phase3D.PLAYING) {
                            val dx = change.position.x - startX
                            val dy = change.position.y - startY
                            if (abs(dx) > threshold || abs(dy) > threshold) {
                                swiped = true
                                if (abs(dx) > abs(dy)) {
                                    inputQueue.add(if (dx < 0f) InputCmd.LANE_LEFT else InputCmd.LANE_RIGHT)
                                } else {
                                    inputQueue.add(if (dy < 0f) InputCmd.JUMP else InputCmd.SLIDE)
                                }
                            }
                        }
                    }
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(2)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    onAttachGlView(this)
                }
            }
        )

        // --- PLAYING / PAUSED HUD ---
        if (phase == Phase3D.PLAYING || phase == Phase3D.PAUSED) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                // TOP-LEFT: Multiplier + Escape Lead + Powerup Timers
                Column(modifier = Modifier.align(Alignment.TopStart)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(
                                    if (doubleMultSec > 0f) Color(0xFF00897B) else Color(0xFFE65100),
                                    CircleShape
                                )
                                .border(2.5.dp, Color(0xFFFFD54F), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "x$multiplier",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        LinearProgressIndicator(
                            progress = { (thugLead / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .width(135.dp)
                                .height(14.dp)
                                .border(1.5.dp, Color(0xCC000000), RoundedCornerShape(7.dp)),
                            color = when {
                                thugLead < 35f -> Color(0xFFFF3D00)
                                thugLead < 65f -> Color(0xFFFFB300)
                                else -> Color(0xFF66BB6A)
                            },
                            trackColor = Color(0xBB1E140D)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (shieldSec > 0f) PowerupChip("HELMET ${shieldSec.toInt() + 1}s", Color(0xFF0277BD))
                        if (magnetSec > 0f) PowerupChip("MAGNET ${magnetSec.toInt() + 1}s", Color(0xFFC62828))
                        if (bodaRideSec > 0f) PowerupChip("BODA ${bodaRideSec.toInt() + 1}s", Color(0xFFEF6C00))
                        if (doubleMultSec > 0f) PowerupChip("2X ${doubleMultSec.toInt() + 1}s", Color(0xFF2E7D32))
                    }
                }

                // TOP-CENTER: Distance Bar
                Column(
                    modifier = Modifier.align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val zoneProgress = (meters % 500) / 500f
                    LinearProgressIndicator(
                        progress = { zoneProgress.coerceIn(0.03f, 1f) },
                        modifier = Modifier
                            .width(155.dp)
                            .height(7.dp)
                            .border(1.dp, Color(0x88000000), RoundedCornerShape(4.dp)),
                        color = Color(0xFFFFCA28),
                        trackColor = Color(0x88000000)
                    )
                    Text(
                        text = "%,dm".format(meters),
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.sp,
                        style = TextStyle(shadow = Shadow(Color.Black, Offset(1f, 1f), 3f))
                    )
                }

                // TOP-RIGHT: Score + Coins + Pause
                Row(
                    modifier = Modifier.align(Alignment.TopEnd),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "SCORE: %,d".format(score),
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 19.sp,
                            style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 4f))
                        )
                        Text(
                            text = "COINS: %,d".format(coins),
                            color = Color(0xFFFFD54F),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 4f))
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = {
                            inputQueue.add(if (phase == Phase3D.PLAYING) InputCmd.PAUSE else InputCmd.RESUME)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xBB23170F)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = if (phase == Phase3D.PAUSED) "▶" else "❚❚",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }

                // CENTER ALERTS
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 42.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (bodaWarning) {
                        Text(
                            text = "⚠ BODA INCOMING!",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .background(Color(0xDDD32F2F), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    if (statusText.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = statusText,
                            color = Color(0xFFFFF59D),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .background(Color(0xAA000000), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }

                if (actionPrompt.isNotEmpty()) {
                    Text(
                        text = actionPrompt,
                        color = Color(0xFFFFEB3B),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp,
                        style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 5f)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 42.dp)
                    )
                }

                if (thugLead < 42f && bodaRideSec <= 0f) {
                    Text(
                        text = "🚨 WARNING: CHASER CLOSE!",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .background(Color(0xDDB71C1C), RoundedCornerShape(8.dp))
                            .border(1.5.dp, Color(0xFFFF8A80), RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // --- MENU / PAUSED / GAME OVER ---
        if (phase == Phase3D.MENU || phase == Phase3D.PAUSED || phase == Phase3D.GAME_OVER) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000)),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .padding(14.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE241810))
                ) {
                    Column(
                        modifier = Modifier
                            .padding(20.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "KAMPALA DASH 3D"
                                Phase3D.PAUSED -> "PAUSED"
                                else -> "ROBBED!"
                            },
                            color = Color(0xFFFFCA28),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 24.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "Outrun the Thugs Across Kampala"
                                Phase3D.PAUSED -> "Distance: %,dm  •  Coins: %,d".format(meters, coins)
                                else -> deathReason
                            },
                            color = Color(0xFFFFAB91),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "• SWIPE LEFT/RIGHT: Lanes  |  UP/TAP: Jump  |  DOWN: Slide\n" +
                                        "• POWERUPS: Rolex, Helmet, Magnet, Boda Ride, 2x Star!"
                                Phase3D.PAUSED -> "Catch your breath—thugs are right behind you!"
                                else -> "Score: %,d  •  Distance: %,dm  •  +%,d Coins".format(score, meters, coins)
                            },
                            color = Color(0xFFEDE0D4),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Best: %,d   •   Banked Coins: %,d".format(highScore, bankCoins),
                            color = Color(0xFF81C784),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    inputQueue.add(
                                        if (phase == Phase3D.PAUSED) InputCmd.RESUME else InputCmd.START
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = when (phase) {
                                        Phase3D.PAUSED -> "RESUME"
                                        Phase3D.GAME_OVER -> "RUN AGAIN"
                                        else -> "RUN NOW"
                                    },
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp
                                )
                            }
                            if (phase != Phase3D.PAUSED) {
                                Button(
                                    onClick = { phase = Phase3D.SHOP },
                                    modifier = Modifier
                                        .weight(0.75f)
                                        .height(46.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(
                                        text = "UPGRADES",
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // --- UPGRADES & OUTFIT SHOP OVERLAY ---
        if (phase == Phase3D.SHOP) {
            @Suppress("UNUSED_VARIABLE")
            val refresh = shopRefreshTick
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xBB000000)),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxHeight(0.9f)
                        .padding(12.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF21160E))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "KAMPALA SHOP",
                                color = Color(0xFFFFCA28),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 20.sp
                            )
                            Text(
                                text = "COINS: %,d".format(bankCoins),
                                color = Color(0xFFFFD54F),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp
                            )
                            Button(
                                onClick = { phase = hud.phase },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5D4037)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("BACK", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("POWERUP UPGRADES", color = Color(0xFFFFAB91), fontWeight = FontWeight.Bold, fontSize = 12.sp)

                            UpgradeRow("Stamina & Recovery", "Faster escape lead recovery", shop.lvlStamina, bankCoins) { cost ->
                                bankCoins -= cost; shop.lvlStamina++; saveShopPrefs()
                            }
                            UpgradeRow("Boda Helmet Shield", "Longer barrier protection", shop.lvlShield, bankCoins) { cost ->
                                bankCoins -= cost; shop.lvlShield++; saveShopPrefs()
                            }
                            UpgradeRow("Coin Magnet", "Longer 3-lane coin pull", shop.lvlMagnet, bankCoins) { cost ->
                                bankCoins -= cost; shop.lvlMagnet++; saveShopPrefs()
                            }
                            UpgradeRow("Boda-Boda Getaway", "Longer high-speed ride", shop.lvlBoda, bankCoins) { cost ->
                                bankCoins -= cost; shop.lvlBoda++; saveShopPrefs()
                            }
                            UpgradeRow("Base Multiplier", "Higher starting score x", shop.lvlMult, bankCoins) { cost ->
                                bankCoins -= cost; shop.lvlMult++; saveShopPrefs()
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Text("RUNNER OUTFITS", color = Color(0xFFFFAB91), fontWeight = FontWeight.Bold, fontSize = 12.sp)

                            val skins = listOf(
                                Triple(0, "Uganda Flag Jersey", 0),
                                Triple(1, "KLA Green Vest", 250),
                                Triple(2, "Kampala Red Tank", 500),
                                Triple(3, "KLA Blue Jersey", 900),
                                Triple(4, "Boda Reflector Vest", 1400)
                            )
                            skins.forEach { (id, name, price) ->
                                val unlocked = (shop.unlockedMask and (1 shl id)) != 0
                                val selected = shop.selectedSkin == id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF2E1F15), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Button(
                                        onClick = {
                                            if (unlocked) {
                                                shop.selectedSkin = id
                                                saveShopPrefs()
                                            } else if (bankCoins >= price) {
                                                bankCoins -= price
                                                shop.unlockedMask = shop.unlockedMask or (1 shl id)
                                                shop.selectedSkin = id
                                                saveShopPrefs()
                                            }
                                        },
                                        enabled = unlocked || bankCoins >= price,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = when {
                                                selected -> Color(0xFF2E7D32)
                                                unlocked -> Color(0xFF0277BD)
                                                else -> Color(0xFFE65100)
                                            }
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Text(
                                            text = when {
                                                selected -> "EQUIPPED"
                                                unlocked -> "EQUIP"
                                                else -> "BUY $price"
                                            },
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PowerupChip(label: String, bg: Color) {
    Text(
        text = label,
        color = Color.White,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 10.sp,
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
private fun UpgradeRow(
    title: String,
    subtitle: String,
    level: Int,
    bankCoins: Int,
    onBuy: (Int) -> Unit
) {
    val maxLvl = 5
    val cost = level * 150
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF2E1F15), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("$title (Lv.$level/$maxLvl)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(subtitle, color = Color(0xFFD7CCC8), fontSize = 11.sp)
        }
        Button(
            onClick = { onBuy(cost) },
            enabled = level < maxLvl && bankCoins >= cost,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier.height(34.dp)
        ) {
            Text(
                text = if (level >= maxLvl) "MAX" else "$cost",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
    }
}

// --- 3D WORLD DATA TYPES ---

enum class ObsKind {
    BARRIER_CUTOUT, MABATI_CRATES, LAUNDRY_LINE, WHEELBARROW, TRENCH, WOODEN_BRIDGE, RAMP, BODA
}

enum class ColKind { COIN, ROLEX, HELMET, MAGNET, BODA_RIDE, DOUBLE_MULT }

data class Obs3D(
    var z: Float,
    var lane: Int,
    val kind: ObsKind,
    val variant: Int = 0,
    val extraSpeed: Float = 0f,
    var hit: Boolean = false
)

data class Col3D(
    var xOffset: Float,
    var z: Float,
    val lane: Int,
    var yOffset: Float,
    val kind: ColKind,
    var collected: Boolean = false
)

enum class StallKind { WOOD_SHACK, MABATI_SHACK, MABATI2_SHACK, ROLEX_STALL, SALOON, BANANA_STALL, WALL_SHOP }

data class ShackBlock(
    var z: Float,
    val length: Float,
    val leftHeight: Float,
    val rightHeight: Float,
    val leftKind: StallKind,
    val rightKind: StallKind,
    val hasUmbrellaLeft: Boolean,
    val hasUmbrellaRight: Boolean,
    val umbColorL: Int,
    val umbColorR: Int,
    val hasParkedBodaL: Boolean,
    val hasParkedBodaR: Boolean,
    val bodaVariantL: Int,
    val bodaVariantR: Int,
    val hasBodaSignL: Boolean,
    val hasTreeLeft: Boolean,
    val hasTreeRight: Boolean,
    val bystanderLeftIdx: Int,
    val bystanderRightIdx: Int,
    val hasOverheadBeam: Boolean
)

class Mesh3D(val vboId: Int, val vertexCount: Int)

// --- OPENGL ES 2.0 3D ENGINE ---

class Kampala3DRenderer(
    private val context: Context,
    private val hud: HudSnapshot,
    private val shop: ShopConfig,
    private val inputQueue: ConcurrentLinkedQueue<InputCmd>
) : GLSurfaceView.Renderer {

    private var program = 0
    private var aPos = 0
    private var aNorm = 0
    private var aTex = 0
    private var uMvp = 0
    private var uModel = 0
    private var uTex = 0
    private var uTint = 0
    private var uFogColor = 0
    private var uFogDist = 0

    private lateinit var boxMesh: Mesh3D
    private lateinit var planeMesh: Mesh3D
    private lateinit var quadMesh: Mesh3D
    private lateinit var discMesh: Mesh3D
    private lateinit var cylMesh: Mesh3D
    private lateinit var torsoMesh: Mesh3D
    private lateinit var limbMesh: Mesh3D
    private lateinit var sphereMesh: Mesh3D

    private var texWhite = 0
    private var texSky = 0
    private var texRoad1 = 0
    private var texRoadMud = 0
    private var texMabati = 0
    private var texMabati2 = 0
    private var texPlank = 0
    private var texWoodCrate = 0
    private var texJumpover2 = 0
    private var texWall = 0
    private var texSaloon = 0
    private var texRolexStall = 0
    private var texBananaStall = 0
    private var texMobileMoney = 0
    private var texCloth = 0
    private var texLeaf = 0
    private var texGold = 0

    private var texCoin = 0
    private var texBarrier1 = 0
    private var texWheelbarrow = 0
    private var texBoda1 = 0
    private var texBoda2 = 0
    private var texBodaStage = 0
    private val bystanderTexs = IntArray(4)

    private var texRunnerUganda = 0
    private var texThugHoodie = 0
    private val altSkinTexs = IntArray(4)

    private var assetNamesLower: Map<String, String> = emptyMap()

    private val projM = FloatArray(16)
    private val viewM = FloatArray(16)
    private val vpM = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mvpM = FloatArray(16)

    private val laneWidth = 2.05f
    private var speed = 15.8f
    private var distance = 0f
    private var worldScroll = 0f
    private var playerLane = 0
    private var playerX = 0f
    private var playerY = 0f
    private var playerVy = 0f
    private var slideTimer = 0f
    private var shieldTimer = 0f
    private var magnetTimer = 0f
    private var bodaRideTimer = 0f
    private var doubleMultTimer = 0f
    private var stumbleTimer = 0f
    private var runAnim = 0f
    private var shake = 0f
    private var statusTimer = 0f
    private var bodaWarnTimer = 0f
    private var pendingBoda = false
    private var pendingBodaLane = 0
    private var obsSpawnTimer = 0.85f
    private var colSpawnTimer = 0.45f
    private var lastTimeNs = 0L

    private val obstacles = mutableListOf<Obs3D>()
    private val collectibles = mutableListOf<Col3D>()
    private val shacks = mutableListOf<ShackBlock>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.86f, 0.72f, 0.56f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        program = createShaderProgram()
        aPos = GLES20.glGetAttribLocation(program, "aPosition")
        aNorm = GLES20.glGetAttribLocation(program, "aNormal")
        aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
        uMvp = GLES20.glGetUniformLocation(program, "uMvpMatrix")
        uModel = GLES20.glGetUniformLocation(program, "uModelMatrix")
        uTex = GLES20.glGetUniformLocation(program, "uTexture")
        uTint = GLES20.glGetUniformLocation(program, "uTint")
        uFogColor = GLES20.glGetUniformLocation(program, "uFogColor")
        uFogDist = GLES20.glGetUniformLocation(program, "uFogDist")

        boxMesh = createBoxMesh()
        planeMesh = createPlaneMesh()
        quadMesh = createVerticalQuadMesh()
        discMesh = createDiscMesh(16)
        cylMesh = createTaperedCylinderMesh(12, 1f, 1f)
        torsoMesh = createTaperedCylinderMesh(14, 1.18f, 0.82f)
        limbMesh = createTaperedCylinderMesh(10, 1.12f, 0.76f)
        sphereMesh = createSphereMesh(10, 14)

        indexAssets()
        initTextures()
        initShacks()
        lastTimeNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / max(1, height).toFloat()
        Matrix.perspectiveM(projM, 0, 58f, aspect, 0.25f, 115f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = ((now - lastTimeNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastTimeNs = now

        processInputs()
        if (hud.phase == Phase3D.PLAYING) {
            updatePhysics(dt)
        } else if (hud.phase == Phase3D.MENU || hud.phase == Phase3D.SHOP) {
            worldScroll += 3.5f * dt
            runAnim += 2.8f * dt
            scrollShacks(3.5f * dt)
        }

        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val sx = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.14f else 0f
        val sy = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.14f else 0f
        val camX = playerX * 0.7f + sx
        val camY = 2.95f + playerY * 0.65f + sy
        val camZ = if (bodaRideTimer > 0f) 6.0f else 5.45f
        Matrix.setLookAtM(viewM, 0, camX, camY, camZ, playerX * 0.3f, 1.35f + playerY * 0.4f, -12.0f, 0f, 1f, 0f)
        Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0)

        drawSunsetBackdrop()

        GLES20.glUniform3f(uFogColor, 0.85f, 0.74f, 0.60f)
        GLES20.glUniform1f(uFogDist, 76f)

        drawRoadAndMud()
        drawShacksAndStreetLife()
        drawCollectibles3D()
        drawObstacles3D()
        drawThugs3D()
        drawRunner3D()
    }

    // --- INPUTS & PHYSICS ---

    private fun processInputs() {
        while (true) {
            val cmd = inputQueue.poll() ?: break
            when (cmd) {
                InputCmd.START -> startNewRun()
                InputCmd.PAUSE -> if (hud.phase == Phase3D.PLAYING) hud.phase = Phase3D.PAUSED
                InputCmd.RESUME -> if (hud.phase == Phase3D.PAUSED) hud.phase = Phase3D.PLAYING
                InputCmd.LANE_LEFT -> if (hud.phase == Phase3D.PLAYING && playerLane > -1) playerLane--
                InputCmd.LANE_RIGHT -> if (hud.phase == Phase3D.PLAYING && playerLane < 1) playerLane++
                InputCmd.JUMP -> {
                    if (hud.phase == Phase3D.PLAYING && bodaRideTimer <= 0f &&
                        playerVy <= 0.1f && playerY <= currentFloorY() + 0.18f
                    ) {
                        slideTimer = 0f
                        playerVy = 12.0f
                    }
                }
                InputCmd.SLIDE -> {
                    if (hud.phase == Phase3D.PLAYING && bodaRideTimer <= 0f) {
                        if (playerY > currentFloorY() + 0.15f) playerVy = min(playerVy, -15.5f)
                        slideTimer = 0.65f
                    }
                }
            }
        }
    }

    private fun currentFloorY(): Float {
        var floor = 0f
        obstacles.forEach { obs ->
            if (obs.kind == ObsKind.WOODEN_BRIDGE) {
                val bx = obs.lane * laneWidth
                if (abs(playerX - bx) < 1.05f && abs(obs.z) < 6.1f) {
                    val deckY = when {
                        obs.z < -3.4f -> ((obs.z + 6.1f) / 2.7f).coerceIn(0f, 1f) * 1.35f
                        obs.z > 3.4f -> ((6.1f - obs.z) / 2.7f).coerceIn(0f, 1f) * 1.35f
                        else -> 1.35f
                    }
                    if (playerY >= deckY - 0.55f) floor = max(floor, deckY)
                }
            }
        }
        return floor
    }

    private fun startNewRun() {
        speed = 16.0f
        distance = 0f
        worldScroll = 0f
        playerLane = 0
        playerX = 0f
        playerY = 0f
        playerVy = 0f
        slideTimer = 0f
        shieldTimer = 0f
        magnetTimer = 0f
        bodaRideTimer = 0f
        doubleMultTimer = 0f
        stumbleTimer = 0f
        shake = 0f
        bodaWarnTimer = 0f
        pendingBoda = false
        obsSpawnTimer = 0.85f
        colSpawnTimer = 0.45f
        obstacles.clear()
        collectibles.clear()
        initShacks()

        hud.runId++
        hud.score = 0
        hud.coins = 0
        hud.distanceMeters = 0
        hud.multiplier = shop.lvlMult
        hud.thugLead = 78f
        hud.bodaWarning = false
        hud.shieldSec = 0f
        hud.magnetSec = 0f
        hud.bodaRideSec = 0f
        hud.doubleMultSec = 0f
        hud.actionPrompt = ""
        hud.statusText = "RUN! DODGE THROUGH KAMPALA!"
        statusTimer = 2.0f
        hud.phase = Phase3D.PLAYING
    }

    private fun updatePhysics(dt: Float) {
        val activeSpeed = speed *
            (if (stumbleTimer > 0f) 0.7f else 1f) *
            (if (bodaRideTimer > 0f) 1.58f else if (shieldTimer > 0f) 1.18f else 1f)

        distance += activeSpeed * dt
        worldScroll += activeSpeed * dt
        speed = min(32f, 16.0f + distance * 0.014f)
        runAnim += dt * (activeSpeed * 0.60f)

        hud.distanceMeters = (distance * 1.4f).toInt()
        val baseMult = shop.lvlMult + (hud.coins / 25).coerceAtMost(4)
        hud.multiplier = if (doubleMultTimer > 0f) baseMult * 2 else baseMult
        hud.score = (distance * 16f).toInt() + hud.coins * 50 * hud.multiplier

        val targetX = playerLane * laneWidth
        playerX += (targetX - playerX) * min(1f, dt * 15f)

        val floorY = currentFloorY()
        playerVy -= 31f * dt
        playerY += playerVy * dt
        if (playerY <= floorY) {
            playerY = floorY
            playerVy = 0f
        }

        if (slideTimer > 0f) slideTimer = max(0f, slideTimer - dt)
        if (shieldTimer > 0f) shieldTimer = max(0f, shieldTimer - dt)
        if (magnetTimer > 0f) magnetTimer = max(0f, magnetTimer - dt)
        if (bodaRideTimer > 0f) {
            bodaRideTimer = max(0f, bodaRideTimer - dt)
            hud.thugLead = min(100f, hud.thugLead + dt * 10f)
        }
        if (doubleMultTimer > 0f) doubleMultTimer = max(0f, doubleMultTimer - dt)
        if (stumbleTimer > 0f) {
            stumbleTimer = max(0f, stumbleTimer - dt)
        } else {
            val recRate = 2.0f + shop.lvlStamina * 0.7f
            hud.thugLead = min(100f, hud.thugLead + dt * recRate)
        }
        if (shake > 0f) shake = max(0f, shake - dt * 16f)
        if (statusTimer > 0f) {
            statusTimer -= dt
            if (statusTimer <= 0f) hud.statusText = ""
        }

        hud.shieldSec = shieldTimer
        hud.magnetSec = magnetTimer
        hud.bodaRideSec = bodaRideTimer
        hud.doubleMultSec = doubleMultTimer

        scrollShacks(activeSpeed * dt)

        if (pendingBoda) {
            bodaWarnTimer -= dt
            if (bodaWarnTimer <= 0f) {
                pendingBoda = false
                hud.bodaWarning = false
                obstacles.add(
                    Obs3D(z = -74f, lane = pendingBodaLane, kind = ObsKind.BODA, variant = Random.nextInt(2), extraSpeed = 11f)
                )
            }
        }

        obsSpawnTimer -= dt
        if (obsSpawnTimer <= 0f && !pendingBoda) {
            obsSpawnTimer = max(0.56f, 1.22f - distance * 0.00045f) + Random.nextFloat() * 0.42f
            spawnObstacle()
        }

        colSpawnTimer -= dt
        if (colSpawnTimer <= 0f) {
            colSpawnTimer = 0.60f + Random.nextFloat() * 0.50f
            spawnCollectibleTrail()
        }

        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val playerTop = if (isSliding) playerY + 0.78f else playerY + 1.85f
        var prompt = ""

        obstacles.forEach { obs ->
            obs.z += (activeSpeed + obs.extraSpeed) * dt
            val ox = obs.lane * laneWidth

            if (bodaRideTimer <= 0f && obs.z in -13f..-2.5f && abs(playerX - ox) < 1.1f) {
                prompt = when (obs.kind) {
                    ObsKind.BARRIER_CUTOUT, ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW, ObsKind.TRENCH -> "⬆ JUMP!"
                    ObsKind.LAUNDRY_LINE -> "⬇ SLIDE!"
                    ObsKind.RAMP -> "⬆ RAMP BOOST!"
                    ObsKind.BODA -> "⬅➡ SWIPE!"
                    ObsKind.WOODEN_BRIDGE -> if (playerY < 0.8f) "BRIDGE AHEAD!" else ""
                }
            }

            if (!obs.hit && abs(obs.z) < 0.88f && abs(playerX - ox) < 0.94f) {
                if (bodaRideTimer > 0f && obs.kind != ObsKind.WOODEN_BRIDGE && obs.kind != ObsKind.RAMP) {
                    obs.hit = true
                    shake = 2.0f
                    hud.coins += 2
                    hud.eventTickCoin++
                } else {
                    when (obs.kind) {
                        ObsKind.RAMP -> {
                            if (playerY < 0.85f) {
                                obs.hit = true
                                playerVy = 14.0f
                                hud.statusText = "RAMP LAUNCH!"
                                statusTimer = 1.1f
                            }
                        }
                        ObsKind.WOODEN_BRIDGE -> {
                            if (abs(obs.z) < 3.4f && playerY < 0.75f) {
                                obs.hit = true
                                onPlayerStumble(obs.kind)
                            }
                        }
                        ObsKind.BARRIER_CUTOUT, ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> {
                            if (playerY < 1.05f) handleObstacleHit(obs)
                        }
                        ObsKind.TRENCH -> {
                            if (playerY < 0.42f) handleObstacleHit(obs)
                        }
                        ObsKind.LAUNDRY_LINE -> {
                            if (!isSliding && playerTop > 0.95f && playerY < 2.2f) handleObstacleHit(obs)
                        }
                        ObsKind.BODA -> {
                            if (playerY < 1.25f) handleObstacleHit(obs)
                        }
                    }
                }
            }
        }
        hud.actionPrompt = prompt
        obstacles.removeAll { it.z > 9f }

        collectibles.forEach { col ->
            col.z += activeSpeed * dt
            if (!col.collected) {
                if (magnetTimer > 0f && col.kind == ColKind.COIN && col.z in -16f..1.5f) {
                    col.xOffset += (playerX - col.xOffset) * min(1f, dt * 11f)
                    col.yOffset += ((playerY + 0.95f) - col.yOffset) * min(1f, dt * 11f)
                    col.z += (0f - col.z) * min(1f, dt * 6f)
                }

                if (abs(col.z) < 1.0f && abs(playerX - col.xOffset) < 1.15f &&
                    abs((playerY + 0.92f) - col.yOffset) < 1.35f
                ) {
                    col.collected = true
                    hud.eventTickCoin++
                    when (col.kind) {
                        ColKind.COIN -> hud.coins += 1
                        ColKind.ROLEX -> {
                            hud.thugLead = min(100f, hud.thugLead + 24f + shop.lvlStamina * 3f)
                            hud.coins += 8
                            hud.statusText = "ROLEX & CHIPS! +STAMINA"
                            statusTimer = 1.5f
                        }
                        ColKind.HELMET -> {
                            shieldTimer = 4.5f + shop.lvlShield * 1.1f
                            hud.statusText = "BODA HELMET SHIELD!"
                            statusTimer = 1.6f
                        }
                        ColKind.MAGNET -> {
                            magnetTimer = 5.5f + shop.lvlMagnet * 1.3f
                            hud.statusText = "COIN MAGNET ACTIVE!"
                            statusTimer = 1.6f
                        }
                        ColKind.BODA_RIDE -> {
                            bodaRideTimer = 3.5f + shop.lvlBoda * 0.9f
                            hud.statusText = "BODA-BODA GETAWAY!"
                            statusTimer = 1.8f
                        }
                        ColKind.DOUBLE_MULT -> {
                            doubleMultTimer = 9.0f
                            hud.statusText = "x2 SCORE MULTIPLIER!"
                            statusTimer = 1.6f
                        }
                    }
                }
            }
        }
        collectibles.removeAll { it.collected || it.z > 7f }
    }

    private fun handleObstacleHit(obs: Obs3D) {
        obs.hit = true
        if (shieldTimer > 0f) {
            shake = 2.5f
            hud.coins += 5
            hud.eventTickCoin++
        } else {
            onPlayerStumble(obs.kind)
        }
    }

    private fun onPlayerStumble(kind: ObsKind) {
        hud.eventTickHit++
        shake = 5.8f
        stumbleTimer = 0.78f
        val armorSave = (shop.lvlStamina - 1) * 2.5f
        val baseDmg = when (kind) {
            ObsKind.BODA -> 54f
            ObsKind.BARRIER_CUTOUT, ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> 35f
            else -> 28f
        }
        hud.thugLead -= max(16f, baseDmg - armorSave)
        if (hud.thugLead <= 0f) {
            hud.thugLead = 0f
            hud.deathReason = when (kind) {
                ObsKind.BODA -> "A speeding boda clipped you and the chasers grabbed your phone!"
                ObsKind.WHEELBARROW -> "You hit the matooke wheelbarrow and got cornered!"
                ObsKind.LAUNDRY_LINE -> "Clotheslined by a laundry wire—the thugs caught up!"
                else -> "You stumbled in the alley and the thugs robbed you!"
            }
            if (hud.score > hud.highScore) hud.highScore = hud.score
            hud.phase = Phase3D.GAME_OVER
        } else {
            hud.statusText = if (hud.thugLead < 38f) "THEY ARE RIGHT BEHIND YOU!" else "STUMBLED!"
            statusTimer = 1.3f
        }
    }

    private fun spawnObstacle() {
        val lane = (-1..1).random()
        val r = Random.nextFloat()
        when {
            r < 0.18f -> obstacles.add(Obs3D(-74f, lane, ObsKind.BARRIER_CUTOUT))
            r < 0.34f -> obstacles.add(Obs3D(-74f, lane, ObsKind.MABATI_CRATES))
            r < 0.50f -> obstacles.add(Obs3D(-74f, lane, ObsKind.WHEELBARROW))
            r < 0.62f -> obstacles.add(Obs3D(-74f, lane, ObsKind.LAUNDRY_LINE))
            r < 0.73f -> obstacles.add(Obs3D(-74f, lane, ObsKind.TRENCH))
            r < 0.83f -> {
                obstacles.add(Obs3D(-74f, lane, ObsKind.RAMP))
                repeat(5) { i ->
                    val y = 2.0f + sin((i / 4f) * PI).toFloat() * 1.1f
                    collectibles.add(Col3D(lane * laneWidth, -76.5f - i * 2.2f, lane, y, ColKind.COIN))
                }
            }
            r < 0.91f -> {
                obstacles.add(Obs3D(-78f, lane, ObsKind.WOODEN_BRIDGE))
                repeat(5) { i ->
                    collectibles.add(Col3D(lane * laneWidth, -74f - i * 2.0f, lane, 2.15f, ColKind.COIN))
                }
                obsSpawnTimer += 0.45f
            }
            else -> {
                pendingBoda = true
                pendingBodaLane = lane
                bodaWarnTimer = 0.75f
                hud.bodaWarning = true
            }
        }
    }

    private fun spawnCollectibleTrail() {
        val lane = (-1..1).random()
        val x = lane * laneWidth
        val r = Random.nextFloat()
        when {
            r < 0.78f -> {
                val jumpArc = Random.nextFloat() < 0.28f
                repeat(5) { i ->
                    val y = if (jumpArc) 0.9f + sin((i / 4f) * PI).toFloat() * 1.1f else 0.78f
                    collectibles.add(Col3D(x, -74f - i * 2.0f, lane, y, ColKind.COIN))
                }
            }
            r < 0.84f -> collectibles.add(Col3D(x, -74f, lane, 0.95f, ColKind.ROLEX))
            r < 0.89f -> collectibles.add(Col3D(x, -74f, lane, 0.95f, ColKind.HELMET))
            r < 0.94f -> collectibles.add(Col3D(x, -74f, lane, 0.95f, ColKind.MAGNET))
            r < 0.975f -> collectibles.add(Col3D(x, -74f, lane, 0.95f, ColKind.DOUBLE_MULT))
            else -> collectibles.add(Col3D(x, -74f, lane, 0.95f, ColKind.BODA_RIDE))
        }
    }

    private fun initShacks() {
        shacks.clear()
        var z = 8f
        while (z > -84f) {
            val len = Random.nextFloat() * 2.2f + 5.0f
            shacks.add(makeShack(z - len * 0.5f, len))
            z -= len + 0.3f
        }
    }

    private fun makeShack(z: Float, len: Float): ShackBlock {
        val kinds = StallKind.values()
        return ShackBlock(
            z = z,
            length = len,
            leftHeight = Random.nextFloat() * 1.4f + 3.0f,
            rightHeight = Random.nextFloat() * 1.4f + 3.0f,
            leftKind = kinds.random(),
            rightKind = kinds.random(),
            hasUmbrellaLeft = Random.nextFloat() < 0.32f,
            hasUmbrellaRight = Random.nextFloat() < 0.32f,
            umbColorL = (0..2).random(),
            umbColorR = (0..2).random(),
            hasParkedBodaL = Random.nextFloat() < 0.28f,
            hasParkedBodaR = Random.nextFloat() < 0.28f,
            bodaVariantL = Random.nextInt(2),
            bodaVariantR = Random.nextInt(2),
            hasBodaSignL = Random.nextFloat() < 0.25f,
            hasTreeLeft = Random.nextFloat() < 0.42f,
            hasTreeRight = Random.nextFloat() < 0.42f,
            bystanderLeftIdx = if (Random.nextFloat() < 0.45f) Random.nextInt(4) else -1,
            bystanderRightIdx = if (Random.nextFloat() < 0.45f) Random.nextInt(4) else -1,
            hasOverheadBeam = Random.nextFloat() < 0.40f
        )
    }

    private fun scrollShacks(dz: Float) {
        shacks.forEach { it.z += dz }
        if (shacks.isNotEmpty() && shacks.first().z > 12f) {
            shacks.removeAt(0)
            val tail = shacks.last()
            val len = Random.nextFloat() * 2.2f + 5.0f
            shacks.add(makeShack(tail.z - tail.length * 0.5f - len * 0.5f - 0.3f, len))
        }
    }

    // --- 3D SCENE DRAWING ---

    private fun drawSunsetBackdrop() {
        GLES20.glUniform1f(uFogDist, 999f)
        GLES20.glDepthMask(false)

        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, 0f, 20f, -92f)
        Matrix.rotateM(modelM, 0, 90f, 1f, 0f, 0f)
        Matrix.scaleM(modelM, 0, 155f, 1f, 60f)
        drawMesh(planeMesh, texSky, 1.32f, 1.32f, 1.32f, 1f)

        GLES20.glDepthMask(true)
    }

    private fun drawRoadAndMud() {
        val tileLen = 10f
        val offset = worldScroll % tileLen
        for (i in -1..8) {
            val zc = -i * tileLen + offset
            val roadTex = if (i % 3 == 0) texRoadMud else texRoad1
            drawPlane(0f, 0f, zc, 13.5f, tileLen, roadTex, 1f, 1f, 1f, 1f)
        }
        for (lane in -1..1) {
            drawPlane(lane * laneWidth, 0.01f, -35f, 0.72f, 86f, texRoad1, 0.80f, 0.74f, 0.70f, 0.35f)
        }
    }

    private fun stallTex(kind: StallKind): Int = when (kind) {
        StallKind.WOOD_SHACK -> texPlank
        StallKind.MABATI_SHACK -> texMabati
        StallKind.MABATI2_SHACK -> texMabati2
        StallKind.ROLEX_STALL -> texRolexStall
        StallKind.SALOON -> texSaloon
        StallKind.BANANA_STALL -> texBananaStall
        StallKind.WALL_SHOP -> texWall
    }

    private fun drawShacksAndStreetLife() {
        shacks.forEach { s ->
            drawBox(-5.8f, s.leftHeight * 0.5f, s.z, 3.6f, s.leftHeight, s.length, 0f, 0f, 0f, stallTex(s.leftKind), 1f, 1f, 1f)
            drawBox(-5.2f, s.leftHeight + 0.12f, s.z, 4.4f, 0.16f, s.length + 0.35f, 0f, 0f, -11f, texMabati2, 1f, 0.92f, 0.88f)

            drawBox(5.8f, s.rightHeight * 0.5f, s.z, 3.6f, s.rightHeight, s.length, 0f, 0f, 0f, stallTex(s.rightKind), 1f, 1f, 1f)
            drawBox(5.2f, s.rightHeight + 0.12f, s.z, 4.4f, 0.16f, s.length + 0.35f, 0f, 0f, 11f, texMabati, 1f, 0.92f, 0.88f)

            if (s.hasOverheadBeam) {
                drawBox(0f, 4.75f, s.z, 8.2f, 0.08f, 0.55f, 0f, 0f, 0f, texMabati2, 0.78f, 0.72f, 0.68f)
            }

            if (s.hasUmbrellaLeft) drawMarketUmbrella(-3.3f, s.z, s.umbColorL)
            if (s.hasUmbrellaRight) drawMarketUmbrella(3.3f, s.z, s.umbColorR)

            if (s.hasBodaSignL) {
                drawQuad(-3.35f, 0f, s.z - 1.4f, 1.45f, 1.85f, 15f, texBodaStage)
            }
            if (s.hasParkedBodaL) {
                val bTex = if (s.bodaVariantL == 0) texBoda1 else texBoda2
                drawQuad(-3.3f, 0f, s.z + 1.1f, 1.8f, 1.35f, 25f, bTex)
            }
            if (s.hasParkedBodaR) {
                val bTex = if (s.bodaVariantR == 0) texBoda2 else texBoda1
                drawQuad(3.3f, 0f, s.z - 1.1f, 1.8f, 1.35f, -25f, bTex)
            }

            if (s.hasTreeLeft) drawBananaTree(-6.5f, s.leftHeight - 0.5f, s.z + 0.5f)
            if (s.hasTreeRight) drawBananaTree(6.5f, s.rightHeight - 0.5f, s.z - 0.5f)

            if (s.bystanderLeftIdx >= 0) {
                val h = if (s.bystanderLeftIdx == 2) 1.35f else 1.82f
                drawPlane(-3.35f, 0.02f, s.z - 0.6f, 0.9f, 0.9f, texWhite, 0f, 0f, 0f, 0.35f)
                drawQuad(-3.35f, 0f, s.z - 0.6f, 1.05f, h, 14f, bystanderTexs[s.bystanderLeftIdx])
            }
            if (s.bystanderRightIdx >= 0) {
                val h = if (s.bystanderRightIdx == 2) 1.35f else 1.82f
                drawPlane(3.35f, 0.02f, s.z + 0.6f, 0.9f, 0.9f, texWhite, 0f, 0f, 0f, 0.35f)
                drawQuad(3.35f, 0f, s.z + 0.6f, 1.05f, h, -14f, bystanderTexs[s.bystanderRightIdx])
            }
        }
    }

    private fun drawMarketUmbrella(x: Float, z: Float, colorIdx: Int) {
        drawCylinder(x, 1.3f, z, 0.09f, 2.6f, 0.09f, 0f, 0f, 0f, texWhite, 0.3f, 0.3f, 0.3f)
        val (r, g, b) = when (colorIdx) {
            0 -> Triple(0.95f, 0.25f, 0.2f)
            1 -> Triple(0.95f, 0.82f, 0.15f)
            else -> Triple(0.15f, 0.68f, 0.35f)
        }
        drawCylinder(x, 2.55f, z, 1.85f, 0.18f, 1.85f, 0f, 0f, 0f, texCloth, r, g, b)
        drawBox(x, 0.42f, z, 0.95f, 0.72f, 0.95f, 0f, 0f, 0f, texBananaStall, 1f, 1f, 1f)
    }

    private fun drawBananaTree(x: Float, yBase: Float, z: Float) {
        drawCylinder(x, yBase + 1.3f, z, 0.26f, 2.6f, 0.26f, 0f, 0f, 0f, texPlank, 0.75f, 0.68f, 0.52f)
        val sway = sin((worldScroll * 0.15f + z).toDouble()).toFloat() * 4f
        for (a in 0 until 5) {
            drawBox(x, yBase + 2.6f, z, 2.6f, 0.08f, 0.78f, 0f, a * 72f, 22f + sway, texLeaf, 0.9f, 1f, 0.85f)
        }
    }

    private fun drawObstacles3D() {
        obstacles.forEach { obs ->
            val x = obs.lane * laneWidth
            val z = obs.z
            when (obs.kind) {
                ObsKind.BARRIER_CUTOUT -> {
                    drawPlane(x, 0.02f, z, 1.6f, 0.8f, texWhite, 0f, 0f, 0f, 0.38f)
                    drawQuad(x, 0f, z, 1.85f, 1.15f, 0f, texBarrier1)
                }
                ObsKind.MABATI_CRATES -> {
                    drawBox(x, 0.65f, z, 1.65f, 0.92f, 0.16f, 0f, 0f, 0f, texMabati, 1f, 0.95f, 0.9f)
                    drawBox(x - 0.55f, 0.38f, z + 0.35f, 0.65f, 0.72f, 0.65f, 0f, 12f, 0f, texWoodCrate, 1f, 1f, 1f)
                    drawBox(x + 0.5f, 0.34f, z + 0.32f, 0.6f, 0.64f, 0.6f, 0f, -10f, 0f, texWoodCrate, 0.95f, 0.9f, 0.85f)
                }
                ObsKind.WHEELBARROW -> {
                    drawPlane(x, 0.02f, z, 1.5f, 1.1f, texWhite, 0f, 0f, 0f, 0.40f)
                    drawQuad(x, 0f, z, 1.65f, 1.12f, 0f, texWheelbarrow)
                }
                ObsKind.LAUNDRY_LINE -> {
                    drawCylinder(x - 0.85f, 1.25f, z, 0.11f, 2.5f, 0.11f, 0f, 0f, 0f, texPlank, 0.85f, 0.78f, 0.7f)
                    drawCylinder(x + 0.85f, 1.25f, z, 0.11f, 2.5f, 0.11f, 0f, 0f, 0f, texPlank, 0.85f, 0.78f, 0.7f)
                    drawBox(x, 2.25f, z, 1.8f, 0.05f, 0.05f, 0f, 0f, 0f, texWhite, 0.15f, 0.15f, 0.15f)
                    drawBox(x - 0.35f, 1.65f, z, 0.65f, 1.15f, 0.08f, 4f, 0f, 0f, texCloth, 0.95f, 0.3f, 0.3f)
                    drawBox(x + 0.35f, 1.68f, z, 0.65f, 1.1f, 0.08f, -4f, 0f, 0f, texCloth, 0.25f, 0.6f, 0.95f)
                }
                ObsKind.TRENCH -> {
                    drawPlane(x, 0.02f, z, 1.75f, 1.8f, texRoadMud, 0.55f, 0.45f, 0.40f, 0.95f)
                    drawBox(x + 0.35f, 0.07f, z, 0.45f, 0.08f, 1.9f, 0f, 5f, 0f, texPlank, 1f, 1f, 1f)
                }
                ObsKind.RAMP -> {
                    drawBox(x, 0.52f, z, 1.6f, 0.16f, 2.6f, -24f, 0f, 0f, texJumpover2, 1f, 0.95f, 0.88f)
                    drawBox(x, 0.32f, z - 0.9f, 1.5f, 0.64f, 0.2f, 0f, 0f, 0f, texWoodCrate, 0.9f, 0.85f, 0.8f)
                }
                ObsKind.WOODEN_BRIDGE -> {
                    drawBox(x, 1.32f, z, 1.75f, 0.18f, 6.8f, 0f, 0f, 0f, texPlank, 1f, 0.98f, 0.94f)
                    drawBox(x, 0.68f, z + 4.7f, 1.75f, 0.16f, 3.0f, 26f, 0f, 0f, texJumpover2, 1f, 0.95f, 0.9f)
                    drawBox(x, 0.68f, z - 4.7f, 1.75f, 0.16f, 3.0f, -26f, 0f, 0f, texJumpover2, 1f, 0.95f, 0.9f)
                    for (sz in listOf(-2.8f, 0f, 2.8f)) {
                        drawCylinder(x - 0.75f, 0.65f, z + sz, 0.16f, 1.3f, 0.16f, 0f, 0f, 0f, texPlank, 0.8f, 0.7f, 0.6f)
                        drawCylinder(x + 0.75f, 0.65f, z + sz, 0.16f, 1.3f, 0.16f, 0f, 0f, 0f, texPlank, 0.8f, 0.7f, 0.6f)
                    }
                }
                ObsKind.BODA -> {
                    val bTex = if (obs.variant == 0) texBoda1 else texBoda2
                    drawPlane(x, 0.02f, z, 1.3f, 1.6f, texWhite, 0f, 0f, 0f, 0.45f)
                    drawQuad(x, 0f, z, 1.6f, 1.35f, 12f, bTex)
                }
            }
        }
    }

    // --- 3D SHAPED PICKUPS & POWERUPS ---

    private fun drawCollectibles3D() {
        val spin = (worldScroll * 18f) % 360f
        collectibles.forEach { col ->
            val x = col.xOffset
            val y = col.yOffset + sin((worldScroll * 0.45f + col.z).toDouble()).toFloat() * 0.12f
            val z = col.z
            when (col.kind) {
                ColKind.COIN -> {
                    drawQuadCentered(x, y, z, 0.76f, 0.76f, spin, texCoin)
                }
                ColKind.ROLEX -> {
                    drawCylinder(x, y, z, 0.34f, 0.78f, 0.34f, 20f, spin, 72f, texGold, 0.95f, 0.72f, 0.25f)
                    drawSphere(x + 0.28f, y + 0.05f, z, 0.20f, 0.20f, 0.20f, texLeaf, 0.3f, 0.85f, 0.35f)
                }
                ColKind.HELMET -> {
                    drawSphere(x, y + 0.04f, z, 0.56f, 0.52f, 0.58f, texWhite, 0.10f, 0.58f, 0.95f)
                    drawBox(x, y - 0.04f, z + 0.24f, 0.44f, 0.16f, 0.16f, 0f, spin, 0f, texWhite, 0.95f, 0.95f, 0.98f)
                }
                ColKind.MAGNET -> {
                    drawBox(x - 0.22f, y + 0.06f, z, 0.14f, 0.48f, 0.14f, 0f, spin, 0f, texWhite, 0.92f, 0.15f, 0.15f)
                    drawBox(x + 0.22f, y + 0.06f, z, 0.14f, 0.48f, 0.14f, 0f, spin, 0f, texWhite, 0.92f, 0.15f, 0.15f)
                    drawBox(x, y - 0.16f, z, 0.58f, 0.14f, 0.14f, 0f, spin, 0f, texWhite, 0.92f, 0.15f, 0.15f)
                    drawBox(x - 0.22f, y + 0.28f, z, 0.15f, 0.14f, 0.15f, 0f, spin, 0f, texWhite, 0.90f, 0.92f, 0.95f)
                    drawBox(x + 0.22f, y + 0.28f, z, 0.15f, 0.14f, 0.15f, 0f, spin, 0f, texWhite, 0.90f, 0.92f, 0.95f)
                }
                ColKind.BODA_RIDE -> {
                    drawQuadCentered(x, y, z, 1.05f, 0.85f, sin(spin * 0.04f) * 20f, texBoda1)
                    drawPlane(x, y - 0.45f, z, 0.95f, 0.95f, texGold, 1f, 0.85f, 0.15f, 0.55f)
                }
                ColKind.DOUBLE_MULT -> {
                    drawBox(x, y, z, 0.44f, 0.44f, 0.44f, 45f, spin, 45f, texGold, 0.25f, 0.95f, 0.65f)
                    drawBox(x, y, z, 0.44f, 0.44f, 0.44f, 0f, spin + 45f, 45f, texGold, 1.0f, 0.90f, 0.20f)
                }
            }
        }
    }

    // --- IMPROVED 3D RUNNER & AGGRESSIVE THUGS ---

    private fun drawThugs3D() {
        val trailZ = if (bodaRideTimer > 0f) 6.5f else 0.78f + (hud.thugLead / 100f) * 3.85f
        val close = hud.thugLead < 42f
        drawHumanRunner(
            x = playerX - 0.90f, y = 0f, z = trailZ,
            phase = runAnim + 0.6f, isJumping = false, isSliding = false, lean = 0f,
            torsoTex = texThugHoodie, torsoR = 1f, torsoG = 1f, torsoB = 1f,
            shortsR = 0.16f, shortsG = 0.18f, shortsB = 0.25f,
            hasBeanie = true, reachForward = close, hasShield = false
        )
        drawHumanRunner(
            x = playerX + 0.90f, y = 0f, z = trailZ + 0.35f,
            phase = runAnim + 2.1f, isJumping = false, isSliding = false, lean = 0f,
            torsoTex = texThugHoodie, torsoR = 0.82f, torsoG = 0.72f, torsoB = 0.68f,
            shortsR = 0.14f, shortsG = 0.14f, shortsB = 0.16f,
            hasBeanie = true, reachForward = close, hasShield = false
        )
    }

    private fun drawRunner3D() {
        val floorY = currentFloorY()
        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val isJumping = playerY > floorY + 0.25f
        val targetX = playerLane * laneWidth
        val lean = ((targetX - playerX) * -12f).coerceIn(-22f, 22f)
        val hurtFlash = stumbleTimer > 0f && ((stumbleTimer * 12f).toInt() % 2 == 0)

        val jerseyTex = if (shop.selectedSkin == 0) texRunnerUganda else altSkinTexs[(shop.selectedSkin - 1).coerceIn(0, 3)]

        if (bodaRideTimer > 0f) {
            drawPlane(playerX, playerY + 0.02f, 0f, 1.3f, 1.6f, texWhite, 0f, 0f, 0f, 0.45f)
            drawQuad(playerX, playerY, 0.15f, 1.5f, 1.25f, lean * 0.8f, texBoda1)
            drawHumanRunner(
                x = playerX, y = playerY + 0.55f, z = 0.12f,
                phase = 0f, isJumping = false, isSliding = false, lean = lean,
                torsoTex = jerseyTex, torsoR = 1f, torsoG = 1f, torsoB = 1f,
                shortsR = 0.12f, shortsG = 0.14f, shortsB = 0.18f,
                hasBeanie = true, reachForward = true, hasShield = true
            )
            return
        }

        drawHumanRunner(
            x = playerX, y = playerY, z = 0f,
            phase = runAnim, isJumping = isJumping, isSliding = isSliding, lean = lean,
            torsoTex = jerseyTex,
            torsoR = 1f,
            torsoG = if (hurtFlash) 0.45f else 1f,
            torsoB = if (hurtFlash) 0.45f else 1f,
            shortsR = 0.12f, shortsG = 0.14f, shortsB = 0.18f,
            hasBeanie = false, reachForward = false, hasShield = shieldTimer > 0f
        )
    }

    private fun drawHumanRunner(
        x: Float, y: Float, z: Float,
        phase: Float, isJumping: Boolean, isSliding: Boolean, lean: Float,
        torsoTex: Int, torsoR: Float, torsoG: Float, torsoB: Float,
        shortsR: Float, shortsG: Float, shortsB: Float,
        hasBeanie: Boolean, reachForward: Boolean, hasShield: Boolean
    ) {
        drawPlane(x, y + 0.02f, z, 0.95f, 0.95f, texWhite, 0f, 0f, 0f, 0.42f)
        val skinR = 0.34f; val skinG = 0.20f; val skinB = 0.13f

        if (isSliding) {
            drawTorso(x, y + 0.30f, z, 0.50f, 0.88f, 0.34f, 74f, lean, torsoTex, torsoR, torsoG, torsoB)
            drawSphere(x, y + 0.48f, z + 0.48f, 0.31f, 0.34f, 0.31f, texWhite, skinR, skinG, skinB)
            drawJointedLimb(x - 0.14f, y + 0.22f, z - 0.3f, 0.15f, 0.65f, 0.15f, 84f, shortsR, shortsG, shortsB)
            drawJointedLimb(x + 0.14f, y + 0.22f, z - 0.3f, 0.15f, 0.65f, 0.15f, 80f, shortsR, shortsG, shortsB)
            return
        }

        val degToRad = (PI / 180.0).toFloat()
        val bob = if (isJumping) 0.06f else abs(cos(phase.toDouble())).toFloat() * 0.11f
        val hipSwing = if (isJumping) 52f else sin(phase.toDouble()).toFloat() * 50f

        for (side in listOf(-1f, 1f)) {
            val angle1 = when {
                isJumping && side < 0f -> 64f
                isJumping && side > 0f -> -38f
                side < 0f -> hipSwing
                else -> -hipSwing
            }
            val kneeBend = if (isJumping && side < 0f) 78f else (28f - angle1 * 0.55f).coerceIn(10f, 72f)
            val angle2 = angle1 - kneeBend

            val hipX = x + side * 0.14f
            val hipY = y + 0.88f + bob
            val thighLen = 0.45f
            val shinLen = 0.43f

            drawJointedLimb(hipX, hipY, z, 0.19f, thighLen, 0.19f, angle1, shortsR, shortsG, shortsB)
            val kneeY = hipY - thighLen * cos(angle1 * degToRad)
            val kneeZ = z - thighLen * sin(angle1 * degToRad)

            drawJointedLimb(hipX, kneeY, kneeZ, 0.14f, shinLen, 0.14f, angle2, skinR, skinG, skinB)
            val footY = kneeY - shinLen * cos(angle2 * degToRad)
            val footZ = kneeZ - shinLen * sin(angle2 * degToRad)

            drawBox(hipX, footY + 0.03f, footZ - 0.05f, 0.16f, 0.06f, 0.28f, angle2 * 0.25f, 0f, 0f, texWhite, 0.95f, 0.95f, 0.95f)
            drawBox(hipX, footY + 0.08f, footZ - 0.04f, 0.15f, 0.07f, 0.24f, angle2 * 0.25f, 0f, 0f, texWhite, 0.18f, 0.18f, 0.22f)
        }

        val forwardLean = if (isJumping) 22f else 15f
        drawTorso(x, y + 1.24f + bob, z, 0.50f, 0.68f, 0.34f, forwardLean, lean, torsoTex, torsoR, torsoG, torsoB)
        drawCylinder(x, y + 1.60f + bob, z - 0.04f, 0.15f, 0.14f, 0.15f, forwardLean, 0f, 0f, texWhite, skinR, skinG, skinB)

        for (side in listOf(-1f, 1f)) {
            val armAngle1 = when {
                reachForward -> 65f + sin((phase + side).toDouble()).toFloat() * 14f
                isJumping -> if (side < 0f) 42f else -36f
                side < 0f -> -hipSwing * 0.88f
                else -> hipSwing * 0.88f
            }
            val armAngle2 = if (reachForward) armAngle1 + 15f else armAngle1 + 52f
            val shX = x + side * 0.31f
            val shY = y + 1.50f + bob
            val upperLen = 0.30f
            val foreLen = 0.28f

            drawJointedLimb(shX, shY, z, 0.14f, upperLen, 0.14f, armAngle1, skinR, skinG, skinB)
            val elbY = shY - upperLen * cos(armAngle1 * degToRad)
            val elbZ = z - upperLen * sin(armAngle1 * degToRad)
            drawJointedLimb(shX, elbY, elbZ, 0.11f, foreLen, 0.11f, armAngle2, skinR, skinG, skinB)
        }

        drawSphere(x, y + 1.79f + bob, z - 0.06f, 0.31f, 0.35f, 0.32f, texWhite, skinR, skinG, skinB)
        if (hasBeanie) {
            drawSphere(x, y + 1.87f + bob, z - 0.04f, 0.33f, 0.26f, 0.34f, texWhite, 0.12f, 0.12f, 0.15f)
        } else {
            drawSphere(x, y + 1.86f + bob, z - 0.04f, 0.32f, 0.22f, 0.33f, texWhite, 0.07f, 0.05f, 0.04f)
        }

        if (hasShield) {
            drawPlane(x, y + 1.0f, z - 0.2f, 1.7f, 1.7f, texWhite, 0.2f, 0.7f, 1.0f, 0.28f)
        }
    }

    private fun drawTorso(
        x: Float, y: Float, z: Float,
        sx: Float, sy: Float, sz: Float,
        rx: Float, rz: Float, texId: Int, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        if (rx != 0f) Matrix.rotateM(modelM, 0, rx, 1f, 0f, 0f)
        if (rz != 0f) Matrix.rotateM(modelM, 0, rz, 0f, 0f, 1f)
        Matrix.scaleM(modelM, 0, sx, sy, sz)
        drawMesh(torsoMesh, texId, r, g, b, 1f)
    }

    private fun drawJointedLimb(
        pivotX: Float, pivotY: Float, pivotZ: Float,
        w: Float, h: Float, d: Float,
        angleX: Float, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, pivotX, pivotY, pivotZ)
        Matrix.rotateM(modelM, 0, angleX, 1f, 0f, 0f)
        Matrix.translateM(modelM, 0, 0f, -h * 0.5f, 0f)
        Matrix.scaleM(modelM, 0, w, h, d)
        drawMesh(limbMesh, texWhite, r, g, b, 1f)
    }

    // --- PRIMITIVE DRAW HELPERS ---

    private fun drawBox(
        x: Float, y: Float, z: Float,
        sx: Float, sy: Float, sz: Float,
        rx: Float, ry: Float, rz: Float,
        texId: Int, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        if (ry != 0f) Matrix.rotateM(modelM, 0, ry, 0f, 1f, 0f)
        if (rx != 0f) Matrix.rotateM(modelM, 0, rx, 1f, 0f, 0f)
        if (rz != 0f) Matrix.rotateM(modelM, 0, rz, 0f, 0f, 1f)
        Matrix.scaleM(modelM, 0, sx, sy, sz)
        drawMesh(boxMesh, texId, r, g, b, 1f)
    }

    private fun drawCylinder(
        x: Float, y: Float, z: Float,
        sx: Float, sy: Float, sz: Float,
        rx: Float, ry: Float, rz: Float,
        texId: Int, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        if (ry != 0f) Matrix.rotateM(modelM, 0, ry, 0f, 1f, 0f)
        if (rx != 0f) Matrix.rotateM(modelM, 0, rx, 1f, 0f, 0f)
        if (rz != 0f) Matrix.rotateM(modelM, 0, rz, 0f, 0f, 1f)
        Matrix.scaleM(modelM, 0, sx, sy, sz)
        drawMesh(cylMesh, texId, r, g, b, 1f)
    }

    private fun drawSphere(
        x: Float, y: Float, z: Float,
        sx: Float, sy: Float, sz: Float,
        texId: Int, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        Matrix.scaleM(modelM, 0, sx, sy, sz)
        drawMesh(sphereMesh, texId, r, g, b, 1f)
    }

    private fun drawPlane(
        x: Float, y: Float, z: Float,
        sx: Float, sz: Float,
        texId: Int, r: Float, g: Float, b: Float, alpha: Float
    ) {
        if (alpha < 0.99f) GLES20.glDepthMask(false)
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        Matrix.scaleM(modelM, 0, sx, 1f, sz)
        drawMesh(planeMesh, texId, r, g, b, alpha)
        if (alpha < 0.99f) GLES20.glDepthMask(true)
    }

    private fun drawQuad(x: Float, yBottom: Float, z: Float, w: Float, h: Float, ry: Float, texId: Int) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, yBottom, z)
        if (ry != 0f) Matrix.rotateM(modelM, 0, ry, 0f, 1f, 0f)
        Matrix.scaleM(modelM, 0, w, h, 1f)
        drawMesh(quadMesh, texId, 1.15f, 1.15f, 1.15f, 1f)
    }

    private fun drawQuadCentered(x: Float, yCenter: Float, z: Float, w: Float, h: Float, ry: Float, texId: Int) {
        drawQuad(x, yCenter - h * 0.5f, z, w, h, ry, texId)
    }

    private fun drawMesh(mesh: Mesh3D, texId: Int, r: Float, g: Float, b: Float, a: Float) {
        Matrix.multiplyMM(mvpM, 0, vpM, 0, modelM, 0)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpM, 0)
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelM, 0)
        GLES20.glUniform4f(uTint, r, g, b, a)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.vboId)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 32, 0)
        GLES20.glEnableVertexAttribArray(aNorm)
        GLES20.glVertexAttribPointer(aNorm, 3, GLES20.GL_FLOAT, false, 32, 12)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 32, 24)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertexCount)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    // --- SMART ASSET SCANNER & LOW-RAM TEXTURE LOADER ---

    private fun indexAssets() {
        val list = try {
            context.assets.list("")?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        assetNamesLower = list.associateBy { it.lowercase(Locale.US) }
    }

    private fun resolveAssetFilename(vararg prefixes: String): String? {
        for (p in prefixes) {
            val lp = p.lowercase(Locale.US)
            assetNamesLower[lp]?.let { return it }
            for (ext in listOf(".webp", ".png", ".jpg")) {
                assetNamesLower["$lp$ext"]?.let { return it }
            }
            val match = assetNamesLower.entries.firstOrNull { it.key.startsWith(lp) }
            if (match != null) return match.value
        }
        return null
    }

    private fun initTextures() {
        texWhite = makeTex { c, _ -> c.drawColor(android.graphics.Color.WHITE) }

        texSky = loadSmartTex(listOf("kampalasky", "sky_kampala"), clampToEdge = true) { c, p ->
            p.shader = LinearGradient(
                0f, 0f, 0f, 256f,
                intArrayOf(
                    android.graphics.Color.rgb(74, 140, 195),
                    android.graphics.Color.rgb(245, 188, 108),
                    android.graphics.Color.rgb(252, 222, 165)
                ),
                null, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, 256f, 256f, p)
        }

        texRoad1 = loadSmartTex(listOf("murramroad", "road_murram")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(165, 94, 52))
            repeat(400) {
                p.color = android.graphics.Color.rgb(130, 70, 38)
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, 4f, p)
            }
        }
        texRoadMud = loadSmartTex(listOf("murramroad2")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(108, 64, 38))
            p.color = android.graphics.Color.rgb(74, 48, 30)
            c.drawOval(RectF(40f, 40f, 210f, 210f), p)
        }

        texMabati = loadSmartTex(listOf("mabati.webp", "mabati")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(138, 124, 116))
            for (x in 0 until 256 step 16) {
                p.color = android.graphics.Color.rgb(88, 72, 64)
                c.drawRect(x.toFloat(), 0f, x + 6f, 256f, p)
            }
        }
        texMabati2 = loadSmartTex(listOf("mabati2")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(148, 110, 92))
            for (x in 0 until 256 step 16) {
                p.color = android.graphics.Color.rgb(98, 64, 48)
                c.drawRect(x.toFloat(), 0f, x + 6f, 256f, p)
            }
        }
        texPlank = loadSmartTex(listOf("plank", "wood_planks")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(122, 84, 54))
            for (x in 0 until 256 step 32) {
                p.color = android.graphics.Color.rgb(72, 46, 28)
                c.drawRect(x.toFloat(), 0f, x + 4f, 256f, p)
            }
        }
        texWoodCrate = loadSmartTex(listOf("woodcrate", "crate_wood")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(172, 124, 72))
            p.color = android.graphics.Color.rgb(92, 62, 32)
            p.style = Paint.Style.STROKE; p.strokeWidth = 14f
            c.drawRect(7f, 7f, 249f, 249f, p)
        }
        texJumpover2 = loadSmartTex(listOf("jumpover2")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(138, 96, 58))
            for (y in 0 until 256 step 32) {
                p.color = android.graphics.Color.rgb(80, 52, 30)
                c.drawRect(0f, y.toFloat(), 256f, y + 5f, p)
            }
        }
        texWall = loadSmartTex(listOf("wall")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(162, 146, 128))
            p.color = android.graphics.Color.rgb(132, 92, 74)
            c.drawRect(20f, 40f, 120f, 110f, p)
        }
        texSaloon = loadSmartTex(listOf("saloon")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(34, 98, 152))
            p.color = android.graphics.Color.WHITE; p.textSize = 36f; p.isFakeBoldText = true; p.textAlign = Paint.Align.CENTER
            c.drawText("SALOON", 128f, 90f, p)
        }
        texRolexStall = loadSmartTex(listOf("rolexstall", "kiosk_rolex")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(252, 208, 36))
            p.color = android.graphics.Color.rgb(24, 24, 24); p.textSize = 32f; p.isFakeBoldText = true; p.textAlign = Paint.Align.CENTER
            c.drawText("ROLEX & CHIPS", 128f, 116f, p)
        }
        texBananaStall = loadSmartTex(listOf("bananastall")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(112, 82, 42))
            p.color = android.graphics.Color.rgb(86, 168, 42)
            c.drawCircle(128f, 128f, 70f, p)
        }
        texMobileMoney = loadSmartTex(listOf("kiosk_mobile_money")) { c, p ->
            c.drawColor(android.graphics.Color.rgb(245, 198, 22))
            p.color = android.graphics.Color.rgb(18, 74, 145)
            c.drawRect(0f, 0f, 256f, 40f, p)
        }

        texCoin = loadSmartTex(listOf("coin"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.TRANSPARENT)
            p.color = android.graphics.Color.rgb(255, 215, 40)
            c.drawCircle(128f, 128f, 116f, p)
        }
        texBarrier1 = loadSmartTex(listOf("jumpover1"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.rgb(198, 40, 40))
            p.color = android.graphics.Color.WHITE
            c.drawRect(0f, 80f, 256f, 140f, p)
        }
        texWheelbarrow = loadSmartTex(listOf("kigaliw"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.TRANSPARENT)
            p.color = android.graphics.Color.rgb(120, 120, 120)
            c.drawRect(40f, 90f, 216f, 190f, p)
        }
        texBoda1 = loadSmartTex(listOf("bodaboda.png", "bodaboda"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.TRANSPARENT)
            p.color = android.graphics.Color.rgb(240, 195, 25)
            c.drawRect(30f, 90f, 226f, 190f, p)
        }
        texBoda2 = loadSmartTex(listOf("bodaboda2"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.TRANSPARENT)
            p.color = android.graphics.Color.rgb(200, 38, 38)
            c.drawRect(30f, 90f, 226f, 190f, p)
        }
        texBodaStage = loadSmartTex(listOf("bodasta"), clampToEdge = true) { c, p ->
            c.drawColor(android.graphics.Color.rgb(92, 62, 34))
            p.color = android.graphics.Color.rgb(255, 205, 40); p.textSize = 36f; p.isFakeBoldText = true; p.textAlign = Paint.Align.CENTER
            c.drawText("BODA STAGE", 128f, 120f, p)
        }

        bystanderTexs[0] = loadSmartTex(listOf("man1"), clampToEdge = true) { c, p ->
            p.color = android.graphics.Color.rgb(190, 220, 30); c.drawRect(85f, 80f, 171f, 190f, p)
        }
        bystanderTexs[1] = loadSmartTex(listOf("man2"), clampToEdge = true) { c, p ->
            p.color = android.graphics.Color.rgb(130, 170, 220); c.drawRect(85f, 80f, 171f, 190f, p)
        }
        bystanderTexs[2] = loadSmartTex(listOf("man3"), clampToEdge = true) { c, p ->
            p.color = android.graphics.Color.rgb(210, 210, 210); c.drawRect(95f, 100f, 161f, 200f, p)
        }
        bystanderTexs[3] = loadSmartTex(listOf("woman1"), clampToEdge = true) { c, p ->
            p.color = android.graphics.Color.rgb(230, 120, 40); c.drawRect(80f, 80f, 176f, 240f, p)
        }

        texRunnerUganda = loadSmartTex(
            listOf("runner"),
            cropRect = RectF(0.60f, 0.36f, 0.87f, 0.78f)
        ) { c, p ->
            c.drawColor(android.graphics.Color.rgb(24, 24, 26))
            p.color = android.graphics.Color.rgb(210, 25, 25); c.drawRect(0f, 150f, 256f, 190f, p)
            p.color = android.graphics.Color.rgb(252, 205, 25); c.drawRect(0f, 190f, 256f, 225f, p)
            p.color = android.graphics.Color.WHITE; p.textSize = 40f; p.isFakeBoldText = true; p.textAlign = Paint.Align.CENTER
            c.drawText("UGANDA", 128f, 120f, p)
        }

        texThugHoodie = loadSmartTex(
            listOf("thug"),
            cropRect = RectF(0.15f, 0.42f, 0.39f, 0.76f)
        ) { c, p ->
            c.drawColor(android.graphics.Color.rgb(36, 36, 38))
            p.color = android.graphics.Color.rgb(22, 22, 24)
            for (y in 0 until 256 step 24) c.drawRect(0f, y.toFloat(), 256f, y + 4f, p)
        }

        altSkinTexs[0] = makeKlaJersey(android.graphics.Color.rgb(26, 138, 66), android.graphics.Color.rgb(255, 215, 40), "KLA")
        altSkinTexs[1] = makeKlaJersey(android.graphics.Color.rgb(198, 42, 38), android.graphics.Color.WHITE, "KLA")
        altSkinTexs[2] = makeKlaJersey(android.graphics.Color.rgb(28, 102, 184), android.graphics.Color.WHITE, "KLA")
        altSkinTexs[3] = makeKlaJersey(android.graphics.Color.rgb(205, 228, 28), android.graphics.Color.rgb(20, 20, 20), "BODA")

        texCloth = makeTex { c, p ->
            c.drawColor(android.graphics.Color.WHITE)
            p.color = android.graphics.Color.argb(45, 0, 0, 0)
            for (x in 0 until 256 step 28) c.drawRect(x.toFloat(), 0f, x + 10f, 256f, p)
        }
        texGold = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(255, 215, 40))
            p.color = android.graphics.Color.rgb(218, 145, 10)
            p.style = Paint.Style.STROKE; p.strokeWidth = 22f
            c.drawOval(RectF(20f, 20f, 236f, 236f), p)
        }
        texLeaf = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(54, 136, 46))
            p.color = android.graphics.Color.rgb(88, 172, 68)
            c.drawRect(0f, 118f, 256f, 138f, p)
        }
    }

    private fun makeKlaJersey(bg: Int, fg: Int, label: String): Int = makeTex { c, p ->
        c.drawColor(bg)
        p.color = fg; p.textSize = 48f; p.isFakeBoldText = true; p.textAlign = Paint.Align.CENTER
        c.drawText(label, 128f, 140f, p)
    }

    private fun loadSmartTex(
        prefixes: List<String>,
        clampToEdge: Boolean = false,
        cropRect: RectF? = null,
        fallback: (Canvas, Paint) -> Unit
    ): Int {
        val resolved = resolveAssetFilename(*prefixes.toTypedArray())
        val decoded = if (resolved != null) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.assets.open(resolved).use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.assets.open(resolved).use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        if (decoded != null) {
            var working = decoded
            if (cropRect != null) {
                val cx = (working.width * cropRect.left).toInt().coerceIn(0, working.width - 2)
                val cy = (working.height * cropRect.top).toInt().coerceIn(0, working.height - 2)
                val cw = (working.width * (cropRect.right - cropRect.left)).toInt().coerceIn(2, working.width - cx)
                val ch = (working.height * (cropRect.bottom - cropRect.top)).toInt().coerceIn(2, working.height - cy)
                working = Bitmap.createBitmap(working, cx, cy, cw, ch).also {
                    if (it != decoded) decoded.recycle()
                }
            }
            val scaled = if (working.width != 512 || working.height != 512) {
                Bitmap.createScaledBitmap(working, 512, 512, true).also { working.recycle() }
            } else {
                working
            }
            return uploadBitmapTex(scaled, clampToEdge)
        }
        return makeTex(clampToEdge, fallback)
    }

    private fun makeTex(clampToEdge: Boolean = false, drawFn: (Canvas, Paint) -> Unit): Int {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        drawFn(c, p)
        return uploadBitmapTex(bmp, clampToEdge)
    }

    private fun uploadBitmapTex(bmp: Bitmap, clampToEdge: Boolean): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        val wrapMode = if (clampToEdge) GLES20.GL_CLAMP_TO_EDGE else GLES20.GL_REPEAT
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrapMode)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrapMode)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
        return ids[0]
    }

    // --- 3D MESH BUILDERS ---

    private fun uploadVbo(data: FloatArray): Mesh3D {
        val buf = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(data).position(0)
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, buf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        return Mesh3D(ids[0], data.size / 8)
    }

    private fun createPlaneMesh(): Mesh3D = uploadVbo(
        floatArrayOf(
            -0.5f, 0f, -0.5f, 0f, 1f, 0f, 0f, 0f,
            -0.5f, 0f, 0.5f, 0f, 1f, 0f, 0f, 1f,
            0.5f, 0f, 0.5f, 0f, 1f, 0f, 1f, 1f,
            -0.5f, 0f, -0.5f, 0f, 1f, 0f, 0f, 0f,
            0.5f, 0f, 0.5f, 0f, 1f, 0f, 1f, 1f,
            0.5f, 0f, -0.5f, 0f, 1f, 0f, 1f, 0f
        )
    )

    private fun createVerticalQuadMesh(): Mesh3D = uploadVbo(
        floatArrayOf(
            -0.5f, 0f, 0f, 0f, 0f, 1f, 0f, 1f,
            0.5f, 0f, 0f, 0f, 0f, 1f, 1f, 1f,
            0.5f, 1f, 0f, 0f, 0f, 1f, 1f, 0f,
            -0.5f, 0f, 0f, 0f, 0f, 1f, 0f, 1f,
            0.5f, 1f, 0f, 0f, 0f, 1f, 1f, 0f,
            -0.5f, 1f, 0f, 0f, 0f, 1f, 0f, 0f
        )
    )

    private fun createDiscMesh(segments: Int): Mesh3D {
        val list = mutableListOf<Float>()
        for (i in 0 until segments) {
            val a1 = (i.toFloat() / segments) * (2f * PI).toFloat()
            val a2 = ((i + 1).toFloat() / segments) * (2f * PI).toFloat()
            val x1 = cos(a1) * 0.5f; val y1 = sin(a1) * 0.5f
            val x2 = cos(a2) * 0.5f; val y2 = sin(a2) * 0.5f
            list.addAll(listOf(0f, 0f, 0.1f, 0f, 0f, 1f, 0.5f, 0.5f))
            list.addAll(listOf(x1, y1, 0.1f, 0f, 0f, 1f, x1 + 0.5f, y1 + 0.5f))
            list.addAll(listOf(x2, y2, 0.1f, 0f, 0f, 1f, x2 + 0.5f, y2 + 0.5f))
            list.addAll(listOf(0f, 0f, -0.1f, 0f, 0f, -1f, 0.5f, 0.5f))
            list.addAll(listOf(x2, y2, -0.1f, 0f, 0f, -1f, x2 + 0.5f, y2 + 0.5f))
            list.addAll(listOf(x1, y1, -0.1f, 0f, 0f, -1f, x1 + 0.5f, y1 + 0.5f))
        }
        return uploadVbo(list.toFloatArray())
    }

    private fun createTaperedCylinderMesh(segments: Int, topScale: Float, botScale: Float): Mesh3D {
        val list = mutableListOf<Float>()
        val twoPi = (2.0 * PI).toFloat()
        val startOffset = (-PI / 2.0).toFloat()
        for (i in 0 until segments) {
            val u1 = i.toFloat() / segments
            val u2 = (i + 1).toFloat() / segments
            val a1 = u1 * twoPi + startOffset
            val a2 = u2 * twoPi + startOffset
            val nx1 = cos(a1); val nz1 = sin(a1)
            val nx2 = cos(a2); val nz2 = sin(a2)
            val tx1 = 0.5f * topScale * nx1; val tz1 = 0.5f * topScale * nz1
            val tx2 = 0.5f * topScale * nx2; val tz2 = 0.5f * topScale * nz2
            val bx1 = 0.5f * botScale * nx1; val bz1 = 0.5f * botScale * nz1
            val bx2 = 0.5f * botScale * nx2; val bz2 = 0.5f * botScale * nz2

            list.addAll(listOf(tx1, 0.5f, tz1, nx1, 0f, nz1, u1, 0f))
            list.addAll(listOf(bx1, -0.5f, bz1, nx1, 0f, nz1, u1, 1f))
            list.addAll(listOf(bx2, -0.5f, bz2, nx2, 0f, nz2, u2, 1f))
            list.addAll(listOf(tx1, 0.5f, tz1, nx1, 0f, nz1, u1, 0f))
            list.addAll(listOf(bx2, -0.5f, bz2, nx2, 0f, nz2, u2, 1f))
            list.addAll(listOf(tx2, 0.5f, tz2, nx2, 0f, nz2, u2, 0f))

            list.addAll(listOf(0f, 0.5f, 0f, 0f, 1f, 0f, 0.5f, 0.5f))
            list.addAll(listOf(tx1, 0.5f, tz1, 0f, 1f, 0f, u1, 0f))
            list.addAll(listOf(tx2, 0.5f, tz2, 0f, 1f, 0f, u2, 0f))

            list.addAll(listOf(0f, -0.5f, 0f, 0f, -1f, 0f, 0.5f, 0.5f))
            list.addAll(listOf(bx2, -0.5f, bz2, 0f, -1f, 0f, u2, 1f))
            list.addAll(listOf(bx1, -0.5f, bz1, 0f, -1f, 0f, u1, 1f))
        }
        return uploadVbo(list.toFloatArray())
    }

    private fun createSphereMesh(stacks: Int, slices: Int): Mesh3D {
        val list = mutableListOf<Float>()
        fun addV(phi: Float, theta: Float, u: Float, v: Float) {
            val nx = sin(phi) * cos(theta)
            val ny = cos(phi)
            val nz = sin(phi) * sin(theta)
            list.addAll(listOf(0.5f * nx, 0.5f * ny, 0.5f * nz, nx, ny, nz, u, v))
        }
        for (i in 0 until stacks) {
            val v1 = i.toFloat() / stacks
            val v2 = (i + 1).toFloat() / stacks
            val p1 = v1 * PI.toFloat()
            val p2 = v2 * PI.toFloat()
            for (j in 0 until slices) {
                val u1 = j.toFloat() / slices
                val u2 = (j + 1).toFloat() / slices
                val t1 = u1 * 2f * PI.toFloat()
                val t2 = u2 * 2f * PI.toFloat()
                addV(p1, t1, u1, v1); addV(p2, t1, u1, v2); addV(p2, t2, u2, v2)
                addV(p1, t1, u1, v1); addV(p2, t2, u2, v2); addV(p1, t2, u2, v1)
            }
        }
        return uploadVbo(list.toFloatArray())
    }

    private fun createBoxMesh(): Mesh3D = uploadVbo(
        floatArrayOf(
            -0.5f, -0.5f, 0.5f, 0f, 0f, 1f, 0f, 1f,
            0.5f, -0.5f, 0.5f, 0f, 0f, 1f, 1f, 1f,
            0.5f, 0.5f, 0.5f, 0f, 0f, 1f, 1f, 0f,
            -0.5f, -0.5f, 0.5f, 0f, 0f, 1f, 0f, 1f,
            0.5f, 0.5f, 0.5f, 0f, 0f, 1f, 1f, 0f,
            -0.5f, 0.5f, 0.5f, 0f, 0f, 1f, 0f, 0f,
            0.5f, -0.5f, -0.5f, 0f, 0f, -1f, 0f, 1f,
            -0.5f, -0.5f, -0.5f, 0f, 0f, -1f, 1f, 1f,
            -0.5f, 0.5f, -0.5f, 0f, 0f, -1f, 1f, 0f,
            0.5f, -0.5f, -0.5f, 0f, 0f, -1f, 0f, 1f,
            -0.5f, 0.5f, -0.5f, 0f, 0f, -1f, 1f, 0f,
            0.5f, 0.5f, -0.5f, 0f, 0f, -1f, 0f, 0f,
            -0.5f, -0.5f, -0.5f, -1f, 0f, 0f, 0f, 1f,
            -0.5f, -0.5f, 0.5f, -1f, 0f, 0f, 1f, 1f,
            -0.5f, 0.5f, 0.5f, -1f, 0f, 0f, 1f, 0f,
            -0.5f, -0.5f, -0.5f, -1f, 0f, 0f, 0f, 1f,
            -0.5f, 0.5f, 0.5f, -1f, 0f, 0f, 1f, 0f,
            -0.5f, 0.5f, -0.5f, -1f, 0f, 0f, 0f, 0f,
            0.5f, -0.5f, 0.5f, 1f, 0f, 0f, 0f, 1f,
            0.5f, -0.5f, -0.5f, 1f, 0f, 0f, 1f, 1f,
            0.5f, 0.5f, -0.5f, 1f, 0f, 0f, 1f, 0f,
            0.5f, -0.5f, 0.5f, 1f, 0f, 0f, 0f, 1f,
            0.5f, 0.5f, -0.5f, 1f, 0f, 0f, 1f, 0f,
            0.5f, 0.5f, 0.5f, 1f, 0f, 0f, 0f, 0f,
            -0.5f, 0.5f, 0.5f, 0f, 1f, 0f, 0f, 1f,
            0.5f, 0.5f, 0.5f, 0f, 1f, 0f, 1f, 1f,
            0.5f, 0.5f, -0.5f, 0f, 1f, 0f, 1f, 0f,
            -0.5f, 0.5f, 0.5f, 0f, 1f, 0f, 0f, 1f,
            0.5f, 0.5f, -0.5f, 0f, 1f, 0f, 1f, 0f,
            -0.5f, 0.5f, -0.5f, 0f, 1f, 0f, 0f, 0f,
            -0.5f, -0.5f, -0.5f, 0f, -1f, 0f, 0f, 1f,
            0.5f, -0.5f, -0.5f, 0f, -1f, 0f, 1f, 1f,
            0.5f, -0.5f, 0.5f, 0f, -1f, 0f, 1f, 0f,
            -0.5f, -0.5f, -0.5f, 0f, -1f, 0f, 0f, 1f,
            0.5f, -0.5f, 0.5f, 0f, -1f, 0f, 1f, 0f,
            -0.5f, -0.5f, 0.5f, 0f, -1f, 0f, 0f, 0f
        )
    )

    // --- GLSL ES 1.00 SHADERS ---

    private fun createShaderProgram(): Int {
        val vSrc = """
            uniform mat4 uMvpMatrix;
            uniform mat4 uModelMatrix;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            varying vec3 vNormal;
            varying float vDepth;
            void main() {
                vec4 viewPos = uMvpMatrix * vec4(aPosition, 1.0);
                gl_Position = viewPos;
                vTexCoord = aTexCoord;
                vNormal = normalize((uModelMatrix * vec4(aNormal, 0.0)).xyz);
                vDepth = viewPos.w;
            }
        """.trimIndent()

        val fSrc = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform vec4 uTint;
            uniform vec3 uFogColor;
            uniform float uFogDist;
            varying vec2 vTexCoord;
            varying vec3 vNormal;
            varying float vDepth;
            void main() {
                vec4 texCol = texture2D(uTexture, vTexCoord) * uTint;
                if (texCol.a < 0.18) discard;
                vec3 sunDir = normalize(vec3(0.45, 0.82, 0.35));
                float diff = max(dot(normalize(vNormal), sunDir), 0.0);
                vec3 lit = texCol.rgb * (0.54 + 0.54 * diff);
                float fogFactor = clamp((vDepth - 18.0) / uFogDist, 0.0, 0.90);
                vec3 finalCol = mix(lit, uFogColor, fogFactor);
                gl_FragColor = vec4(finalCol, texCol.a);
            }
        """.trimIndent()

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }
}
```

Once uploaded + committed, check **Actions** on GitHub for your new **`KampalaDash-APK`**!
