package com.example.kampaladash // <-- Update to match your project's package name

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF1A120B)) {
                    KampalaDashGame()
                }
            }
        }
    }
}

// --- GAME DATA & ENUMS ---

enum class GamePhase { MENU, PLAYING, PAUSED, GAME_OVER }

enum class ObstacleType {
    JERRYCAN,       // Yellow 20L jerrycan - Jump over
    MUD_PUDDLE,     // Trench/puddle - Jump over
    SIGIRI,         // Hot charcoal stove - Jump over
    HANGING_WIRE,   // Laundry / low pole - Slide under
    BODA_BODA       // Speeding motorcycle - Jump over (lethal if close!)
}

enum class CollectibleType {
    UGX_COIN,
    ROLEX,          // Energy + pushes thugs back
    HELMET_SHIELD   // Invincibility
}

data class Obstacle(
    var x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val type: ObstacleType,
    val speedMultiplier: Float = 1f,
    var hit: Boolean = false
)

data class Collectible(
    var x: Float,
    val y: Float,
    val radius: Float,
    val type: CollectibleType,
    var collected: Boolean = false
)

data class Shack(
    var x: Float,
    val width: Float,
    val height: Float,
    val wallColor: Color,
    val roofColor: Color,
    val hasWindow: Boolean
)

data class DustParticle(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var alpha: Float,
    var radius: Float
)

// --- GAME ENGINE (Runs in virtual 1000f height space) ---

class KampalaGameEngine {
    val virtualHeight = 1000f
    val groundY = 790f
    val playerBaseX = 290f

    var phase by mutableStateOf(GamePhase.MENU)
    var distanceMeters by mutableStateOf(0)
    var cashUgx by mutableStateOf(0)
    var highScoreMeters by mutableStateOf(0)
    var zoneName by mutableStateOf("KISENYI LANES")
    var statusBanner by mutableStateOf("")
    var statusBannerTimer = 0f

    // Player physics
    var playerY = groundY
    var playerVy = 0f
    var jumpsUsed = 0
    var slideTimer = 0f
    var shieldTimer = 0f
    var stumbleTimer = 0f
    var runAnimTime = 0f

    // Chase mechanic: 100 = safe lead, 0 = robbed!
    var thugLead by mutableStateOf(72f)
    var screenShake = 0f
    var deathReason by mutableStateOf("The thugs cornered you and grabbed your phone!")

    // World scrolling
    private var worldDistance = 0f
    var baseSpeed = 460f
    private var obstacleSpawnTimer = 1.4f
    private var collectibleSpawnTimer = 0.9f
    var bodaWarningTimer = 0f
    private var pendingBoda = false

    val obstacles = mutableListOf<Obstacle>()
    val collectibles = mutableListOf<Collectible>()
    val shacks = mutableListOf<Shack>()
    val dust = mutableListOf<DustParticle>()

    private val shackWallColors = listOf(
        Color(0xFF7B5E48), Color(0xFF8C6D53), Color(0xFF5D6D7E),
        Color(0xFF935116), Color(0xFF6E6E6E)
    )
    private val roofColors = listOf(
        Color(0xFFA04000), Color(0xFF7F8C8D), Color(0xFF641E16), Color(0xFF4D5656)
    )

    init {
        initScenery()
    }

    private fun initScenery() {
        shacks.clear()
        var x = -100f
        repeat(12) {
            val w = Random.nextFloat() * 110f + 130f
            val h = Random.nextFloat() * 130f + 160f
            shacks.add(
                Shack(
                    x = x,
                    width = w,
                    height = h,
                    wallColor = shackWallColors.random(),
                    roofColor = roofColors.random(),
                    hasWindow = Random.nextBoolean()
                )
            )
            x += w + Random.nextFloat() * 25f + 10f
        }
    }

    fun startNewGame() {
        worldDistance = 0f
        distanceMeters = 0
        cashUgx = 0
        baseSpeed = 470f
        playerY = groundY
        playerVy = 0f
        jumpsUsed = 0
        slideTimer = 0f
        shieldTimer = 0f
        stumbleTimer = 0f
        thugLead = 75f
        screenShake = 0f
        obstacleSpawnTimer = 1.2f
        collectibleSpawnTimer = 0.7f
        bodaWarningTimer = 0f
        pendingBoda = false
        statusBanner = "RUN! KEEP YOUR PHONE SAFE!"
        statusBannerTimer = 2.2f
        zoneName = "KISENYI LANES"

        obstacles.clear()
        collectibles.clear()
        dust.clear()
        initScenery()
        phase = GamePhase.PLAYING
    }

