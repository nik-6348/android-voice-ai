package com.nik.voiceassistant.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nik.voiceassistant.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlin.math.sin

/*
 * Voice visuals that stay cheap: amplitudes and time are handed over as State and only read inside
 * draw lambdas, so a changing voice level redraws the orb without recomposing the screen around it,
 * and nothing asks for frames while there is nothing to animate.
 */

private const val ORB_AGSL_SHADER = """
uniform float2 uRes;
uniform float uTime;
uniform float uLevel;
uniform float3 uColor1;
uniform float3 uColor2;

half4 main(float2 fragCoord) {
    float2 uv = (fragCoord - 0.5 * uRes) / max(1.0, min(uRes.x, uRes.y));
    float d = length(uv) * 2.0;
    if (d > 1.0) return half4(0.0);

    float z = sqrt(max(0.0, 1.0 - d * d));
    float angle = atan(uv.y, uv.x);
    float wave1 = sin(uv.x * 5.0 + uTime * 2.2) * cos(uv.y * 5.0 - uTime * 1.7);
    float wave2 = sin(angle * 3.0 + uTime * 1.5 + d * 6.0 * (0.5 + uLevel));
    float plasma = clamp(0.5 + 0.35 * wave1 + 0.25 * wave2, 0.0, 1.0);

    float fresnel = pow(clamp(1.0 - z, 0.0, 1.0), 2.2);
    float spec = pow(clamp(dot(normalize(float3(uv, z)), normalize(float3(-0.35, -0.42, 0.84))), 0.0, 1.0), 16.0);

    float3 base = mix(uColor2 * 0.25, uColor1, plasma * 0.72 + fresnel * 0.65);
    float3 finalCol = base + float3(0.95, 0.98, 1.0) * spec * (0.28 + 0.35 * uLevel) + uColor1 * fresnel * (0.45 + 0.55 * uLevel);
    float alpha = smoothstep(1.0, 0.86, d) * (0.72 + 0.28 * fresnel);
    return half4(finalCol, alpha);
}
"""

/** Seconds that advance every frame, but only while [running]; read it in draw lambdas. */
@Composable
fun rememberFrameClock(running: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val base = time.floatValue
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> time.floatValue = base + (now - start) / 1_000_000_000f }
    }
    return time
}

/** A 0..1 voice level from a raw amplitude flow, smoothed; read it in draw lambdas only. */
@Composable
fun rememberVoiceLevel(amplitude: Flow<Float>, gain: Float = 7f): State<Float> {
    val level = remember { Animatable(0f) }
    LaunchedEffect(amplitude) {
        amplitude.collectLatest { level.animateTo((it * gain).coerceIn(0f, 1f), tween(120)) }
    }
    return level.asState()
}

/**
 * True while the amplitude is above [threshold], staying true for [holdMs] after it drops, so the
 * gaps between words don't flip "Speaking" on and off.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun Flow<Float>.activeWithHold(threshold: Float = 0.02f, holdMs: Long = 700): Flow<Boolean> =
    map { it > threshold }
        .distinctUntilChanged()
        .transformLatest { on ->
            if (!on) delay(holdMs)
            emit(on)
        }
        .distinctUntilChanged()

/** What the assistant is doing, as the orb shows it. */
enum class OrbMode(val animates: Boolean) {
    IDLE(false), CONNECTING(true), LISTENING(false), THINKING(true), SPEAKING(true), MUTED(false), ERROR(false)
}

/**
 * The assistant's hero: 3D volumetric AGSL glass plasma sphere (API 33+) + reactive audio ripples
 * and cyber Trishul emblem with directional smoked-glass rim light.
 */
