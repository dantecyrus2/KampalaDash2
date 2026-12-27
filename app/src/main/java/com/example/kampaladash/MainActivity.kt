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
                // TOP-LEFT: Multiplier Badge + Stamina/Escape Bar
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

                // TOP-CENTER: Distance Milestone Bar (e.g. 1,840m)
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

                // CENTER ACTION / BODA ALERTS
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

                // CONTEXT PROMPT ("JUMP!", "SWIPE!", "SLIDE!")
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

                // BOTTOM WARNING BANNER (Matches concept screenshot!)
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

        // MENU / PAUSE / GAME OVER CARDS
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
    MABATI_CRATES,   // Mabati barrier + crates (Jump or dodge)
    LAUNDRY_LINE,    // Hanging shirts (Slide under or dodge)
    WHEELBARROW,     // Ekigaali loaded with jerrycans (Jump or dodge)
    TRENCH,          // Open mud trench with plank on one side
    WOODEN_BRIDGE,   // Elevated boardwalk you can run ON TOP OF!
    RAMP,            // Wooden launch ramp to high coins!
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
    val hasOverheadBeam: Boolean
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

    // Procedural 256x256 Textures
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
        discMesh = createDiscMesh(14)

        initProceduralTextures()
        initShacks()
        lastTimeNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / max(1, height).toFloat()
        Matrix.perspectiveM(projM, 0, 58f, aspect, 0.25f, 110f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = ((now - lastTimeNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastTimeNs = now

        processInputs()
        if (hud.phase == Phase3D.PLAYING) {
            updatePhysics(dt)
        } else if (hud.phase == Phase3D.MENU) {
            worldScroll += 3.5f * dt
            runAnim += 2.6f * dt
            scrollShacks(3.5f * dt)
        }

        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val sx = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.14f else 0f
        val sy = if (shake > 0f) (Random.nextFloat() - 0.5f) * shake * 0.14f else 0f
        val camX = playerX * 0.7f + sx
        val camY = 2.95f + playerY * 0.65f + sy
        val camZ = 5.45f
        Matrix.setLookAtM(viewM, 0, camX, camY, camZ, playerX * 0.3f, 1.35f + playerY * 0.4f, -12.0f, 0f, 1f, 0f)
        Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0)

        drawSunsetAndKampalaSkyline()

        GLES20.glUniform3f(uFogColor, 0.85f, 0.74f, 0.60f)
        GLES20.glUniform1f(uFogDist, 76f)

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
                        playerVy = 11.8f
                    }
                }
                InputCmd.SLIDE -> {
                    if (hud.phase == Phase3D.PLAYING) {
                        if (playerY > currentFloorY() + 0.15f) playerVy = min(playerVy, -15f)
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
        hud.thugLead = 76f
        hud.bodaWarning = false
        hud.actionPrompt = ""
        hud.statusText = "RUN! DODGE THROUGH THE MARKET!"
        statusTimer = 2.0f
        hud.phase = Phase3D.PLAYING
    }

    private fun updatePhysics(dt: Float) {
        val activeSpeed = speed * (if (stumbleTimer > 0f) 0.7f else 1f) * (if (shieldTimer > 0f) 1.25f else 1f)
        distance += activeSpeed * dt
        worldScroll += activeSpeed * dt
        speed = min(31.5f, 15.8f + distance * 0.014f)
        runAnim += dt * (activeSpeed * 0.58f)

        hud.distanceMeters = (distance * 1.4f).toInt()
        hud.multiplier = 1 + (hud.coins / 20).coerceAtMost(5)
        hud.score = (distance * 15f).toInt() + hud.coins * 50 * hud.multiplier

        val targetX = playerLane * laneWidth
        playerX += (targetX - playerX) * min(1f, dt * 14f)

        // Gravity + Wooden Bridge floor support
        val floorY = currentFloorY()
        playerVy -= 31f * dt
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
            hud.thugLead = min(100f, hud.thugLead + dt * 2.4f)
        }
        if (shake > 0f) shake = max(0f, shake - dt * 16f)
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
                obstacles.add(Obs3D(z = -74f, lane = pendingBodaLane, kind = ObsKind.BODA, extraSpeed = 11f))
            }
        }

        obsSpawnTimer -= dt
        if (obsSpawnTimer <= 0f && !pendingBoda) {
            obsSpawnTimer = max(0.58f, 1.25f - distance * 0.00045f) + Random.nextFloat() * 0.45f
            spawnObstacle()
        }

        colSpawnTimer -= dt
        if (colSpawnTimer <= 0f) {
            colSpawnTimer = 0.65f + Random.nextFloat() * 0.55f
            spawnCollectibleTrail()
        }

        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val playerTop = if (isSliding) playerY + 0.78f else playerY + 1.85f
        var prompt = ""

        obstacles.forEach { obs ->
            obs.z += (activeSpeed + obs.extraSpeed) * dt
            val ox = obs.lane * laneWidth

            // Context prompt for upcoming obstacle in player's lane
            if (obs.z in -13f..-2.5f && abs(playerX - ox) < 1.1f) {
                prompt = when (obs.kind) {
                    ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW, ObsKind.TRENCH -> "⬆ JUMP!"
                    ObsKind.LAUNDRY_LINE -> "⬇ SLIDE!"
                    ObsKind.RAMP -> "⬆ RAMP BOOST!"
                    ObsKind.BODA -> "⬅➡ SWIPE!"
                    ObsKind.WOODEN_BRIDGE -> if (playerY < 0.8f) "BRIDGE AHEAD!" else ""
                }
            }

            if (!obs.hit && abs(obs.z) < 0.85f && abs(playerX - ox) < 0.92f) {
                when (obs.kind) {
                    ObsKind.RAMP -> {
                        if (playerY < 0.85f) {
                            obs.hit = true
                            playerVy = 13.8f
                            hud.statusText = "RAMP LAUNCH!"
                            statusTimer = 1.1f
                        }
                    }
                    ObsKind.WOODEN_BRIDGE -> {
                        // Safe on top; only stumble if running sideways into deck below deck height
                        if (abs(obs.z) < 3.4f && playerY < 0.75f) {
                            obs.hit = true
                            onPlayerStumble(obs.kind)
                        }
                    }
                    ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> {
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
        hud.actionPrompt = prompt
        obstacles.removeAll { it.z > 9f }

        collectibles.forEach { col ->
            col.z += activeSpeed * dt
            if (!col.collected && abs(col.z) < 0.95f) {
                val cx = col.lane * laneWidth
                if (abs(playerX - cx) < 1.1f && abs((playerY + 0.9f) - col.yOffset) < 1.3f) {
                    col.collected = true
                    hud.eventTickCoin++
                    when (col.kind) {
                        ColKind.COIN -> hud.coins += 1
                        ColKind.ROLEX -> {
                            hud.thugLead = min(100f, hud.thugLead + 26f)
                            hud.coins += 8
                            hud.statusText = "ROLEX & CHIPS! +STAMINA"
                            statusTimer = 1.6f
                        }
                        ColKind.HELMET -> {
                            shieldTimer = 5.5f
                            hud.statusText = "BODA HELMET SHIELD!"
                            statusTimer = 1.8f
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
        val dmg = when (kind) {
            ObsKind.BODA -> 55f
            ObsKind.MABATI_CRATES, ObsKind.WHEELBARROW -> 36f
            else -> 30f
        }
        hud.thugLead -= dmg
        if (hud.thugLead <= 0f) {
            hud.thugLead = 0f
            hud.deathReason = when (kind) {
                ObsKind.BODA -> "A speeding boda clipped you and the chasers grabbed your phone!"
                ObsKind.WHEELBARROW -> "You crashed into an ekigaali wheelbarrow and got cornered!"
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
            r < 0.22f -> obstacles.add(Obs3D(-74f, lane, ObsKind.MABATI_CRATES))
            r < 0.39f -> obstacles.add(Obs3D(-74f, lane, ObsKind.WHEELBARROW))
            r < 0.54f -> obstacles.add(Obs3D(-74f, lane, ObsKind.LAUNDRY_LINE))
            r < 0.68f -> obstacles.add(Obs3D(-74f, lane, ObsKind.TRENCH))
            r < 0.80f -> {
                // Ramp + elevated coin arc!
                obstacles.add(Obs3D(-74f, lane, ObsKind.RAMP))
                repeat(5) { i ->
                    collectibles.add(Col3D(-76.5f - i * 2.2f, lane, 2.0f + sin((i / 4f) * PI).toFloat() * 1.1f, ColKind.COIN))
                }
            }
            r < 0.90f -> {
                // Elevated Wooden Walkway + coin line on top!
                obstacles.add(Obs3D(-78f, lane, ObsKind.WOODEN_BRIDGE))
                repeat(5) { i ->
                    collectibles.add(Col3D(-74f - i * 2.0f, lane, 2.15f, ColKind.COIN))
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
        val r = Random.nextFloat()
        when {
            r < 0.84f -> {
                val jumpArc = Random.nextFloat() < 0.28f
                repeat(5) { i ->
                    val y = if (jumpArc) 0.9f + sin((i / 4f) * PI).toFloat() * 1.1f else 0.78f
                    collectibles.add(Col3D(-74f - i * 2.0f, lane, y, ColKind.COIN))
                }
            }
            r < 0.93f -> collectibles.add(Col3D(-74f, lane, 0.95f, ColKind.ROLEX))
            else -> collectibles.add(Col3D(-74f, lane, 0.95f, ColKind.HELMET))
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
            hasUmbrellaLeft = Random.nextFloat() < 0.35f,
            hasUmbrellaRight = Random.nextFloat() < 0.35f,
            umbColorL = (0..2).random(),
            umbColorR = (0..2).random(),
            hasParkedBodaL = Random.nextFloat() < 0.22f,
            hasParkedBodaR = Random.nextFloat() < 0.22f,
            hasTreeLeft = Random.nextFloat() < 0.45f,
            hasTreeRight = Random.nextFloat() < 0.45f,
            hasBystanderLeft = Random.nextFloat() < 0.35f,
            hasBystanderRight = Random.nextFloat() < 0.35f,
            hasOverheadBeam = Random.nextFloat() < 0.45f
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

    private fun drawSunsetAndKampalaSkyline() {
        // Disable fog for far sky backdrop & city silhouette
        GLES20.glUniform1f(uFogDist, 999f)
        GLES20.glDepthMask(false)

        // Warm golden Kampala sunset sky quad
        Matrix.setIdentityM(modelM, 0)
        Matrix.translateM(modelM, 0, 0f, 18f, -90f)
        Matrix.rotateM(modelM, 0, 90f, 1f, 0f, 0f)
        Matrix.scaleM(modelM, 0, 140f, 1f, 52f)
        drawMesh(planeMesh, texSky, 1f, 1f, 1f, 1f)

        // Distant Kampala hills & CBD skyline silhouettes
        val heights = floatArrayOf(6f, 9f, 5.5f, 12f, 8f, 14f, 7f, 10f, 6.5f)
        for (i in heights.indices) {
            val bx = -24f + i * 6f
            val bh = heights[i]
            drawBox(bx, bh * 0.5f, -82f, 4.5f, bh, 3f, 0f, 0f, 0f, texWhite, 0.36f, 0.31f, 0.34f)
        }
        GLES20.glDepthMask(true)
    }

    private fun drawRoadAndPuddles() {
        val tileLen = 10f
        val offset = worldScroll % tileLen
        for (i in -1..8) {
            val zc = -i * tileLen + offset
            drawPlane(0f, 0f, zc, 13.5f, tileLen, texDirt, 1f, 1f, 1f, 1f)
        }
        // Subtle worn paths + roadside puddles
        for (lane in -1..1) {
            drawPlane(lane * laneWidth, 0.01f, -35f, 0.72f, 86f, texDirt, 0.76f, 0.69f, 0.65f, 0.5f)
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
            // Left & Right Shacks
            drawBox(-5.8f, s.leftHeight * 0.5f, s.z, 3.6f, s.leftHeight, s.length, 0f, 0f, 0f, stallTex(s.leftKind), 1f, 1f, 1f)
            drawBox(-5.2f, s.leftHeight + 0.12f, s.z, 4.4f, 0.16f, s.length + 0.35f, 0f, 0f, -11f, texMabati, 0.9f, 0.75f, 0.68f)

            drawBox(5.8f, s.rightHeight * 0.5f, s.z, 3.6f, s.rightHeight, s.length, 0f, 0f, 0f, stallTex(s.rightKind), 1f, 1f, 1f)
            drawBox(5.2f, s.rightHeight + 0.12f, s.z, 4.4f, 0.16f, s.length + 0.35f, 0f, 0f, 11f, texMabati, 0.85f, 0.72f, 0.65f)

            // Overhead mabati shade slats & wires spanning across alley (like Screenshot 1!)
            if (s.hasOverheadBeam) {
                drawBox(0f, 4.65f, s.z, 8.2f, 0.08f, 0.55f, 0f, 0f, 0f, texMabati, 0.65f, 0.55f, 0.5f)
            }

            // Market Umbrellas & Produce Stalls
            if (s.hasUmbrellaLeft) drawMarketUmbrella(-3.3f, s.z, s.umbColorL)
            if (s.hasUmbrellaRight) drawMarketUmbrella(3.3f, s.z, s.umbColorR)

            // Parked Red Boda-Bodas along sides (like Screenshots 1 & 3!)
            if (s.hasParkedBodaL) drawBodaModel(-3.35f, s.z + 1.2f, 25f)
            if (s.hasParkedBodaR) drawBodaModel(3.35f, s.z - 1.2f, -25f)

            // Matooke / Banana Trees
            if (s.hasTreeLeft) drawBananaTree(-6.5f, s.leftHeight - 0.5f, s.z + 0.5f)
            if (s.hasTreeRight) drawBananaTree(6.5f, s.rightHeight - 0.5f, s.z - 0.5f)

            // Bystanders / Vendors
            if (s.hasBystanderLeft) drawPersonSimple(-3.4f, 0f, s.z - 0.9f, 0.9f, 0.6f, 0.2f)
            if (s.hasBystanderRight) drawPersonSimple(3.4f, 0f, s.z + 0.9f, 0.25f, 0.55f, 0.85f)
        }
    }

    private fun drawMarketUmbrella(x: Float, z: Float, colorIdx: Int) {
        drawBox(x, 1.3f, z, 0.1f, 2.6f, 0.1f, 0f, 0f, 0f, texWhite, 0.3f, 0.3f, 0.3f)
        val (r, g, b) = when (colorIdx) {
            0 -> Triple(0.95f, 0.25f, 0.2f)
            1 -> Triple(0.95f, 0.82f, 0.15f)
            else -> Triple(0.15f, 0.68f, 0.35f)
        }
        drawBox(x, 2.55f, z, 1.7f, 0.18f, 1.7f, 0f, 25f, 0f, texCloth, r, g, b)
        // Matooke produce crate underneath
        drawBox(x, 0.42f, z, 0.95f, 0.72f, 0.95f, 0f, 0f, 0f, texCrate, 1f, 1f, 1f)
        drawBox(x, 0.88f, z, 0.75f, 0.24f, 0.75f, 0f, 0f, 0f, texLeaf, 0.9f, 1f, 0.5f)
    }

    private fun drawBodaModel(x: Float, z: Float, yaw: Float) {
        Matrix.setIdentityM(modelM, 0)
        // Wheels
        drawBox(x, 0.32f, z - 0.55f, 0.2f, 0.62f, 0.62f, 0f, yaw, 0f, texWhite, 0.1f, 0.1f, 0.1f)
        drawBox(x, 0.32f, z + 0.55f, 0.2f, 0.62f, 0.62f, 0f, yaw, 0f, texWhite, 0.1f, 0.1f, 0.1f)
        // Red body + chrome headlight
        drawBox(x, 0.72f, z, 0.42f, 0.38f, 1.4f, 0f, yaw, 0f, texWhite, 0.82f, 0.12f, 0.12f)
        drawBox(x, 1.02f, z + 0.55f, 0.24f, 0.22f, 0.16f, 0f, yaw, 0f, texGold, 1f, 1f, 0.85f)
    }

    private fun drawBananaTree(x: Float, yBase: Float, z: Float) {
        drawBox(x, yBase + 1.3f, z, 0.26f, 2.6f, 0.26f, 0f, 0f, 0f, texWood, 0.65f, 0.58f, 0.42f)
        val sway = sin((worldScroll * 0.15f + z).toDouble()).toFloat() * 4f
        for (a in 0 until 5) {
            drawBox(x, yBase + 2.6f, z, 2.6f, 0.08f, 0.78f, 0f, a * 72f, 22f + sway, texLeaf, 0.9f, 1f, 0.85f)
        }
    }

    private fun drawPersonSimple(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float) {
        drawBox(x, y + 0.45f, z, 0.4f, 0.8f, 0.25f, 0f, 0f, 0f, texWhite, 0.18f, 0.2f, 0.35f)
        drawBox(x, y + 1.15f, z, 0.46f, 0.65f, 0.28f, 0f, 0f, 0f, texWhite, r, g, b)
        drawBox(x, y + 1.65f, z, 0.3f, 0.32f, 0.3f, 0f, 0f, 0f, texWhite, 0.34f, 0.21f, 0.15f)
    }

    private fun drawObstacles3D() {
        obstacles.forEach { obs ->
            val x = obs.lane * laneWidth
            val z = obs.z
            when (obs.kind) {
                ObsKind.MABATI_CRATES -> {
                    // Mabati barrier + wooden crates combo (Screenshot 3!)
                    drawBox(x, 0.65f, z, 1.65f, 0.92f, 0.16f, 0f, 0f, 0f, texMabati, 1f, 0.95f, 0.9f)
                    drawBox(x - 0.55f, 0.38f, z + 0.35f, 0.65f, 0.72f, 0.65f, 0f, 12f, 0f, texCrate, 1f, 1f, 1f)
                    drawBox(x + 0.5f, 0.34f, z + 0.32f, 0.6f, 0.64f, 0.6f, 0f, -10f, 0f, texCrate, 0.95f, 0.9f, 0.85f)
                }
                ObsKind.WHEELBARROW -> {
                    // Ekigaali wheelbarrow loaded with yellow jerrycans (Screenshot 2!)
                    drawBox(x, 0.55f, z, 0.95f, 0.52f, 1.25f, -8f, 0f, 0f, texMabati, 0.75f, 0.75f, 0.75f)
                    drawBox(x, 0.25f, z - 0.65f, 0.16f, 0.5f, 0.5f, 0f, 0f, 0f, texWhite, 0.1f, 0.1f, 0.1f)
                    drawBox(x - 0.22f, 0.92f, z, 0.38f, 0.65f, 0.38f, 0f, 10f, 0f, texWhite, 1f, 0.85f, 0.05f)
                    drawBox(x + 0.22f, 0.92f, z + 0.1f, 0.38f, 0.65f, 0.38f, 0f, -12f, 0f, texWhite, 1f, 0.82f, 0.05f)
                }
                ObsKind.LAUNDRY_LINE -> {
                    drawBox(x - 0.85f, 1.25f, z, 0.12f, 2.5f, 0.12f, 0f, 0f, 0f, texWood, 0.7f, 0.6f, 0.5f)
                    drawBox(x + 0.85f, 1.25f, z, 0.12f, 2.5f, 0.12f, 0f, 0f, 0f, texWood, 0.7f, 0.6f, 0.5f)
                    drawBox(x, 2.25f, z, 1.8f, 0.05f, 0.05f, 0f, 0f, 0f, texWhite, 0.15f, 0.15f, 0.15f)
                    drawBox(x - 0.35f, 1.65f, z, 0.65f, 1.15f, 0.08f, 4f, 0f, 0f, texCloth, 0.95f, 0.3f, 0.3f)
                    drawBox(x + 0.35f, 1.68f, z, 0.65f, 1.1f, 0.08f, -4f, 0f, 0f, texCloth, 0.25f, 0.6f, 0.95f)
                }
                ObsKind.TRENCH -> {
                    // Open muddy trench + wooden plank bridge (Screenshot 2!)
                    drawPlane(x, 0.03f, z, 1.75f, 1.8f, texWhite, 0.22f, 0.13f, 0.08f, 0.92f)
                    drawBox(x + 0.35f, 0.07f, z, 0.45f, 0.08f, 1.9f, 0f, 5f, 0f, texWood, 1f, 1f, 1f)
                }
                ObsKind.RAMP -> {
                    // Wooden launch ramp (Screenshot 2!)
                    drawBox(x, 0.52f, z, 1.6f, 0.16f, 2.6f, -24f, 0f, 0f, texWood, 1f, 0.95f, 0.85f)
                    drawBox(x, 0.32f, z - 0.9f, 1.5f, 0.64f, 0.2f, 0f, 0f, 0f, texCrate, 0.8f, 0.7f, 0.6f)
                }
                ObsKind.WOODEN_BRIDGE -> {
                    // Elevated wooden walkway with entry/exit ramps (Screenshot 2!)
                    drawBox(x, 1.32f, z, 1.75f, 0.18f, 6.8f, 0f, 0f, 0f, texWood, 1f, 0.95f, 0.88f)
                    drawBox(x, 0.68f, z + 4.7f, 1.75f, 0.16f, 3.0f, 26f, 0f, 0f, texWood, 0.95f, 0.9f, 0.82f)
                    drawBox(x, 0.68f, z - 4.7f, 1.75f, 0.16f, 3.0f, -26f, 0f, 0f, texWood, 0.95f, 0.9f, 0.82f)
                    // Support stilts
                    for (sz in listOf(-2.8f, 0f, 2.8f)) {
                        drawBox(x - 0.75f, 0.65f, z + sz, 0.16f, 1.3f, 0.16f, 0f, 0f, 0f, texWood, 0.6f, 0.5f, 0.4f)
                        drawBox(x + 0.75f, 0.65f, z + sz, 0.16f, 1.3f, 0.16f, 0f, 0f, 0f, texWood, 0.6f, 0.5f, 0.4f)
                    }
                }
                ObsKind.BODA -> {
                    drawBodaModel(x, z, 0f)
                    drawPersonSimple(x, 0.7f, z - 0.05f, 0.18f, 0.22f, 0.28f)
                }
            }
        }
    }

    private fun drawCollectibles3D() {
        val spin = (worldScroll * 18f) % 360f
        collectibles.forEach { col ->
            val x = col.lane * laneWidth
            val y = col.yOffset + sin((worldScroll * 0.4f + col.z).toDouble()).toFloat() * 0.12f
            when (col.kind) {
                ColKind.COIN -> drawDisc(x, y, col.z, 0.38f, 0.38f, 0.1f, spin, texGold, 1f, 0.92f, 0.25f)
                ColKind.ROLEX -> drawBox(x, y, col.z, 0.78f, 0.35f, 0.35f, 15f, spin, 10f, texGold, 0.95f, 0.72f, 0.28f)
                ColKind.HELMET -> drawBox(x, y, col.z, 0.58f, 0.52f, 0.58f, 0f, spin, 0f, texWhite, 0.15f, 0.65f, 0.95f)
            }
        }
    }

    private fun drawThugs3D() {
        // Thugs sprint close behind your shoulders when thugLead drops (Screenshots 1 & 3!)
        val trailZ = 0.85f + (hud.thugLead / 100f) * 3.9f
        drawArticulatedCharacter(
            x = playerX - 0.92f, y = 0f, z = trailZ,
            phase = runAnim + 0.6f, isSliding = false, lean = 0f,
            shirtR = 0.22f, shirtG = 0.34f, shirtB = 0.52f, // Denim jacket thug
            hasHood = true, isPlayer = false, hasShield = false
        )
        drawArticulatedCharacter(
            x = playerX + 0.92f, y = 0f, z = trailZ + 0.35f,
            phase = runAnim + 2.1f, isSliding = false, lean = 0f,
            shirtR = 0.45f, shirtG = 0.22f, shirtB = 0.18f, // Brown shirt thug
            hasHood = true, isPlayer = false, hasShield = false
        )
    }

    private fun drawRunner3D() {
        val floorY = currentFloorY()
        val isSliding = slideTimer > 0f && playerY <= floorY + 0.25f
        val targetX = playerLane * laneWidth
        val lean = ((targetX - playerX) * -10f).coerceIn(-18f, 18f)
        val hurtFlash = stumbleTimer > 0f && ((stumbleTimer * 12f).toInt() % 2 == 0)

        drawArticulatedCharacter(
            x = playerX, y = playerY, z = 0f,
            phase = runAnim, isSliding = isSliding, lean = lean,
            shirtR = if (hurtFlash) 1f else 0.95f,
            shirtG = if (hurtFlash) 0.4f else 0.95f,
            shirtB = if (hurtFlash) 0.4f else 0.95f,
            hasHood = false, isPlayer = true, hasShield = shieldTimer > 0f
        )
    }

    private fun drawArticulatedCharacter(
        x: Float, y: Float, z: Float,
        phase: Float, isSliding: Boolean, lean: Float,
        shirtR: Float, shirtG: Float, shirtB: Float,
        hasHood: Boolean, isPlayer: Boolean, hasShield: Boolean
    ) {
        drawPlane(x, y + 0.02f, z, 0.95f, 0.95f, texWhite, 0f, 0f, 0f, 0.42f)

        if (isSliding) {
            drawBox(x, y + 0.28f, z, 0.56f, 0.34f, 1.05f, 12f, 0f, lean, if (isPlayer) texKlaJersey else texWhite, shirtR, shirtG, shirtB)
            drawBox(x, y + 0.46f, z + 0.52f, 0.32f, 0.32f, 0.32f, 0f, 0f, 0f, texWhite, 0.32f, 0.19f, 0.12f)
            return
        }

        val swing = sin(phase.toDouble()).toFloat() * 45f
        val bob = abs(cos(phase.toDouble())).toFloat() * 0.1f

        drawLimb(x - 0.16f, y + 0.85f + bob, z, 0.18f, 0.82f, 0.2f, swing, 0.14f, 0.24f, 0.20f)
        drawLimb(x + 0.16f, y + 0.85f + bob, z, 0.18f, 0.82f, 0.2f, -swing, 0.14f, 0.24f, 0.20f)

        // Torso ("KLA" jersey on player!)
        drawBox(x, y + 1.22f + bob, z, 0.52f, 0.68f, 0.32f, 10f, 0f, lean, if (isPlayer) texKlaJersey else texWhite, shirtR, shirtG, shirtB)

        // Arms
        drawLimb(x - 0.35f, y + 1.48f + bob, z, 0.14f, 0.58f, 0.15f, -swing * 0.9f, 0.34f, 0.20f, 0.13f)
        drawLimb(x + 0.35f, y + 1.48f + bob, z, 0.14f, 0.58f, 0.15f, swing * 0.9f, 0.34f, 0.20f, 0.13f)

        // Head
        drawBox(x, y + 1.76f + bob, z - 0.04f, 0.32f, 0.34f, 0.32f, 6f, 0f, lean * 0.5f, texWhite, 0.32f, 0.19f, 0.12f)
        if (hasHood) {
            drawBox(x, y + 1.88f + bob, z, 0.36f, 0.22f, 0.36f, 0f, 0f, 0f, texWhite, 0.12f, 0.12f, 0.14f)
        } else {
            drawBox(x, y + 1.91f + bob, z - 0.03f, 0.33f, 0.12f, 0.33f, 6f, 0f, lean * 0.5f, texWhite, 0.08f, 0.06f, 0.05f)
        }

        if (hasShield) {
            drawPlane(x, y + 1.0f, z - 0.2f, 1.6f, 1.6f, texWhite, 0.2f, 0.7f, 1.0f, 0.28f)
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

    // --- PROCEDURAL TEXTURES (256x256) ---

    private fun initProceduralTextures() {
        texWhite = makeTex { c, _ -> c.drawColor(android.graphics.Color.WHITE) }

        texSky = makeTex { c, p ->
            p.shader = LinearGradient(
                0f, 0f, 0f, 256f,
                intArrayOf(
                    android.graphics.Color.rgb(74, 140, 195),
                    android.graphics.Color.rgb(245, 188, 108),
                    android.graphics.Color.rgb(252, 222, 165)
                ),
                null,
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, 256f, 256f, p)
        }

        texDirt = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(165, 94, 52))
            for (i in 0..500) {
                p.color = if (i % 2 == 0) android.graphics.Color.rgb(122, 64, 34) else android.graphics.Color.rgb(192, 118, 72)
                c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 5f + 1.5f, p)
            }
        }

        texMabati = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(138, 124, 116))
            for (x in 0 until 256 step 16) {
                p.color = android.graphics.Color.rgb(88, 72, 64)
                c.drawRect(x.toFloat(), 0f, x + 6f, 256f, p)
                p.color = android.graphics.Color.rgb(168, 154, 144)
                c.drawRect(x + 6f, 0f, x + 10f, 256f, p)
            }
            p.color = android.graphics.Color.argb(95, 145, 62, 25)
            repeat(18) { c.drawCircle(Random.nextFloat() * 256f, Random.nextFloat() * 256f, Random.nextFloat() * 28f + 10f, p) }
        }

        texWood = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(122, 84, 54))
            for (y in 0 until 256 step 32) {
                p.color = android.graphics.Color.rgb(72, 46, 28)
                c.drawRect(0f, y.toFloat(), 256f, y + 4f, p)
                p.color = android.graphics.Color.rgb(142, 100, 66)
                c.drawRect(0f, y + 5f, 256f, y + 28f, p)
            }
        }

        texMobileMoney = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(245, 198, 22))
            p.color = android.graphics.Color.rgb(18, 74, 145)
            c.drawRect(0f, 0f, 256f, 42f, p)
            c.drawRect(0f, 214f, 256f, 256f, p)
            p.color = android.graphics.Color.rgb(20, 20, 20)
            p.textSize = 32f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("MOBILE", 128f, 114f, p)
            c.drawText("MONEY", 128f, 154f, p)
        }

        texRolexSign = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(252, 208, 36))
            p.color = android.graphics.Color.rgb(198, 40, 40)
            c.drawRect(0f, 0f, 256f, 46f, p)
            p.color = android.graphics.Color.rgb(24, 24, 24)
            p.textSize = 34f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("ROLEX", 128f, 116f, p)
            p.textSize = 26f
            c.drawText("& CHIPS", 128f, 154f, p)
        }

        texSaloon = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(34, 98, 152))
            p.color = android.graphics.Color.WHITE
            p.textSize = 34f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("SALOON", 128f, 92f, p)
            p.color = android.graphics.Color.rgb(18, 28, 38)
            c.drawRect(64f, 128f, 192f, 256f, p)
        }

        texKlaJersey = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(30, 145, 72)) // Green runner tank top
            p.color = android.graphics.Color.rgb(255, 215, 50)
            p.textSize = 48f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("KLA", 128f, 138f, p)
        }

        texPlaster = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(162, 146, 128))
            p.color = android.graphics.Color.argb(65, 95, 128, 122)
            c.drawRect(0f, 150f, 256f, 256f, p)
            p.color = android.graphics.Color.rgb(42, 34, 28)
            c.drawRect(56f, 44f, 200f, 132f, p)
        }

        texCrate = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(172, 124, 72))
            p.color = android.graphics.Color.rgb(92, 62, 32)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 14f
            c.drawRect(7f, 7f, 249f, 249f, p)
            c.drawLine(0f, 0f, 256f, 256f, p)
            p.style = Paint.Style.FILL
            for (y in 40 until 220 step 42) c.drawRect(14f, y.toFloat(), 242f, y + 8f, p)
        }

        texCloth = makeTex { c, p ->
            c.drawColor(android.graphics.Color.WHITE)
            p.color = android.graphics.Color.argb(45, 0, 0, 0)
            for (x in 0 until 256 step 28) c.drawRect(x.toFloat(), 0f, x + 10f, 256f, p)
        }

        texGold = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(255, 215, 40))
            p.color = android.graphics.Color.rgb(218, 145, 10)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 22f
            c.drawOval(RectF(20f, 20f, 236f, 236f), p)
        }

        texLeaf = makeTex { c, p ->
            c.drawColor(android.graphics.Color.rgb(54, 136, 46))
            p.color = android.graphics.Color.rgb(88, 172, 68)
            c.drawRect(0f, 118f, 256f, 138f, p)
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
                vec3 sunDir = normalize(vec3(0.45, 0.82, 0.35));
                float diff = max(dot(normalize(vNormal), sunDir), 0.0);
                vec3 lit = texCol.rgb * (0.50 + 0.58 * diff);
                float fogFactor = clamp((vDepth - 16.0) / uFogDist, 0.0, 0.90);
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