    fun jump(onAction: () -> Unit) {
        if (phase != GamePhase.PLAYING) return
        if (jumpsUsed < 2) {
            slideTimer = 0f
            playerVy = if (jumpsUsed == 0) -960f else -840f
            jumpsUsed++
            spawnDust(playerBaseX, playerY, 6)
            onAction()
        }
    }

    fun slide(onAction: () -> Unit) {
        if (phase != GamePhase.PLAYING) return
        if (playerY < groundY - 5f) {
            // Fast-fall if in the air
            playerVy = max(playerVy, 750f)
        }
        slideTimer = 0.65f
        onAction()
    }

    fun update(
        dt: Float,
        virtualWidth: Float,
        onCoin: () -> Unit,
        onHit: () -> Unit,
        onGameOver: (Int) -> Unit
    ) {
        if (phase != GamePhase.PLAYING) return

        val currentSpeed = baseSpeed * (if (stumbleTimer > 0f) 0.68f else 1f) *
                (if (shieldTimer > 0f) 1.22f else 1f)

        worldDistance += currentSpeed * dt
        distanceMeters = (worldDistance / 40f).toInt()
        baseSpeed = min(920f, 470f + distanceMeters * 0.42f)
        runAnimTime += dt * (currentSpeed / 360f)

        // Zone progression
        zoneName = when {
            distanceMeters < 300 -> "KISENYI LANES"
            distanceMeters < 700 -> "KATWE MARKET"
            else -> "BWAISE RUSH HOUR"
        }

        // Timers
        if (slideTimer > 0f) slideTimer = max(0f, slideTimer - dt)
        if (shieldTimer > 0f) shieldTimer = max(0f, shieldTimer - dt)
        if (stumbleTimer > 0f) stumbleTimer = max(0f, stumbleTimer - dt)
        if (screenShake > 0f) screenShake = max(0f, screenShake - dt * 28f)
        if (statusBannerTimer > 0f) statusBannerTimer = max(0f, statusBannerTimer - dt)

        // Slowly recover lead when running cleanly
        if (stumbleTimer <= 0f) {
            thugLead = min(100f, thugLead + dt * 2.8f)
        }

        // Player vertical physics
        val gravity = 2500f
        playerVy += gravity * dt
        playerY += playerVy * dt
        if (playerY >= groundY) {
            if (jumpsUsed > 0) spawnDust(playerBaseX, groundY, 4)
            playerY = groundY
            playerVy = 0f
            jumpsUsed = 0
        }

        // Running dust
        if (playerY >= groundY - 2f && Random.nextFloat() < 0.35f) {
            dust.add(
                DustParticle(
                    x = playerBaseX - 18f,
                    y = groundY - Random.nextFloat() * 8f,
                    vx = -currentSpeed * 0.45f,
                    vy = -Random.nextFloat() * 45f - 10f,
                    alpha = 0.6f,
                    radius = Random.nextFloat() * 6f + 4f
                )
            )
        }
        dust.forEach {
            it.x += it.vx * dt
            it.y += it.vy * dt
            it.alpha -= dt * 1.4f
        }
        dust.removeAll { it.alpha <= 0f }

        // Scroll background shacks
        shacks.forEach { it.x -= currentSpeed * 0.45f * dt }
        if (shacks.isNotEmpty() && shacks.first().x + shacks.first().width < -60f) {
            shacks.removeAt(0)
            val last = shacks.last()
            val w = Random.nextFloat() * 120f + 130f
            val h = Random.nextFloat() * 140f + 160f
            shacks.add(
                Shack(
                    x = last.x + last.width + Random.nextFloat() * 25f + 8f,
                    width = w,
                    height = h,
                    wallColor = shackWallColors.random(),
                    roofColor = roofColors.random(),
                    hasWindow = Random.nextBoolean()
                )
            )
        }

        // Boda warning & spawning
        if (pendingBoda) {
            bodaWarningTimer -= dt
            if (bodaWarningTimer <= 0f) {
                pendingBoda = false
                obstacles.add(
                    Obstacle(
                        x = virtualWidth + 60f,
                        y = groundY,
                        width = 115f,
                        height = 75f,
                        type = ObstacleType.BODA_BODA,
                        speedMultiplier = 1.65f
                    )
                )
            }
        }

        // Spawn obstacles
        obstacleSpawnTimer -= dt
        if (obstacleSpawnTimer <= 0f && !pendingBoda) {
            val minGap = max(0.75f, 1.55f - distanceMeters * 0.0007f)
            obstacleSpawnTimer = minGap + Random.nextFloat() * 0.7f
            spawnObstacle(virtualWidth)
        }

        // Spawn collectibles
        collectibleSpawnTimer -= dt
        if (collectibleSpawnTimer <= 0f) {
            collectibleSpawnTimer = 0.9f + Random.nextFloat() * 1.1f
            spawnCollectible(virtualWidth)
        }

        // Player hitbox
        val isSliding = slideTimer > 0f && playerY >= groundY - 10f
        val pHeight = if (isSliding) 48f else 102f
        val pWidth = if (isSliding) 66f else 44f
        val pLeft = playerBaseX - pWidth / 2f
        val pRight = playerBaseX + pWidth / 2f
        val pBottom = playerY
        val pTop = playerY - pHeight

        // Update obstacles & check collisions
        obstacles.forEach { obs ->
            obs.x -= currentSpeed * obs.speedMultiplier * dt
            if (!obs.hit) {
                val oLeft = obs.x + 8f
                val oRight = obs.x + obs.width - 8f
                val oBottom = obs.y
                val oTop = obs.y - obs.height + 6f

                if (pRight > oLeft && pLeft < oRight && pBottom > oTop && pTop < oBottom) {
                    obs.hit = true
                    if (shieldTimer > 0f) {
                        // Smash through obstacle with shield!
                        screenShake = 6f
                        cashUgx += 500
                        onCoin()
                    } else {
                        handleHit(obs, onHit, onGameOver)
                    }
                }
            }
        }
        obstacles.removeAll { it.x + it.width < -120f }

        // Update collectibles
        collectibles.forEach { col ->
            col.x -= currentSpeed * dt
            if (!col.collected) {
                val cx = col.x
                val cy = col.y
                val closestX = cx.coerceIn(pLeft, pRight)
                val closestY = cy.coerceIn(pTop, pBottom)
                val dx = cx - closestX
                val dy = cy - closestY
                if (dx * dx + dy * dy <= col.radius * col.radius) {
                    col.collected = true
                    onCoin()
                    when (col.type) {
                        CollectibleType.UGX_COIN -> cashUgx += 1000
                        CollectibleType.ROLEX -> {
                            thugLead = min(100f, thugLead + 24f)
                            cashUgx += 2000
                            statusBanner = "ROLEX BOOST! +STAMINA"
                            statusBannerTimer = 1.6f
                        }
                        CollectibleType.HELMET_SHIELD -> {
                            shieldTimer = 5.0f
                            statusBanner = "BODA HELMET SHIELD!"
                            statusBannerTimer = 1.8f
                        }
                    }
                }
            }
        }
        collectibles.removeAll { it.collected || it.x < -80f }
    }