@Composable
fun VoiceOrb(
    level: State<Float>,
    mode: OrbMode,
    modifier: Modifier = Modifier,
    clock: State<Float> = rememberFrameClock(mode.animates)
) {
    val scheme = MaterialTheme.colorScheme
    val c1 by animateColorAsState(
        when (mode) {
            OrbMode.ERROR -> scheme.error
            OrbMode.SPEAKING -> Color(0xFFFFD700) // Gold
            OrbMode.IDLE, OrbMode.MUTED -> Color(0xFF00E5FF) // Cyber Cyan
            else -> Color(0xFF00E5FF)
        }, tween(500), label = "orb1"
    )
    val c2 by animateColorAsState(
        when (mode) {
            OrbMode.ERROR -> scheme.errorContainer
            OrbMode.SPEAKING -> Color(0xFFFF9100)
            OrbMode.IDLE, OrbMode.MUTED -> Color(0xFF4353FF) // Electric Indigo
            else -> Color(0xFF9B72CB)
        }, tween(500), label = "orb2"
    )

    val lv = level.value
    val t = clock.value
    val sway = if (mode == OrbMode.SPEAKING) 0.03f * sin(t * 2.4f) else 0f
    val scaleFactor = 1f + 0.12f * lv + sway
    val runtimeShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(ORB_AGSL_SHADER) }.getOrNull()
        } else null
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        // Volumetric 3D AGSL halo + reactive audio ripples behind the logo
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r0 = size.minDimension / 2f
            val baseR = r0 * 0.72f
            val c = Offset(size.width / 2f, size.height / 2f)

            if (runtimeShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runtimeShader.setFloatUniform("uRes", size.width, size.height)
                runtimeShader.setFloatUniform("uTime", t)
                runtimeShader.setFloatUniform("uLevel", lv)
                runtimeShader.setFloatUniform("uColor1", c1.red, c1.green, c1.blue)
                runtimeShader.setFloatUniform("uColor2", c2.red, c2.green, c2.blue)
                drawCircle(
                    brush = ShaderBrush(runtimeShader),
                    radius = r0 * (0.94f + 0.06f * lv),
                    center = c
                )
            } else {
                // Outer reactive glow fallback (< Android 13)
                val halo = Brush.radialGradient(
                    listOf(c1.copy(alpha = 0.45f + 0.35f * lv), c2.copy(alpha = 0.18f), Color.Transparent),
                    center = c, radius = r0 * (0.85f + 0.25f * lv)
                )
                drawCircle(halo, r0, c)
            }

            // Orbital rings when active
            val stroke = Stroke(width = r0 * 0.032f)
            when (mode) {
                OrbMode.CONNECTING, OrbMode.THINKING -> {
                    val arc = Brush.sweepGradient(listOf(c1.copy(alpha = 0f), c1, c2, c1.copy(alpha = 0f)), center = c)
                    rotate(t * (if (mode == OrbMode.THINKING) 160f else 240f), c) {
                        drawCircle(arc, radius = baseR * 1.18f, center = c, style = stroke)
                    }
                }
                OrbMode.LISTENING -> {
                    drawCircle(
                        c1.copy(alpha = 0.35f + 0.45f * lv),
                        radius = baseR * (1.10f + 0.22f * lv),
                        center = c,
                        style = stroke
                    )
                    drawCircle(
                        c2.copy(alpha = 0.20f + 0.25f * lv),
                        radius = baseR * (1.22f + 0.28f * lv),
                        center = c,
                        style = Stroke(width = r0 * 0.022f)
                    )
                }
                OrbMode.SPEAKING -> {
                    drawCircle(
                        c1.copy(alpha = 0.42f + 0.42f * lv),
                        radius = baseR * (1.12f + 0.18f * lv),
                        center = c,
                        style = stroke
                    )
                }
                else -> {}
            }
        }

        // The Cyber Trishul Logo Image with audio reactivity & neon border
        Box(
            modifier = Modifier
                .fillMaxSize(0.76f)
                .graphicsLayer {
                    scaleX = scaleFactor
                    scaleY = scaleFactor
                }
                .clip(CircleShape)
                .background(Color(0xFF080C14))
                .border(
                    width = 2.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            c1.copy(alpha = 0.85f + 0.15f * lv),
                            c2.copy(alpha = 0.65f + 0.35f * lv)
                        )
                    ),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.app_logo),
                contentDescription = "Nik Voice Assistant",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Four rounded bars that move with the voice; flat dots when quiet. */
@Composable
fun VoiceBars(
    level: State<Float>,
    active: Boolean,
    clock: State<Float>,
    colors: List<Color>,
    idleColor: Color,
    modifier: Modifier = Modifier,
    width: Dp = 24.dp,
    height: Dp = 20.dp
) {
    Box(
        modifier.size(width, height).drawWithCache {
            val bar = size.width / 7f
            val gap = (size.width - bar * 4) / 3
            onDrawBehind {
                val amp = if (active) 0.2f + 0.8f * level.value else 0f
                for (i in 0 until 4) {
                    val wave = 0.5f + 0.5f * sin(clock.value * 9f + i * 1.3f)
                    val h = bar + (size.height - bar) * amp * (0.35f + 0.65f * wave)
                    drawRoundRect(
                        if (active) colors[i % colors.size] else idleColor,
                        topLeft = Offset(i * (bar + gap), (size.height - h) / 2),
                        size = Size(bar, h),
                        cornerRadius = CornerRadius(bar / 2)
                    )
                }
            }
        }
    )
}
