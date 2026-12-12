// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

// Adapted from Miuix v0.9.5-rc04 example/shared/src/commonMain/kotlin/component/effect/BgEffectBackground.kt
package dev.count.ledger.ui.effect

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.platform.LocalConfiguration
import dev.count.ledger.ui.LocalCountDarkTheme
import kotlin.math.floor

@Composable
fun BgEffectBackground(
    dynamicBackground: Boolean,
    modifier: Modifier = Modifier,
    bgModifier: Modifier = Modifier,
    isFullSize: Boolean = false,
    effectBackground: Boolean = true,
    isOs3Effect: Boolean = true,
    alpha: () -> Float = { 1f },
    content: @Composable (BoxScope.() -> Unit),
) {
    val runtimeShaderSupported = remember { isRuntimeShaderSupported() }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShaderSupported) {
        Box(
            modifier = modifier,
        ) {
            val surface = MiuixTheme.colorScheme.surface
            val deviceType = if (LocalConfiguration.current.smallestScreenWidthDp >= 600) DeviceType.PAD else DeviceType.PHONE
            val isDarkTheme = LocalCountDarkTheme.current
            val painter = remember(isOs3Effect) { BgEffectPainter(isOs3Effect) }

            val preset = remember(deviceType, isDarkTheme, isOs3Effect) {
                BgEffectConfig.get(deviceType, isDarkTheme, isOs3Effect)
            }

            val colorStage = remember { Animatable(0f) }

            LaunchedEffect(dynamicBackground, preset) {
                if (!dynamicBackground) return@LaunchedEffect
                if ((coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f) return@LaunchedEffect
                val animatesColors = preset.colors1 !== preset.colors2 || preset.colors2 !== preset.colors3
                if (!animatesColors) return@LaunchedEffect

                var targetStage = floor(colorStage.value) + 1f
                while (isActive) {
                    delay((preset.colorInterpPeriod * 500).toLong())
                    colorStage.animateTo(
                        targetValue = targetStage,
                        animationSpec = spring(dampingRatio = 0.9f, stiffness = 35f),
                    )
                    targetStage += 1f
                }
            }

            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .then(bgModifier)
                    .bgEffectDraw(
                        painter = painter,
                        preset = preset,
                        deviceType = deviceType,
                        isDarkTheme = isDarkTheme,
                        surface = surface,
                        effectBackground = effectBackground,
                        isFullSize = isFullSize,
                        playing = dynamicBackground,
                        colorStage = { colorStage.value },
                        alpha = alpha,
                    ),
            )
            content()
        }
    } else {
        Box(modifier = modifier, content = content)
    }
}