    private fun handleHit(
        obs: Obstacle,
        onHit: () -> Unit,
        onGameOver: (Int) -> Unit
    ) {
        onHit()
        screenShake = 14f
        stumbleTimer = 0.7f

        val damage = when (obs.type) {
            ObstacleType.BODA_BODA -> 55f
            ObstacleType.SIGIRI -> 40f
            else -> 32f
        }
        thugLead -= damage

        if (thugLead <= 0f) {
            thugLead = 0f
            deathReason = when (obs.type) {
                ObstacleType.BODA_BODA -> "A speeding boda clipped you and the thugs caught up!"
                ObstacleType.SIGIRI -> "You tripped over a hot sigiri and got cornered!"
                ObstacleType.HANGING_WIRE -> "Laundry line clotheslined you right into the muggers!"
                else -> "You stumbled and the thugs grabbed your bag & phone!"
            }
            if (distanceMeters > highScoreMeters) {
                highScoreMeters = distanceMeters
            }
            phase = GamePhase.GAME_OVER
            onGameOver(highScoreMeters)
        } else {
            statusBanner = if (thugLead < 35f) "WATCH OUT! THEY'RE RIGHT BEHIND YOU!" else "STUMBLED! KEEP MOVING!"
            statusBannerTimer = 1.5f
        }
    }

