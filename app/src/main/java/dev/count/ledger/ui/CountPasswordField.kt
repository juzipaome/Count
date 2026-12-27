// Decoration adapted from Miuix v0.9.5-rc06, miuix-ui/basic/TextField.kt.
// Copyright 2025, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0
package dev.count.ledger.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

// rc06 keeps TextFieldChrome private. Reuse its no-icon layout with Foundation's secure editor.
@Composable
internal fun CountPasswordField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = TextFieldDefaults.textFieldColors()
    val style = MiuixTheme.textStyles.main
    val contentColor = LocalContentColor.current
    BasicSecureTextField(
        state = state,
        // Mirror the old password field: mask accessibility text, leave Autofill input intact.
        modifier = modifier.semantics {
            editableText = AnnotatedString("•".repeat(state.text.length))
        },
        enabled = enabled,
        textObfuscationMode = TextObfuscationMode.Hidden,
        textObfuscationCharacter = '•',
        interactionSource = interactions,
        textStyle = style.copy(color = style.color.takeOrElse { contentColor }),
        cursorBrush = SolidColor(colors.borderColor),
        decorator = { inner ->
            val margin = TextFieldDefaults.InsideMargin
            val radius = TextFieldDefaults.CornerRadius
            val floating = state.text.isNotEmpty()
            val borderWidth by animateDpAsState(if (focused) 2.dp else 0.dp)
            val borderColor by animateColorAsState(if (focused) colors.borderColor else colors.backgroundColor)
            val labelY by animateDpAsState(if (floating) -margin.height / 2 else 0.dp)
            val scale by animateFloatAsState(if (floating) 10f / 17f else 1f)
            val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
            Box(
                Modifier.fillMaxWidth()
                    .squircleBackground(color = colors.backgroundColor, cornerRadius = radius)
                    .squircleBorder(width = { borderWidth }, color = { borderColor }, cornerRadius = radius)
                    .padding(horizontal = margin.width, vertical = margin.height),
            ) {
                Text(
                    text = label,
                    fontSize = 17.sp,
                    color = colors.labelColor,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.offset { IntOffset(0, labelY.roundToPx()) }.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(if (ltr) 0f else 1f, 0f)
                    },
                )
                Box(
                    modifier = Modifier.offset(y = if (floating) margin.height / 2 else 0.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { inner() }
            }
        },
    )
}
