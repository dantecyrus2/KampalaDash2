package com.example.kampaladash

import android.content.Context
import android.graphics.Bitmap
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

// --- THREAD-SAFE BRIDGE BETWEEN COMPOSE HUD & OPENGL ENGINE ---

enum class Phase3D { MENU, PLAYING, PAUSED, GAME_OVER }
enum class InputCmd { LANE_LEFT, LANE_RIGHT, JUMP, SLIDE, START, PAUSE, RESUME }

class HudSnapshot {
    @Volatile var phase: Phase3D = Phase3D.MENU
    @Volatile var score: Int = 0
    @Volatile var coins: Int = 0
    @Volatile var distanceMeters: Int = 0
    @Volatile var multiplier: Int = 1
    @Volatile var thugLead: Float = 78f // 100 = safe, 0 = robbed
    @Volatile var highScore: Int = 0
    @Volatile var actionPrompt: String = ""
    @Volatile var statusText: String = ""
    @Volatile var deathReason: String = "Thugs cornered you in the alley!"
    @Volatile var bodaWarning: Boolean = false
    @Volatile var eventTickCoin: Int = 0
    @Volatile var eventTickHit: Int = 0
}

// --- COMPOSE HUD & GESTURE OVERLAY ---

@Composable
fun Kampala3DGameScreen(onAttachGlView: (GLSurfaceView) -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { context.getSharedPreferences("kampala3d_prefs", Context.MODE_PRIVATE) }

    val hud = remember {
        HudSnapshot().apply { highScore = prefs.getInt("best_score", 0) }
    }
    val inputQueue = remember { ConcurrentLinkedQueue<InputCmd>() }
    val renderer = remember { Kampala3DRenderer(hud, inputQueue) }

    var phase by remember { mutableStateOf(Phase3D.MENU) }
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

    LaunchedEffect(Unit) {
        var lastCoinTick = 0
        var lastHitTick = 0
        while (true) {
            phase = hud.phase
            score = hud.score
            coins = hud.coins
            meters = hud.distanceMeters
            multiplier = hud.multiplier
            thugLead = hud.thugLead
            actionPrompt = hud.actionPrompt
            statusText = hud.statusText
            deathReason = hud.deathReason
            bodaWarning = hud.bodaWarning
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

        if (phase == Phase3D.PLAYING || phase == Phase3D.PAUSED) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                // TOP-LEFT: Multiplier Badge + Escape Bar
                Row(
                    modifier = Modifier.align(Alignment.TopStart),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .background(Color(0xFFE65100), CircleShape)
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

                // TOP-CENTER: Distance
                Column(
                    modifier = Modifier.align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val zoneProgress = (meters % 500) / 500f
                    LinearProgressIndicator(
                        progress = { zoneProgress.coerceIn(0.03f, 1f) },
                        modifier = Modifier
                            .width(160.dp)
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

                // ACTION PROMPT
                if (actionPrompt.isNotEmpty()) {
                    Text(
                        text = actionPrompt,
                        color = Color(0xFFFFEB3B),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp,
                        style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 5f)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 44.dp)
                    )
                }

                // DANGER BANNER
                if (thugLead < 42f) {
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

        // MENU / PAUSE / GAME OVER
        if (phase != Phase3D.PLAYING) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000)),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .widthIn(max = 430.dp)
                        .padding(16.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE241810))
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "KAMPALA DASH 3D"
                                Phase3D.PAUSED -> "PAUSED"
                                Phase3D.GAME_OVER -> "ROBBED!"
                                else -> ""
                            },
                            color = Color(0xFFFFCA28),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 26.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "Outrun the Thugs Across Kampala"
                                Phase3D.PAUSED -> "Distance: %,dm  •  Coins: %,d".format(meters, coins)
                                Phase3D.GAME_OVER -> deathReason
                                else -> ""
                            },
                            color = Color(0xFFFFAB91),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = when (phase) {
                                Phase3D.MENU -> "• SWIPE LEFT / RIGHT to switch lanes\n" +
                                        "• SWIPE UP or TAP to jump crates & barriers\n" +
                                        "• SWIPE DOWN to slide under laundry lines\n" +
                                        "• Hit WOODEN RAMPS & BRIDGES for coin trails!"
                                Phase3D.PAUSED -> "Catch your breath—thugs are right behind you!"
                                Phase3D.GAME_OVER -> "Score: %,d  •  Distance: %,dm\nCoins: %,d".format(score, meters, coins)
                                else -> ""
                            },
                            color = Color(0xFFEDE0D4),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Best Score: %,d".format(highScore),
                            color = Color(0xFF81C784),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = {
                                inputQueue.add(
                                    if (phase == Phase3D.PAUSED) InputCmd.RESUME else InputCmd.START
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = when (phase) {
                                    Phase3D.PAUSED -> "RESUME RUN"
                                    Phase3D.GAME_OVER -> "RUN AGAIN"
                                    else -> "START RUNNING"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

// --- 3D GAME TYPES ---

enum class ObsKind {
    MABATI_CRATES,   // Mabati barrier + crates
    LAUNDRY_LINE,    // Hanging clothes
    WHEELBARROW,     // Ekigaali with jerrycans
    TRENCH,          // Mud trench
    WOODEN_BRIDGE,   // Elevated boardwalk
    RAMP,            // Launch ramp
    BODA             // Speeding motorcycle
}

enum class ColKind { COIN, ROLEX, HELMET }

data class Obs3D(
    var z: Float,
    var lane: Int,
    val kind: ObsKind,
    val extraSpeed: Float = 0f,
    var hit: Boolean = false
)

data class Col3D(
    var z: Float,
    val lane: Int,
    val yOffset: Float,
    val kind: ColKind,
    var collected: Boolean = false
)

enum class StallKind { WOOD_SHACK, MABATI_SHACK, MOBILE_MONEY, ROLEX_STALL, SALOON, BRICK_SHOP }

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
    val hasTreeLeft: Boolean,
    val hasTreeRight: Boolean,
    val hasBystanderLeft: Boolean,
    val hasBystanderRight: Boolean,
    val hasOverheadBeam: Boolean,
    val hasHangingWires: Boolean = false
)

class Mesh3D(val vboId: Int, val vertexCount: Int)

// --- OPENGL ES 2.0 3D ENGINE ---

class Kampala3DRenderer(
    private val hud: HudSnapshot,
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
    private lateinit var discMesh: Mesh3D

    // Procedural textures (replace later with real bitmaps from assets for photorealism)
    private var texDirt = 0
    private var texMabati = 0
    private var texWood = 0
    private var texMobileMoney = 0
    private var texRolexSign = 0
    private var texSaloon = 0
    private var texPlaster = 0
    private var texCrate = 0
    private var texCloth = 0
    private var texGold = 0
    private var texLeaf = 0
    private var texSky = 0
    private var texKlaJersey = 0
    private var texWhite = 0
    private var texRusty = 0
    private var texMud = 0

    private val projM = FloatArray(16)
    private val viewM = FloatArray(16)
    private val vpM = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mvpM = FloatArray(16)

    private val laneWidth = 2.05f
    private var speed = 15.5f
    private var distance = 0f
    private var worldScroll = 0f
    private var playerLane = 0
    private var playerX = 0f
    private var playerY = 0f
    private var playerVy = 0f
    private var slideTimer = 0f
    private var shieldTimer = 0f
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
    private var dangerPulse = 0f

    private val obstacles = mutableListOf<Obs3D>()
    private val collectibles = mutableListOf<Col3D>()
    private val shacks = mutableListOf<ShackBlock>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.82f, 0.68f, 0.52f, 1f)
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
        discMesh = createDiscMesh(16)

        initProceduralTextures()
        initShacks()
        lastTimeNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / max(1, height).toFloat()
        Matrix.perspectiveM(projM, 0, 56f, aspect, 0.25f, 120f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = ((now - lastTimeNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastTimeNs = now

        processInputs()
        if (hud.phase == Phase3D.PLAYING) {
            updatePhysics(dt)
            dangerPulse += dt * 3.5f
        } else if (hud.phase == Phase3D.MENU) {
            worldScroll += 3.2f * dt
            runAnim += 2.4f * dt
            scrollShacks(3.2f * dt)
        }

        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        // Stronger camera shake + tighter framing when chased hard
        val threat = (1f - hud.thugLead / 100f).coerceIn(0f, 1f)
        val sx = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.16f else 0f
        val sy = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.16f else 0f
        val camX = playerX * 0.75f + sx
        val camY = 2.85f + playerY * 0.6f + sy - threat * 0.35f
        val camZ = 5.2f - threat * 0.8f
        Matrix.setLookAtM(
            viewM, 0,
            camX, camY, camZ,
            playerX * 0.25f, 1.25f + playerY * 0.35f, -11.5f,
            0f, 1f, 0f
        )
        Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0)

        drawSunsetAndKampalaSkyline()

        // Warmer, denser fog for dusty Kampala afternoon feel
        GLES20.glUniform3f(uFogColor, 0.88f, 0.76f, 0.58f)
        GLES20.glUniform1f(uFogDist, 68f - threat * 12f)

        drawRoadAndPuddles()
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
                    if (hud.phase == Phase3D.PLAYING && playerVy <= 0.1f && playerY <= currentFloorY() + 0.18f) {
                        slideTimer = 0f
                        playerVy = 12.2f
                    }
                }
                InputCmd.SLIDE -> {
                    if (hud.phase == Phase3D.PLAYING) {
                        if (playerY > currentFloorY() + 0.15f) playerVy = min(playerVy, -16f)
                        slideTimer = 0.68f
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
                if (abs(playerX - bx) < 1.05f && abs(obs.z) < 6.2f) {
                    val deckY = when {
                        obs.z < -3.5f -> ((obs.z + 6.2f) / 2.7f).coerceIn(0f, 1f) * 1.38f
                        obs.z > 3.5f -> ((6.2f - obs.z) / 2.7f).coerceIn(0f, 1f) * 1.38f
                        else -> 1.38f
                    }
                    if (playerY >= deckY - 0.55f) floor = max(floor, deckY)
                }
            }
        }
        return floor
    }

    private fun startNewRun() {
        speed = 15.8f
        distance = 0f
        worldScroll = 0f
        playerLane = 0
        playerX = 0f
        playerY = 0f
        playerVy = 0f
        slideTimer = 0f
        shieldTimer = 0f
        stumbleTimer = 0f
        shake = 0f
        bodaWarnTimer = 0f
        pendingBoda = false
        obsSpawnTimer = 0.85f
        colSpawnTimer = 0.45f
        obstacles.clear()
        collectibles.clear()
        initShacks()

        hud.score = 0
        hud.coins = 0
        hud.distanceMeters = 0
        hud.multiplier = 1
        hud.thugLead = 78f
        hud.bodaWarning = false
        hud.actionPrompt = ""
        hud.statusText = "RUN! DODGE THROUGH THE MARKET!"
        statusTimer = 2.2f
        hud.phase = Phase3D.PLAYING
    }

    private fun updatePhysics(dt: Float) {
        val activeSpeed = speed * (if (stumbleTimer > 0f) 0.68f else 1f) * (if (shieldTimer > 0f) 1.28f else 1f)
        distance += activeSpeed * dt
        worldScroll += activeSpeed * dt
        speed = min(32.5f, 15.8f + distance * 0.015f)
        runAnim += dt * (activeSpeed * 0.62f)

        hud.distanceMeters = (distance * 1.45f).toInt()
        hud.multiplier = 1 + (hud.coins / 18).coerceAtMost(6)
        hud.score = (distance * 16f).toInt() + hud.coins * 55 * hud.multiplier

        val targetX = playerLane * laneWidth
        playerX += (targetX - playerX) * min(1f, dt * 15f)

        val floorY = currentFloorY()
        playerVy -= 32f * dt
        playerY += playerVy * dt
        if (playerY <= floorY) {
            playerY = floorY
            playerVy = 0f
        }

        if (slideTimer > 0f) slideTimer = max(0f, slideTimer - dt)
        if (shieldTimer > 0f) shieldTimer = max(0f, shieldTimer - dt)
        if (stumbleTimer > 0f) {
            stumbleTimer = max(0f, stumbleTimer - dt)
        } else {
            // Recover slower when already low on lead
            val recover = if (hud.thugLead < 40f) 1.6f else 2.6f
            hud.thugLead = min(100f, hud.thugLead + dt * recover)
        }
        if (shake > 0f) shake = max(0f, shake - dt * 15f)
        if (statusTimer > 0f) {
            statusTimer -= dt
            if (statusTimer <= 0f) hud.statusText = ""
        }

        scrollShacks(activeSpeed * dt)

        if (pendingBoda) {
            bodaWarnTimer -= dt
            if (bodaWarnTimer <= 0f) {
                pendingBoda = false
                hud.bodaWarning = false
                obstacles.add(Obs3D(z = -76f, lane = pendingBodaLane, kind = ObsKind.BODA, extraSpeed = 13f))
            }
        }

        obsSpawnTimer -= dt
        if (obsSpawnTimer <= 0f && !pendingBoda) {
            obsSpawnTimer = max(0.52f, 1.18f - distance * 0.0005f) + Random.nextFloat() * 0.4f
            spawnObstacle()
        }

        colSpawnTimer -= dt
        if (colSpawnTimer <= 0f) {
            colSpawnTimer = 0.58f + Random.nextFloat() * 0.5f
            spawnCollectibleTrail()
        }

        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val playerTop = if (isSliding) playerY + 0.78f else playerY + 1.85f
        var prompt = ""

        obstacles.forEach { obs ->
            obs.z += (activeSpeed + obs.extraSpeed) * dt
            val ox = obs.lane * laneWidth

            if (obs.z in -14f..-2.2f && abs(playerX - ox) < 1.15f) {
                prompt = when (obs.kind) {
                    ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW, ObsKind.TRENCH -> "⬆ JUMP!"
                    ObsKind.LAUNDRY_LINE -> "⬇ SLIDE!"
                    ObsKind.RAMP -> "⬆ RAMP BOOST!"
                    ObsKind.BODA -> "⬅➡ SWIPE!"
                    ObsKind.WOODEN_BRIDGE -> if (playerY < 0.85f) "BRIDGE AHEAD!" else ""
                }
            }

            if (!obs.hit && abs(obs.z) < 0.88f && abs(playerX - ox) < 0.95f) {
                when (obs.kind) {
                    ObsKind.RAMP -> {
                        if (playerY < 0.9f) {
                            obs.hit = true
                            playerVy = 14.2f
                            hud.statusText = "RAMP LAUNCH!"
                            statusTimer = 1.15f
                        }
                    }
                    ObsKind.WOODEN_BRIDGE -> {
                        if (abs(obs.z) < 3.5f && playerY < 0.78f) {
                            obs.hit = true
                            onPlayerStumble(obs.kind)
                        }
                    }
                    ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> {
                        if (playerY < 1.08f) handleObstacleHit(obs)
                    }
                    ObsKind.TRENCH -> {
                        if (playerY < 0.45f) handleObstacleHit(obs)
                    }
                    ObsKind.LAUNDRY_LINE -> {
                        if (!isSliding && playerTop > 0.95f && playerY < 2.25f) handleObstacleHit(obs)
                    }
                    ObsKind.BODA -> {
                        if (playerY < 1.3f) handleObstacleHit(obs)
                    }
                }
            }
        }
        hud.actionPrompt = prompt
        obstacles.removeAll { it.z > 9.5f }

        collectibles.forEach { col ->
            col.z += activeSpeed * dt
            if (!col.collected && abs(col.z) < 0.98f) {
                val cx = col.lane * laneWidth
                if (abs(playerX - cx) < 1.12f && abs((playerY + 0.9f) - col.yOffset) < 1.35f) {
                    col.collected = true
                    hud.eventTickCoin++
                    when (col.kind) {
                        ColKind.COIN -> hud.coins += 1
                        ColKind.ROLEX -> {
                            hud.thugLead = min(100f, hud.thugLead + 28f)
                            hud.coins += 9
                            hud.statusText = "ROLEX & CHIPS! +STAMINA"
                            statusTimer = 1.7f
                        }
                        ColKind.HELMET -> {
                            shieldTimer = 5.8f
                            hud.statusText = "BODA HELMET SHIELD!"
                            statusTimer = 1.9f
                        }
                    }
                }
            }
        }
        collectibles.removeAll { it.collected || it.z > 7.5f }
    }

    private fun handleObstacleHit(obs: Obs3D) {
        obs.hit = true
        if (shieldTimer > 0f) {
            shake = 2.8f
            hud.coins += 6
            hud.eventTickCoin++
        } else {
            onPlayerStumble(obs.kind)
        }
    }

    private fun onPlayerStumble(kind: ObsKind) {
        hud.eventTickHit++
        shake = 6.2f
        stumbleTimer = 0.82f
        val dmg = when (kind) {
            ObsKind.BODA -> 58f
            ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> 38f
            else -> 32f
        }
        hud.thugLead -= dmg
        if (hud.thugLead <= 0f) {
            hud.thugLead = 0f
            hud.deathReason = when (kind) {
                ObsKind.BODA -> "A speeding boda clipped you and the chasers grabbed your phone!"
                ObsKind.WHEELBARROW -> "You crashed into an ekigaali and got cornered!"
                ObsKind.LAUNDRY_LINE -> "Clotheslined by laundry—the thugs caught up!"
                else -> "You stumbled in the alley and the thugs robbed you!"
            }
            if (hud.score > hud.highScore) hud.highScore = hud.score
            hud.phase = Phase3D.GAME_OVER
        } else {
            hud.statusText = if (hud.thugLead < 35f) "THEY ARE RIGHT BEHIND YOU!" else "STUMBLED!"
            statusTimer = 1.4f
        }
    }

    private fun spawnObstacle() {
        val lane = (-1..1).random()
        val r = Random.nextFloat()
        when {
            r < 0.21f -> obstacles.add(Obs3D(-75f, lane, ObsKind.MABATI_CRATES))
            r < 0.38f -> obstacles.add(Obs3D(-75f, lane, ObsKind.WHEELBARROW))
            r < 0.53f -> obstacles.add(Obs3D(-75f, lane, ObsKind.LAUNDRY_LINE))
            r < 0.66f -> obstacles.add(Obs3D(-75f, lane, ObsKind.TRENCH))
            r < 0.79f -> {
                obstacles.add(Obs3D(-75f, lane, ObsKind.RAMP))
                repeat(5) { i ->
                    collectibles.add(Col3D(-77.5f - i * 2.15f, lane, 2.05f + sin((i / 4f) * PI).toFloat() * 1.15f, ColKind.COIN))
                }
            }
            r < 0.90f -> {
                obstacles.add(Obs3D(-79f, lane, ObsKind.WOODEN_BRIDGE))
                repeat(5) { i ->
                    collectibles.add(Col3D(-75f - i * 2.0f, lane, 2.2f, ColKind.COIN))
                }
                obsSpawnTimer += 0.42f
            }
            else -> {
                pendingBoda = true
                pendingBodaLane = lane
                bodaWarnTimer = 0.72f
                hud.bodaWarning = true
            }
        }
    }

    private fun spawnCollectibleTrail() {
        val lane = (-1..1).random()
        val r = Random.nextFloat()
        when {
            r < 0.83f -> {
                val jumpArc = Random.nextFloat() < 0.3f
                repeat(5) { i ->
                    val y = if (jumpArc) 0.92f + sin((i / 4f) * PI).toFloat() * 1.15f else 0.8f
                    collectibles.add(Col3D(-75f - i * 2.0f, lane, y, ColKind.COIN))
                }
            }
            r < 0.93f -> collectibles.add(Col3D(-75f, lane, 0.98f, ColKind.ROLEX))
            else -> collectibles.add(Col3D(-75f, lane, 0.98f, ColKind.HELMET))
        }
    }

    private fun initShacks() {
        shacks.clear()
        var z = 8f
        while (z > -88f) {
            val len = Random.nextFloat() * 2.4f + 4.8f
            shacks.add(makeShack(z - len * 0.5f, len))
            z -= len + 0.25f
        }
    }

    private fun makeShack(z: Float, len: Float): ShackBlock {
        val kinds = StallKind.values()
        return ShackBlock(
            z = z,
            length = len,
            leftHeight = Random.nextFloat() * 1.5f + 2.9f,
            rightHeight = Random.nextFloat() * 1.5f + 2.9f,
            leftKind = kinds.random(),
            rightKind = kinds.random(),
            hasUmbrellaLeft = Random.nextFloat() < 0.42f,
            hasUmbrellaRight = Random.nextFloat() < 0.42f,
            umbColorL = (0..2).random(),
            umbColorR = (0..2).random(),
            hasParkedBodaL = Random.nextFloat() < 0.28f,
            hasParkedBodaR = Random.nextFloat() < 0.28f,
            hasTreeLeft = Random.nextFloat() < 0.48f,
            hasTreeRight = Random.nextFloat() < 0.48f,
            hasBystanderLeft = Random.nextFloat() < 0.4f,
            hasBystanderRight = Random.nextFloat() < 0.4f,
            hasOverheadBeam = Random.nextFloat() < 0.55f,
            hasHangingWires = Random.nextFloat() < 0.65f
        )
    }

    private fun scrollShacks(dz: Float) {
        shacks.forEach { it.z += dz }
        if (shacks.isNotEmpty() && shacks.first().z > 13f) {
            shacks.removeAt(0)
            val tail = shacks.last()
            val len = Random.nextFloat() * 2.4f + 4.8f
            shacks.add(makeShack(tail.z - tail.length * 0.5f - len * 0.5f - 0.25f, len))
        }
    }

    // --- 3D SCENE DRAWING ---

    private fun drawSunsetAndKampalaSkyline() {
        GLES20.glUniform1f(uFogDist, 999f)
        GLES20.glDepthMask(false)

        // Warm golden Kampala late-afternoon sky
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, 0f, 19f, -95f)
        Matrix.rotateM(modelM, 0, 90f, 1f, 0f, 0f)
        Matrix.scaleM(modelM, 0, 150f, 1f, 55f)
        drawMesh(planeMesh, texSky, 1f, 1f, 1f, 1f)

        // Distant hills + informal settlement skyline silhouette
        val heights = floatArrayOf(5.5f, 8.5f, 6f, 11f, 7.5f, 13.5f, 6.8f, 9.5f, 5.8f, 10f)
        for (i in heights.indices) {
            val bx = -28f + i * 5.8f
            val bh = heights[i]
            drawBox(bx, bh * 0.5f, -85f, 4.2f, bh, 2.8f, 0f, 0f, 0f, texWhite, 0.32f, 0.27f, 0.30f)
        }
        GLES20.glDepthMask(true)
    }

    private fun drawRoadAndPuddles() {
        val tileLen = 10f
        val offset = worldScroll % tileLen
        for (i in -1..9) {
            val zc = -i * tileLen + offset
            drawPlane(0f, 0f, zc, 14f, tileLen, texDirt, 1f, 1f, 1f, 1f)
        }
        // Worn centre paths
        for (lane in -1..1) {
            drawPlane(lane * laneWidth, 0.012f, -38f, 0.78f, 90f, texMud, 0.78f, 0.68f, 0.58f, 0.55f)
        }
        // Occasional puddles
        if ((worldScroll * 0.08f).toInt() % 3 == 0) {
            drawPlane(1.1f, 0.015f, -12f, 1.4f, 2.2f, texWhite, 0.45f, 0.55f, 0.65f, 0.35f)
        }
    }

    private fun stallTex(kind: StallKind): Int = when (kind) {
        StallKind.WOOD_SHACK -> texWood
        StallKind.MABATI_SHACK -> texMabati
        StallKind.MOBILE_MONEY -> texMobileMoney
        StallKind.ROLEX_STALL -> texRolexSign
        StallKind.SALOON -> texSaloon
        StallKind.BRICK_SHOP -> texPlaster
    }

    private fun drawShacksAndStreetLife() {
        shacks.forEach { s ->
            // Left & Right shacks
            drawBox(-5.9f, s.leftHeight * 0.5f, s.z, 3.7f, s.leftHeight, s.length, 0f, 0f, 0f, stallTex(s.leftKind), 1f, 1f, 1f)
            drawBox(-5.3f, s.leftHeight + 0.14f, s.z, 4.5f, 0.18f, s.length + 0.4f, 0f, 0f, -12f, texMabati, 0.88f, 0.72f, 0.62f)

            drawBox(5.9f, s.rightHeight * 0.5f, s.z, 3.7f, s.rightHeight, s.length, 0f, 0f, 0f, stallTex(s.rightKind), 1f, 1f, 1f)
            drawBox(5.3f, s.rightHeight + 0.14f, s.z, 4.5f, 0.18f, s.length + 0.4f, 0f, 0f, 12f, texMabati, 0.82f, 0.68f, 0.58f)

            // Overhead beams + hanging wires (classic alley look)
            if (s.hasOverheadBeam) {
                drawBox(0f, 4.7f, s.z, 8.4f, 0.1f, 0.5f, 0f, 0f, 0f, texMabati, 0.6f, 0.5f, 0.45f)
            }
            if (s.hasHangingWires) {
                drawBox(0f, 4.35f, s.z + 0.8f, 7.8f, 0.04f, 0.04f, 0f, 0f, 0f, texWhite, 0.15f, 0.15f, 0.15f)
                drawBox(0f, 4.2f, s.z - 0.6f, 7.5f, 0.03f, 0.03f, 0f, 0f, 0f, texWhite, 0.12f, 0.12f, 0.12f)
            }

            if (s.hasUmbrellaLeft) drawMarketUmbrella(-3.4f, s.z, s.umbColorL)
            if (s.hasUmbrellaRight) drawMarketUmbrella(3.4f, s.z, s.umbColorR)

            if (s.hasParkedBodaL) drawBodaModel(-3.4f, s.z + 1.3f, 28f)
            if (s.hasParkedBodaR) drawBodaModel(3.4f, s.z - 1.3f, -28f)

            if (s.hasTreeLeft) drawBananaTree(-6.6f, s.leftHeight - 0.6f, s.z + 0.6f)
            if (s.hasTreeRight) drawBananaTree(6.6f, s.rightHeight - 0.6f, s.z - 0.6f)

            if (s.hasBystanderLeft) drawPersonSimple(-3.5f, 0f, s.z - 1.0f, 0.85f, 0.55f, 0.22f)
            if (s.hasBystanderRight) drawPersonSimple(3.5f, 0f, s.z + 1.0f, 0.28f, 0.5f, 0.78f)
        }
    }

    private fun drawMarketUmbrella(x: Float, z: Float, colorIdx: Int) {
        drawBox(x, 1.35f, z, 0.11f, 2.7f, 0.11f, 0f, 0f, 0f, texWhite, 0.28f, 0.28f, 0.28f)
        val (r, g, b) = when (colorIdx) {
            0 -> Triple(0.92f, 0.22f, 0.18f)
            1 -> Triple(0.95f, 0.78f, 0.12f)
            else -> Triple(0.12f, 0.62f, 0.32f)
        }
        drawBox(x, 2.6f, z, 1.75f, 0.2f, 1.75f, 0f, 22f, 0f, texCloth, r, g, b)
        // Produce crate under umbrella
        drawBox(x, 0.4f, z, 0.98f, 0.7f, 0.98f, 0f, 0f, 0f, texCrate, 1f, 1f, 1f)
        drawBox(x, 0.85f, z, 0.78f, 0.22f, 0.78f, 0f, 0f, 0f, texLeaf, 0.85f, 0.95f, 0.45f)
    }

    private fun drawBodaModel(x: Float, z: Float, yaw: Float) {
        // Wheels
        drawBox(x, 0.3f, z - 0.58f, 0.18f, 0.58f, 0.58f, 0f, yaw, 0f, texWhite, 0.08f, 0.08f, 0.08f)
        drawBox(x, 0.3f, z + 0.58f, 0.18f, 0.58f, 0.58f, 0f, yaw, 0f, texWhite, 0.08f, 0.08f, 0.08f)
        // Red body
        drawBox(x, 0.7f, z, 0.4f, 0.36f, 1.35f, 0f, yaw, 0f, texWhite, 0.78f, 0.1f, 0.1f)
        // Headlight
        drawBox(x, 0.98f, z + 0.52f, 0.22f, 0.2f, 0.15f, 0f, yaw, 0f, texGold, 1f, 0.95f, 0.8f)
    }

    private fun drawBananaTree(x: Float, yBase: Float, z: Float) {
        drawBox(x, yBase + 1.25f, z, 0.24f, 2.5f, 0.24f, 0f, 0f, 0f, texWood, 0.6f, 0.52f, 0.38f)
        val sway = sin((worldScroll * 0.12f + z).toDouble()).toFloat() * 5f
        for (a in 0 until 5) {
            drawBox(x, yBase + 2.5f, z, 2.5f, 0.07f, 0.75f, 0f, a * 72f, 20f + sway, texLeaf, 0.85f, 0.95f, 0.8f)
        }
    }

    private fun drawPersonSimple(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float) {
        drawBox(x, y + 0.42f, z, 0.38f, 0.75f, 0.24f, 0f, 0f, 0f, texWhite, 0.16f, 0.18f, 0.32f)
        drawBox(x, y + 1.1f, z, 0.44f, 0.62f, 0.26f, 0f, 0f, 0f, texWhite, r, g, b)
        drawBox(x, y + 1.58f, z, 0.28f, 0.3f, 0.28f, 0f, 0f, 0f, texWhite, 0.32f, 0.2f, 0.14f)
    }

    private fun drawObstacles3D() {
        obstacles.forEach { obs ->
            val x = obs.lane * laneWidth
            val z = obs.z
            when (obs.kind) {
                ObsKind.MABATI_CRATES -> {
                    drawBox(x, 0.62f, z, 1.7f, 0.9f, 0.18f, 0f, 0f, 0f, texMabati, 0.95f, 0.9f, 0.85f)
                    drawBox(x - 0.55f, 0.36f, z + 0.32f, 0.68f, 0.7f, 0.68f, 0f, 14f, 0f, texCrate, 1f, 1f, 1f)
                    drawBox(x + 0.52f, 0.32f, z + 0.3f, 0.62f, 0.62f, 0.62f, 0f, -11f, 0f, texCrate, 0.92f, 0.88f, 0.8f)
                }
                ObsKind.WHEELBARROW -> {
                    drawBox(x, 0.52f, z, 0.98f, 0.5f, 1.28f, -9f, 0f, 0f, texRusty, 0.7f, 0.68f, 0.65f)
                    drawBox(x, 0.22f, z - 0.68f, 0.15f, 0.48f, 0.48f, 0f, 0f, 0f, texWhite, 0.08f, 0.08f, 0.08f)
                    drawBox(x - 0.24f, 0.9f, z, 0.4f, 0.68f, 0.4f, 0f, 12f, 0f, texWhite, 0.98f, 0.82f, 0.05f)
                    drawBox(x + 0.24f, 0.9f, z + 0.12f, 0.4f, 0.68f, 0.4f, 0f, -14f, 0f, texWhite, 0.95f, 0.78f, 0.05f)
                }
                ObsKind.LAUNDRY_LINE -> {
                    drawBox(x - 0.88f, 1.22f, z, 0.12f, 2.45f, 0.12f, 0f, 0f, 0f, texWood, 0.65f, 0.55f, 0.45f)
                    drawBox(x + 0.88f, 1.22f, z, 0.12f, 2.45f, 0.12f, 0f, 0f, 0f, texWood, 0.65f, 0.55f, 0.45f)
                    drawBox(x, 2.22f, z, 1.85f, 0.05f, 0.05f, 0f, 0f, 0f, texWhite, 0.12f, 0.12f, 0.12f)
                    drawBox(x - 0.38f, 1.62f, z, 0.68f, 1.18f, 0.09f, 5f, 0f, 0f, texCloth, 0.9f, 0.28f, 0.28f)
                    drawBox(x + 0.38f, 1.65f, z, 0.68f, 1.12f, 0.09f, -5f, 0f, 0f, texCloth, 0.22f, 0.55f, 0.9f)
                }
                ObsKind.TRENCH -> {
                    drawPlane(x, 0.025f, z, 1.8f, 1.9f, texMud, 0.2f, 0.12f, 0.08f, 0.95f)
                    drawBox(x + 0.38f, 0.06f, z, 0.48f, 0.08f, 1.95f, 0f, 6f, 0f, texWood, 1f, 1f, 1f)
                }
                ObsKind.RAMP -> {
                    drawBox(x, 0.5f, z, 1.65f, 0.15f, 2.7f, -25f, 0f, 0f, texWood, 0.95f, 0.9f, 0.8f)
                    drawBox(x, 0.3f, z - 0.95f, 1.55f, 0.62f, 0.22f, 0f, 0f, 0f, texCrate, 0.75f, 0.65f, 0.55f)
                }
                ObsKind.WOODEN_BRIDGE -> {
                    drawBox(x, 1.35f, z, 1.8f, 0.18f, 7f, 0f, 0f, 0f, texWood, 0.95f, 0.9f, 0.82f)
                    drawBox(x, 0.7f, z + 4.85f, 1.8f, 0.15f, 3.1f, 27f, 0f, 0f, texWood, 0.9f, 0.85f, 0.78f)
                    drawBox(x, 0.7f, z - 4.85f, 1.8f, 0.15f, 3.1f, -27f, 0f, 0f, texWood, 0.9f, 0.85f, 0.78f)
                    for (sz in listOf(-2.9f, 0f, 2.9f)) {
                        drawBox(x - 0.78f, 0.68f, z + sz, 0.15f, 1.35f, 0.15f, 0f, 0f, 0f, texWood, 0.55f, 0.45f, 0.35f)
                        drawBox(x + 0.78f, 0.68f, z + sz, 0.15f, 1.35f, 0.15f, 0f, 0f, 0f, texWood, 0.55f, 0.45f, 0.35f)
                    }
                }
                ObsKind.BODA -> {
                    drawBodaModel(x, z, 0f)
                    drawPersonSimple(x, 0.68f, z - 0.05f, 0.16f, 0.2f, 0.26f)
                }
            }
        }
    }

    private fun drawCollectibles3D() {
        val spin = (worldScroll * 20f) % 360f
        collectibles.forEach { col ->
            val x = col.lane * laneWidth
            val y = col.yOffset + sin((worldScroll * 0.45f + col.z).toDouble()).toFloat() * 0.13f
            when (col.kind) {
                ColKind.COIN -> drawDisc(x, y, col.z, 0.4f, 0.4f, 0.1f, spin, texGold, 1f, 0.9f, 0.22f)
                ColKind.ROLEX -> drawBox(x, y, col.z, 0.8f, 0.36f, 0.36f, 18f, spin, 12f, texGold, 0.92f, 0.7f, 0.25f)
                ColKind.HELMET -> drawBox(x, y, col.z, 0.6f, 0.54f, 0.6f, 0f, spin, 0f, texWhite, 0.12f, 0.62f, 0.92f)
            }
        }
    }

    private fun drawThugs3D() {
        // Thugs close in aggressively as lead drops
        val trailZ = 0.7f + (hud.thugLead / 100f) * 4.2f
        val lean = sin(dangerPulse.toDouble()).toFloat() * 4f * (1f - hud.thugLead / 100f)

        drawArticulatedCharacter(
            x = playerX - 0.95f, y = 0f, z = trailZ,
            phase = runAnim + 0.7f, isSliding = false, lean = lean,
            shirtR = 0.18f, shirtG = 0.28f, shirtB = 0.48f,
            hasHood = true, isPlayer = false, hasShield = false
        )
        drawArticulatedCharacter(
            x = playerX + 0.95f, y = 0f, z = trailZ + 0.4f,
            phase = runAnim + 2.3f, isSliding = false, lean = -lean,
            shirtR = 0.42f, shirtG = 0.18f, shirtB = 0.15f,
            hasHood = true, isPlayer = false, hasShield = false
        )
    }

    private fun drawRunner3D() {
        val floorY = currentFloorY()
        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val targetX = playerLane * laneWidth
        val lean = ((targetX - playerX) * -11f).coerceIn(-20f, 20f)
        val hurtFlash = stumbleTimer > 0f && ((stumbleTimer * 14f).toInt() % 2 == 0)

        drawArticulatedCharacter(
            x = playerX, y = playerY, z = 0f,
            phase = runAnim, isSliding = isSliding, lean = lean,
            shirtR = if (hurtFlash) 1f else 0.95f,
            shirtG = if (hurtFlash) 0.35f else 0.95f,
            shirtB = if (hurtFlash) 0.35f else 0.95f,
            hasHood = false, isPlayer = true, hasShield = shieldTimer > 0f
        )
    }

    private fun drawArticulatedCharacter(
        x: Float, y: Float, z: Float,
        phase: Float, isSliding: Boolean, lean: Float,
        shirtR: Float, shirtG: Float, shirtB: Float,
        hasHood: Boolean, isPlayer: Boolean, hasShield: Boolean
    ) {
        // Shadow
        drawPlane(x, y + 0.015f, z, 0.9f, 0.9f, texWhite, 0f, 0f, 0f, 0.38f)

        if (isSliding) {
            drawBox(x, y + 0.26f, z, 0.55f, 0.32f, 1.08f, 14f, 0f, lean, if (isPlayer) texKlaJersey else texWhite, shirtR, shirtG, shirtB)
            drawBox(x, y + 0.44f, z + 0.55f, 0.3f, 0.3f, 0.3f, 0f, 0f, 0f, texWhite, 0.3f, 0.18f, 0.12f)
            return
        }

        val swing = sin(phase.toDouble()).toFloat() * 48f
        val bob = abs(cos(phase.toDouble())).toFloat() * 0.11f

        // Legs
        drawLimb(x - 0.17f, y + 0.82f + bob, z, 0.17f, 0.8f, 0.19f, swing, 0.13f, 0.22f, 0.18f)
        drawLimb(x + 0.17f, y + 0.82f + bob, z, 0.17f, 0.8f, 0.19f, -swing, 0.13f, 0.22f, 0.18f)

        // Torso
        drawBox(x, y + 1.2f + bob, z, 0.5f, 0.66f, 0.3f, 11f, 0f, lean, if (isPlayer) texKlaJersey else texWhite, shirtR, shirtG, shirtB)

        // Arms
        drawLimb(x - 0.36f, y + 1.45f + bob, z, 0.13f, 0.56f, 0.14f, -swing * 0.92f, 0.32f, 0.19f, 0.12f)
        drawLimb(x + 0.36f, y + 1.45f + bob, z, 0.13f, 0.56f, 0.14f, swing * 0.92f, 0.32f, 0.19f, 0.12f)

        // Head
        drawBox(x, y + 1.72f + bob, z - 0.03f, 0.3f, 0.32f, 0.3f, 7f, 0f, lean * 0.5f, texWhite, 0.3f, 0.18f, 0.12f)
        if (hasHood) {
            drawBox(x, y + 1.84f + bob, z, 0.34f, 0.2f, 0.34f, 0f, 0f, 0f, texWhite, 0.1f, 0.1f, 0.12f)
        } else {
            drawBox(x, y + 1.87f + bob, z - 0.02f, 0.31f, 0.11f, 0.31f, 7f, 0f, lean * 0.5f, texWhite, 0.07f, 0.05f, 0.04f)
        }

        if (hasShield) {
            drawPlane(x, y + 0.95f, z - 0.22f, 1.55f, 1.55f, texWhite, 0.15f, 0.65f, 1f, 0.3f)
        }
    }

    private fun drawLimb(
        pivotX: Float, pivotY: Float, pivotZ: Float,
        w: Float, h: Float, d: Float,
        angleX: Float, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, pivotX, pivotY, pivotZ)
        Matrix.rotateM(modelM, 0, angleX, 1f, 0f, 0f)
        Matrix.translateM(modelM, 0, 0f, -h * 0.5f, 0f)
        Matrix.scaleM(modelM, 0, w, h, d)
        drawMesh(boxMesh, texWhite, r, g, b, 1f)
    }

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

    private fun drawDisc(
        x: Float, y: Float, z: Float,
        sx: Float, sy: Float, sz: Float,
        ry: Float, texId: Int, r: Float, g: Float, b: Float
    ) {
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, x, y, z)
        Matrix.rotateM(modelM, 0, ry, 0f, 1f, 0f)
        Matrix.scaleM(modelM, 0, sx, sy, sz)
        drawMesh(discMesh, texId, r, g, b, 1f)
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

    // --- IMPROVED PROCEDURAL TEXTURES (more Kampala feel) ---
    // TODO: Replace these with real photos from assets/drawable for maximum realism.
    // Example: loadBitmapFromAssets("textures/mabati.jpg") then GLUtils.texImage2D

    private fun initProceduralTextures() {
        texWhite = makeTex { c, _ -> c.drawColor(android.graphics.Color.WHITE) }

        texSky = makeTex { c, p ->
            p.shader = LinearGradient(
                0f, 0f, 0f, 256f,
                intArrayOf(
                    android.graphics.Color.rgb(55, 110, 165),
                    android.graphics.Color.rgb(235, 165, 85),
                    android.graphics.Color.rgb(250, 210, 150)
                ),
                null,
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, 256f, 256f, p)
        }

        // Richer muddy red dirt
        texDirt = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(148, 82, 45))
            for (i in 0..650) {
                p.color = if (i % 3 == 0)
                    android.graphics.Color.rgb(105, 55, 30)
                else
                    android.graphics.Color.rgb(175, 105, 65)
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 6f + 1.2f, p)
            }
            // Tire track hints
            p.color = android.graphics.Color.argb(40, 60, 30, 15)
            c.drawRect(40f, 0f, 55f, 256f, p)
            c.drawRect(200f, 0f, 215f, 256f, p)
        }

        texMud = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(110, 65, 40))
            for (i in 0..300) {
                p.color = android.graphics.Color.rgb(90 + Random.nextInt(30), 50 + Random.nextInt(20), 30)
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 8f + 2f, p)
            }
        }

        // More realistic rusty mabati
        texMabati = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(125, 112, 105))
            for (x in 0 until 256 step 14) {
                p.color = android.graphics.Color.rgb(75, 62, 55)
                c.drawRect(x.toFloat(), 0f, x + 5f, 256f, p)
                p.color = android.graphics.Color.rgb(155, 140, 130)
                c.drawRect(x + 5f, 0f, x + 9f, 256f, p)
            }
            // Heavy rust patches
            p.color = android.graphics.Color.argb(110, 140, 55, 22)
            repeat(22) {
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 32f + 12f, p)
            }
            p.color = android.graphics.Color.argb(70, 90, 40, 15)
            repeat(12) {
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 18f + 8f, p)
            }
        }

        texRusty = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(95, 85, 78))
            p.color = android.graphics.Color.argb(130, 130, 50, 20)
            repeat(30) {
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 25f + 8f, p)
            }
        }

        texWood = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(115, 78, 48))
            for (y in 0 until 256 step 28) {
                p.color = android.graphics.Color.rgb(65, 42, 25)
                c.drawRect(0f, y.toFloat(), 256f, y + 3f, p)
                p.color = android.graphics.Color.rgb(135, 95, 60)
                c.drawRect(0f, y + 4f, 256f, y + 25f, p)
            }
            // Grain noise
            p.color = android.graphics.Color.argb(50, 40, 25, 10)
            for (i in 0..80) {
                c.drawLine(Random.nextFloat() * 256f, Random.nextFloat() * 256f,
                    Random.nextFloat() * 256f, Random.nextFloat() * 256f, p)
            }
        }

        texMobileMoney = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(240, 190, 20))
            p.color = android.graphics.Color.rgb(15, 65, 130)
            c.drawRect(0f, 0f, 256f, 38f, p)
            c.drawRect(0f, 218f, 256f, 256f, p)
            p.color = android.graphics.Color.rgb(15, 15, 15)
            p.textSize = 30f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("MOBILE", 128f, 110f, p)
            c.drawText("MONEY", 128f, 150f, p)
        }

        texRolexSign = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(250, 200, 30))
            p.color = android.graphics.Color.rgb(180, 35, 35)
            c.drawRect(0f, 0f, 256f, 42f, p)
            p.color = android.graphics.Color.rgb(20, 20, 20)
            p.textSize = 32f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("ROLEX", 128f, 112f, p)
            p.textSize = 24f
            c.drawText("& CHIPS", 128f, 148f, p)
        }

        texSaloon = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(30, 90, 145))
            p.color = android.graphics.Color.WHITE
            p.textSize = 32f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("SALOON", 128f, 90f, p)
            p.color = android.graphics.Color.rgb(15, 25, 35)
            c.drawRect(60f, 120f, 196f, 256f, p)
        }

        texKlaJersey = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(25, 140, 68))
            p.color = android.graphics.Color.rgb(255, 210, 40)
            p.textSize = 46f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("KLA", 128f, 140f, p)
        }

        texPlaster = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(155, 140, 122))
            p.color = android.graphics.Color.argb(70, 90, 120, 115)
            c.drawRect(0f, 145f, 256f, 256f, p)
            p.color = android.graphics.Color.rgb(38, 30, 24)
            c.drawRect(52f, 40f, 204f, 128f, p)
        }

        texCrate = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(165, 118, 68))
            p.color = android.graphics.Color.rgb(85, 55, 28)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 12f
            c.drawRect(6f, 6f, 250f, 250f, p)
            c.drawLine(0f, 0f, 256f, 256f, p)
            p.style = Paint.Style.FILL
            for (y in 35 until 225 step 40) c.drawRect(12f, y.toFloat(), 244f, y + 7f, p)
        }

        texCloth = makeTex { c, p ->
            c.drawColor(android.graphics.Color.WHITE)
            p.color = android.graphics.Color.argb(50, 0, 0, 0)
            for (x in 0 until 256 step 26) c.drawRect(x.toFloat(), 0f, x + 9f, 256f, p)
        }

        texGold = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(255, 210, 35))
            p.color = android.graphics.Color.rgb(210, 140, 8)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 20f
            c.drawOval(RectF(18f, 18f, 238f, 238f), p)
        }

        texLeaf = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(48, 128, 42))
            p.color = android.graphics.Color.rgb(80, 165, 62)
            c.drawRect(0f, 115f, 256f, 140f, p)
        }
    }

    private fun makeTex(drawFn: (Canvas, Paint) -> Unit): Int {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        drawFn(c, p)

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
        return ids[0]
    }

    // --- MESHES ---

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

    // --- SHADERS ---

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
                vec3 sunDir = normalize(vec3(0.5, 0.78, 0.3));
                float diff = max(dot(normalize(vNormal), sunDir), 0.0);
                vec3 lit = texCol.rgb * (0.48 + 0.6 * diff);
                float fogFactor = clamp((vDepth - 14.0) / uFogDist, 0.0, 0.92);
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