    private fun spawnObstacle(virtualWidth: Float) {
        val roll = Random.nextFloat()
        val spawnX = virtualWidth + 60f

        when {
            roll < 0.24f -> obstacles.add(
                Obstacle(spawnX, groundY, 54f, 68f, ObstacleType.JERRYCAN)
            )
            roll < 0.45f -> obstacles.add(
                Obstacle(spawnX, groundY + 4f, 98f, 26f, ObstacleType.MUD_PUDDLE)
            )
            roll < 0.64f -> obstacles.add(
                Obstacle(spawnX, groundY, 58f, 60f, ObstacleType.SIGIRI)
            )
            roll < 0.84f -> {
                // High hanging wire/laundry that requires sliding under (bottom at groundY - 62)
                obstacles.add(
                    Obstacle(spawnX, groundY - 64f, 96f, 130f, ObstacleType.HANGING_WIRE)
                )
            }
            else -> {
                // Boda-boda with fair 0.75s warning beep
                pendingBoda = true
                bodaWarningTimer = 0.75f
            }
        }
    }

    private fun spawnCollectible(virtualWidth: Float) {
        val spawnX = virtualWidth + 70f
        val roll = Random.nextFloat()
        val type = when {
            roll < 0.80f -> CollectibleType.UGX_COIN
            roll < 0.93f -> CollectibleType.ROLEX
            else -> CollectibleType.HELMET_SHIELD
        }
        val heightChoice = listOf(groundY - 50f, groundY - 140f, groundY - 210f).random()
        if (type == CollectibleType.UGX_COIN) {
            // Spawn a short arc of 3 coins
            repeat(3) { idx ->
                collectibles.add(
                    Collectible(
                        x = spawnX + idx * 55f,
                        y = heightChoice - (if (idx == 1) 25f else 0f),
                        radius = 22f,
                        type = CollectibleType.UGX_COIN
                    )
                )
            }
        } else {
            collectibles.add(
                Collectible(
                    x = spawnX,
                    y = heightChoice,
                    radius = 26f,
                    type = type
                )
            )
        }
    }

    private fun spawnDust(x: Float, y: Float, count: Int) {
        repeat(count) {
            dust.add(
                DustParticle(
                    x = x + Random.nextFloat() * 20f - 10f,
                    y = y - Random.nextFloat() * 10f,
                    vx = -Random.nextFloat() * 140f - 40f,
                    vy = -Random.nextFloat() * 90f - 20f,
                    alpha = 0.75f,
                    radius = Random.nextFloat() * 7f + 4f
                )
            )
        }
    }
}

// --- MAIN COMPOSABLE UI ---

