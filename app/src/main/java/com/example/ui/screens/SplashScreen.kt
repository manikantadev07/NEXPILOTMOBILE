package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.audio.SplashAudioPlayer
import com.example.ui.components.NexPilotCursorMascot
import com.example.ui.theme.OledBlack
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.PureWhite
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Slow, serene Splash animation matching Screenshot 1:
 * 1. Exact 3D mascot slowly glides down from the top to the center with soft ambient BGM + whoosh.
 * 2. One deliberate, smooth vertical top-to-bottom blink of both black oval eyes with glassy blip.
 * 3. "NexPilot" appears smoothly letter-by-letter with rising soft "zhup!" pops and zero layout shift.
 * 4. "MOBILE" fades in gently underneath with a shimmering chord.
 * 5. Hold briefly, then route automatically.
 */
@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val context = LocalContext.current
    val audioPlayer = remember(context) { SplashAudioPlayer(context) }

    DisposableEffect(audioPlayer) {
        onDispose { audioPlayer.release() }
    }

    val brandText = stringResource(R.string.brand_title)
    val glideOffsetY = remember { Animatable(-340f) }
    val blinkProgress = remember { Animatable(0f) }
    val letterProgress = remember(brandText) { List(brandText.length) { Animatable(0f) } }
    val subtitleAlpha = remember { Animatable(0f) }

    LaunchedEffect(brandText, audioPlayer) {
        // Start ambient pad immediately to wake up the speaker / virtual emulator audio sink
        audioPlayer.startBgm()
        delay(120L)
        audioPlayer.playGlide()

        // 1. Slow graceful glide from top down to center, stopping completely still
        glideOffsetY.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                durationMillis = 1500,
                easing = CubicBezierEasing(0.18f, 0.90f, 0.28f, 1.0f),
            ),
        )
        delay(350L)

        // 2. Smooth, deliberate vertical top-to-bottom eye blink
        audioPlayer.playBlink()
        blinkProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        )
        delay(90L)
        blinkProgress.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        )
        delay(220L)

        // 3. Reveal "NexPilot" one letter at a time smoothly with rising "zhup!" pops
        letterProgress.forEachIndexed { index, anim ->
            launch {
                delay(index * 120L)
                audioPlayer.playLetterPop(index, brandText.length)
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 320,
                        easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
                    ),
                )
            }
        }
        // Wait until the last letter has smoothly arrived
        delay((brandText.length - 1) * 120L + 360L)

        // 4. Gently fade in spaced-out "MOBILE" underneath
        delay(140L)
        audioPlayer.playMobileReveal()
        subtitleAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        )

        // 5. Calm 0.8s hold before transitioning
        delay(800L)
        audioPlayer.release()
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.offset(y = (-14).dp),
        ) {
            NexPilotCursorMascot(
                modifier = Modifier
                    .size(290.dp)
                    .offset(y = glideOffsetY.value.dp),
                blinkProgress = blinkProgress.value,
                glowIntensity = 1.1f,
                contentDescription = stringResource(R.string.cd_cursor_mascot),
            )

            Spacer(modifier = Modifier.height(4.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    brandText.forEachIndexed { index, ch ->
                        val p = letterProgress[index].value
                        Text(
                            text = ch.toString(),
                            fontFamily = PlusJakartaSans,
                            fontWeight = FontWeight.Bold,
                            fontSize = 48.sp,
                            lineHeight = 52.sp,
                            letterSpacing = (-1.1).sp,
                            color = PureWhite,
                            modifier = Modifier.graphicsLayer {
                                alpha = p
                                translationY = (1f - p) * 14.dp.toPx()
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.brand_subtitle),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.5.sp,
                    letterSpacing = 8.sp,
                    color = Color(0xFF8AA7C9),
                    modifier = Modifier.alpha(subtitleAlpha.value),
                )
            }
        }
    }
}