@Composable
fun KampalaDashGame() {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val prefs = remember { context.getSharedPreferences("kampala_dash_prefs", Context.MODE_PRIVATE) }

    val engine = remember {
        KampalaGameEngine().apply {
            highScoreMeters = prefs.getInt("high_score", 0)
        }
    }

    var frameTick by remember { mutableStateOf(0L) }

    // 60+ FPS Game Loop
    LaunchedEffect(engine.phase) {
        var lastNanos = 0L
        while (engine.phase == GamePhase.PLAYING) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                    // Estimate virtual width using display metrics for spawn edge
                    val dm = context.resources.displayMetrics
                    val virtualW = (dm.widthPixels.toFloat() / dm.heightPixels.toFloat()) * engine.virtualHeight
                    engine.update(
                        dt = dt,
                        virtualWidth = max(virtualW, 600f),
                        onCoin = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                        onHit = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onGameOver = { best ->
                            prefs.edit().putInt("high_score", best).apply()
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    )
                    frameTick = now
                }
                lastNanos = now
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(engine.phase) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startY = down.position.y
                    var handledSwipe = false
                    val swipeThreshold = 42f

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) {
                            if (!handledSwipe) {
                                // Quick tap -> Jump!
                                engine.jump {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            break
                        }
                        val dy = change.position.y - startY
                        if (!handledSwipe && dy > swipeThreshold) {
                            handledSwipe = true
                            engine.slide {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        } else if (!handledSwipe && dy < -swipeThreshold) {
                            handledSwipe = true
                            engine.jump {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                }
            }
    ) {
        // --- GAME CANVAS ---
        Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick // Ensures Canvas redraws every frame

            val scale = size.height / engine.virtualHeight
            val virtualWidth = size.width / scale

            val shakeX = if (engine.screenShake > 0f) (Random.nextFloat() - 0.5f) * engine.screenShake else 0f
            val shakeY = if (engine.screenShake > 0f) (Random.nextFloat() - 0.5f) * engine.screenShake else 0f

            withTransform({
                scale(scale, scale, pivot = Offset.Zero)
                translate(shakeX, shakeY)
            }) {
                drawKampalaSkyAndHills(engine, virtualWidth)
                drawShacks(engine)
                drawMurramRoad(engine, virtualWidth)
                drawDust(engine)
                drawCollectibles(engine)
                drawObstacles(engine)
                drawThugs(engine)
                drawPlayer(engine)
            }
        }

        // --- HUD OVERLAY (WHEN PLAYING / PAUSED) ---
        if (engine.phase == GamePhase.PLAYING || engine.phase == GamePhase.PAUSED) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Distance & Cash Pill
                    Column(
                        modifier = Modifier
                            .background(Color(0xAA1A120B), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "${engine.distanceMeters} m  •  ${engine.zoneName}",
                            color = Color(0xFFFFD54F),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "UGX ${engine.cashUgx}",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                    }

                    // Pause Button
                    Button(
                        onClick = {
                            engine.phase = if (engine.phase == GamePhase.PLAYING) GamePhase.PAUSED else GamePhase.PLAYING
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xCC2C1E14)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = if (engine.phase == GamePhase.PAUSED) "RESUME" else "PAUSE",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Thug Danger Bar
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "THUG GAP",
                        color = if (engine.thugLead < 35f) Color(0xFFFF5252) else Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    LinearProgressIndicator(
                        progress = { (engine.thugLead / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .width(150.dp)
                            .height(10.dp),
                        color = when {
                            engine.thugLead < 35f -> Color(0xFFFF5252)
                            engine.thugLead < 65f -> Color(0xFFFFB300)
                            else -> Color(0xFF66BB6A)
                        },
                        trackColor = Color(0x66000000)
                    )
                }

                // Boda-Boda Incoming Alert
                if (engine.bodaWarningTimer > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Text(
                            text = "⚠ BODA INCOMING! JUMP!",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp,
                            modifier = Modifier
                                .background(Color(0xFFD32F2F), RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // Status Banner
                if (engine.statusBannerTimer > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = engine.statusBanner,
                            color = Color(0xFFFFF59D),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .background(Color(0xB3000000), RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // --- MENU OVERLAY ---
        if (engine.phase == GamePhase.MENU) {
            OverlayCard(
                title = "KAMPALA DASH",
                subtitle = "Slum Escape",
                body = "Muggers are chasing you through the alleys!\n\n" +
                        "• TAP or SWIPE UP to Jump (Double-jump enabled)\n" +
                        "• SWIPE DOWN to Slide under laundry lines\n" +
                        "• Grab ROLEX wraps to push thugs back\n" +
                        "• Watch out for speeding Boda-Bodas!",
                statLine = "Best Run: ${engine.highScoreMeters} m",
                buttonText = "START RUNNING",
                onAction = { engine.startNewGame() }
            )
        }

        // --- PAUSED OVERLAY ---
        if (engine.phase == GamePhase.PAUSED) {
            OverlayCard(
                title = "GAME PAUSED",
                subtitle = "Catch your breath",
                body = "Distance: ${engine.distanceMeters} m\nCash Protected: UGX ${engine.cashUgx}",
                statLine = "Thugs are still waiting!",
                buttonText = "RESUME RUN",
                onAction = { engine.phase = GamePhase.PLAYING }
            )
        }

        // --- GAME OVER OVERLAY ---
        if (engine.phase == GamePhase.GAME_OVER) {
            OverlayCard(
                title = "ROBBED!",
                subtitle = engine.deathReason,
                body = "Distance Escaped: ${engine.distanceMeters} m\nCash Collected: UGX ${engine.cashUgx}",
                statLine = "Record Distance: ${engine.highScoreMeters} m",
                buttonText = "RUN AGAIN",
                onAction = { engine.startNewGame() }
            )
        }
    }
}

@Composable
private fun OverlayCard(
    title: String,
    subtitle: String,
    body: String,
    statLine: String,
    buttonText: String,
    onAction: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAA000000)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 400.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF281B12))
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    color = Color(0xFFFFCA28),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 30.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    color = Color(0xFFFFAB91),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = body,
                    color = Color(0xFFEDE0D4),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = statLine,
                    color = Color(0xFF81C784),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = buttonText,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp
                    )
                }
            }
        }
    }
}

// --- CANVAS DRAWING FUNCTIONS ---

private fun DrawScope.drawKampalaSkyAndHills(engine: KampalaGameEngine, virtualWidth: Float) {
    // Shift sky color smoothly from warm afternoon -> sunset -> dusk
    val progress = (engine.distanceMeters / 800f).coerceIn(0f, 1f)
    val topSky = lerp(Color(0xFF2980B9), Color(0xFF141829), progress)
    val horizonSky = lerp(Color(0xFFF39C12), Color(0xFF6A2C40), progress)

    drawRect(
        brush = Brush.verticalGradient(listOf(topSky, horizonSky)),
        size = Size(virtualWidth, engine.groundY)
    )

    // Sun / Dusk Moon
    val sunColor = lerp(Color(0xFFFFEE58), Color(0xFFFF7043), progress)
    drawCircle(
        color = sunColor.copy(alpha = 0.85f),
        radius = 65f,
        center = Offset(virtualWidth * 0.78f, 180f + progress * 140f)
    )

    // Distant Kampala Hills (Makerere / Old Kampala silhouette)
    val hillPath = Path().apply {
        moveTo(0f, engine.groundY)
        lineTo(0f, 600f)
        quadraticTo(virtualWidth * 0.2f, 510f, virtualWidth * 0.45f, 585f)
        quadraticTo(virtualWidth * 0.72f, 495f, virtualWidth, 580f)
        lineTo(virtualWidth, engine.groundY)
        close()
    }
    drawPath(hillPath, color = Color(0xFF3E2723).copy(alpha = 0.65f))
}

private fun DrawScope.drawShacks(engine: KampalaGameEngine) {
    val isNight = engine.distanceMeters >= 650
    engine.shacks.forEach { shack ->
        val topY = engine.groundY - shack.height
        // Shack wall
        drawRect(
            color = shack.wallColor,
            topLeft = Offset(shack.x, topY),
            size = Size(shack.width, shack.height)
        )
        // Corrugated mabati roof
        drawRect(
            color = shack.roofColor,
            topLeft = Offset(shack.x - 8f, topY - 16f),
            size = Size(shack.width + 16f, 22f)
        )
        // Wooden door
        drawRect(
            color = Color(0xFF2E1B0F),
            topLeft = Offset(shack.x + 18f, engine.groundY - 95f),
            size = Size(44f, 95f)
        )
        // Window (glows warm yellow at night)
        if (shack.hasWindow) {
            drawRect(
                color = if (isNight) Color(0xFFFFD54F) else Color(0xFF1F1610),
                topLeft = Offset(shack.x + shack.width - 54f, topY + 42f),
                size = Size(32f, 32f)
            )
        }
    }
}

private fun DrawScope.drawMurramRoad(engine: KampalaGameEngine, virtualWidth: Float) {
    // Reddish-brown Kampala murram earth
    drawRect(
        color = Color(0xFF7B3F20),
        topLeft = Offset(0f, engine.groundY),
        size = Size(virtualWidth, engine.virtualHeight - engine.groundY)
    )
    // Darker roadside curb
    drawRect(
        color = Color(0xFF522813),
        topLeft = Offset(0f, engine.groundY),
        size = Size(virtualWidth, 12f)
    )
    // Scrolling gravel/pebbles
    val offset = ((engine.distanceMeters * 40f) % 120f)
    var gx = -offset
    while (gx < virtualWidth) {
        drawCircle(
            color = Color(0xFF5C2D16),
            radius = 5f,
            center = Offset(gx, engine.groundY + 45f)
        )
        drawCircle(
            color = Color(0xFF9C542F),
            radius = 4f,
            center = Offset(gx + 55f, engine.groundY + 85f)
        )
        gx += 120f
    }
}

private fun DrawScope.drawDust(engine: KampalaGameEngine) {
    engine.dust.forEach { d ->
        drawCircle(
            color = Color(0xFFD7A88C).copy(alpha = d.alpha.coerceIn(0f, 1f)),
            radius = d.radius,
            center = Offset(d.x, d.y)
        )
    }
}

private fun DrawScope.drawCollectibles(engine: KampalaGameEngine) {
    engine.collectibles.forEach { col ->
        when (col.type) {
            CollectibleType.UGX_COIN -> {
                drawCircle(Color(0xFFFFB300), col.radius, Offset(col.x, col.y))
                drawCircle(Color(0xFFFFE082), col.radius * 0.72f, Offset(col.x, col.y))
            }
            CollectibleType.ROLEX -> {
                // Warm golden rolled chapati
                drawRoundRect(
                    color = Color(0xFFE6A13C),
                    topLeft = Offset(col.x - 24f, col.y - 14f),
                    size = Size(48f, 28f),
                    cornerRadius = CornerRadius(14f, 14f)
                )
                drawCircle(Color(0xFF66BB6A), 7f, Offset(col.x + 14f, col.y))
            }
            CollectibleType.HELMET_SHIELD -> {
                drawCircle(Color(0xFF0288D1), col.radius, Offset(col.x, col.y))
                drawArc(
                    color = Color.White,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = Offset(col.x - 16f, col.y - 14f),
                    size = Size(32f, 28f)
                )
            }
        }
    }
}

private fun DrawScope.drawObstacles(engine: KampalaGameEngine) {
    engine.obstacles.forEach { obs ->
        when (obs.type) {
            ObstacleType.JERRYCAN -> {
                // Iconic yellow 20L jerrycan
                drawRoundRect(
                    color = Color(0xFFFFD600),
                    topLeft = Offset(obs.x, obs.y - obs.height),
                    size = Size(obs.width, obs.height),
                    cornerRadius = CornerRadius(10f, 10f)
                )
                drawRect(
                    color = Color(0xFFD32F2F),
                    topLeft = Offset(obs.x + 10f, obs.y - obs.height - 8f),
                    size = Size(14f, 10f)
                )
                drawRect(
                    color = Color(0xFF7B3F20),
                    topLeft = Offset(obs.x + 28f, obs.y - obs.height + 8f),
                    size = Size(16f, 14f)
                )
            }
            ObstacleType.MUD_PUDDLE -> {
                drawOval(
                    color = Color(0xFF3E2723),
                    topLeft = Offset(obs.x, obs.y - obs.height),
                    size = Size(obs.width, obs.height)
                )
                drawOval(
                    color = Color(0xFF5D4037),
                    topLeft = Offset(obs.x + 12f, obs.y - obs.height + 5f),
                    size = Size(obs.width - 24f, obs.height * 0.45f)
                )
            }
            ObstacleType.SIGIRI -> {
                // Metal charcoal stove with glowing red coals
                drawRoundRect(
                    color = Color(0xFF37474F),
                    topLeft = Offset(obs.x, obs.y - obs.height + 10f),
                    size = Size(obs.width, obs.height - 10f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawOval(
                    color = Color(0xFFFF3D00),
                    topLeft = Offset(obs.x + 6f, obs.y - obs.height),
                    size = Size(obs.width - 12f, 18f)
                )
            }
            ObstacleType.HANGING_WIRE -> {
                // Wooden poles & hanging laundry clothes
                val wireY = obs.y - obs.height + 24f
                drawLine(
                    color = Color(0xFF212121),
                    start = Offset(obs.x, wireY),
                    end = Offset(obs.x + obs.width, wireY),
                    strokeWidth = 4f
                )
                // Hanging shirts/cloth
                drawRect(
                    color = Color(0xFFE53935),
                    topLeft = Offset(obs.x + 12f, wireY),
                    size = Size(28f, obs.height - 24f)
                )
                drawRect(
                    color = Color(0xFF1E88E5),
                    topLeft = Offset(obs.x + 52f, wireY),
                    size = Size(32f, obs.height - 30f)
                )
            }
            ObstacleType.BODA_BODA -> {
                val baseY = obs.y
                // Wheels
                drawCircle(Color(0xFF111111), 20f, Offset(obs.x + 22f, baseY - 20f))
                drawCircle(Color(0xFF111111), 20f, Offset(obs.x + obs.width - 22f, baseY - 20f))
                // Red/Black bike frame
                drawRoundRect(
                    color = Color(0xFFC62828),
                    topLeft = Offset(obs.x + 16f, baseY - 52f),
                    size = Size(obs.width - 32f, 24f),
                    cornerRadius = CornerRadius(8f, 8f)
                )
                // Headlight beam
                drawCircle(Color(0xFFFFF59D), 8f, Offset(obs.x + 10f, baseY - 46f))
                // Rider silhouette
                drawCircle(Color(0xFF263238), 13f, Offset(obs.x + 56f, baseY - 82f))
                drawLine(
                    color = Color(0xFF455A64),
                    start = Offset(obs.x + 58f, baseY - 68f),
                    end = Offset(obs.x + 34f, baseY - 50f),
                    strokeWidth = 10f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

private fun DrawScope.drawThugs(engine: KampalaGameEngine) {
    // Thugs get closer to playerBaseX as thugLead approaches 0
    val leadPixels = (engine.thugLead / 100f) * 210f
    val leadThugX = engine.playerBaseX - 52f - leadPixels

    // Draw 2 chasing thugs
    drawRunnerCharacter(
        x = leadThugX,
        y = engine.groundY,
        animPhase = engine.runAnimTime + 0.5f,
        isSliding = false,
        shirtColor = Color(0xFF212121),
        skinColor = Color(0xFF4E342E),
        hasHoodie = true,
        hasShield = false
    )
    drawRunnerCharacter(
        x = leadThugX - 56f,
        y = engine.groundY,
        animPhase = engine.runAnimTime + 1.8f,
        isSliding = false,
        shirtColor = Color(0xFF4A148C),
        skinColor = Color(0xFF3E2723),
        hasHoodie = true,
        hasShield = false
    )
}

private fun DrawScope.drawPlayer(engine: KampalaGameEngine) {
    val isSliding = engine.slideTimer > 0f && engine.playerY >= engine.groundY - 10f
    drawRunnerCharacter(
        x = engine.playerBaseX,
        y = engine.playerY,
        animPhase = engine.runAnimTime,
        isSliding = isSliding,
        shirtColor = if (engine.stumbleTimer > 0f) Color(0xFFFF5252) else Color(0xFF00897B),
        skinColor = Color(0xFF5D4037),
        hasHoodie = false,
        hasShield = engine.shieldTimer > 0f
    )
}

private fun DrawScope.drawRunnerCharacter(
    x: Float,
    y: Float,
    animPhase: Float,
    isSliding: Boolean,
    shirtColor: Color,
    skinColor: Color,
    hasHoodie: Boolean,
    hasShield: Boolean
) {
    if (isSliding) {
        // Low horizontal slide pose
        drawRoundRect(
            color = shirtColor,
            topLeft = Offset(x - 32f, y - 34f),
            size = Size(54f, 22f),
            cornerRadius = CornerRadius(10f, 10f)
        )
        drawCircle(skinColor, 14f, Offset(x - 24f, y - 40f))
        drawLine(
            color = Color(0xFF1A237E),
            start = Offset(x + 18f, y - 22f),
            end = Offset(x + 42f, y - 10f),
            strokeWidth = 10f,
            cap = StrokeCap.Round
        )
        return
    }

    val swing = sin(animPhase * 9f) * 24f

    // Legs
    drawLine(
        color = Color(0xFF1A237E),
        start = Offset(x, y - 42f),
        end = Offset(x + swing, y - 4f),
        strokeWidth = 11f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = Color(0xFF283593),
        start = Offset(x, y - 42f),
        end = Offset(x - swing, y - 4f),
        strokeWidth = 11f,
        cap = StrokeCap.Round
    )

    // Torso
    drawRoundRect(
        color = shirtColor,
        topLeft = Offset(x - 15f, y - 82f),
        size = Size(30f, 44f),
        cornerRadius = CornerRadius(10f, 10f)
    )

    // Backpack (only on player)
    if (!hasHoodie) {
        drawRoundRect(
            color = Color(0xFFFF8F00),
            topLeft = Offset(x - 24f, y - 78f),
            size = Size(12f, 32f),
            cornerRadius = CornerRadius(5f, 5f)
        )
    }

    // Arm
    drawLine(
        color = skinColor,
        start = Offset(x + 2f, y - 74f),
        end = Offset(x - swing * 0.8f + 10f, y - 48f),
        strokeWidth = 8f,
        cap = StrokeCap.Round
    )

    // Head
    drawCircle(skinColor, 15f, Offset(x + 2f, y - 96f))

    if (hasHoodie) {
        drawArc(
            color = shirtColor,
            startAngle = 140f,
            sweepAngle = 210f,
            useCenter = true,
            topLeft = Offset(x - 16f, y - 114f),
            size = Size(34f, 34f)
        )
    }

    // Shield Aura
    if (hasShield) {
        drawCircle(
            color = Color(0xFF29B6F6).copy(alpha = 0.35f),
            radius = 64f,
            center = Offset(x, y - 55f)
        )
        drawCircle(
            color = Color(0xFF4FC3F7),
            radius = 64f,
            center = Offset(x, y - 55f),
            style = Stroke(width = 4f)
        )
    }
}
