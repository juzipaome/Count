package dev.count.ledger.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.anim.DecelerateEasing

/** Supplements in-sheet AnimatedContent and lazy lists. Page transitions use miuix-nav. */
object CountMotion {
    const val EnterMillis = 300
    const val ExitMillis = 250
    val PageDistance = 32.dp
    val Easing = DecelerateEasing(1.5f)
    const val DampingRatio = 0.88f
    const val Stiffness = 450f
    fun enter(distance: Int): EnterTransition =
        fadeIn(tween(EnterMillis, easing = Easing)) + slideInHorizontally(
            tween(EnterMillis, easing = Easing), initialOffsetX = { distance })

    fun exit(distance: Int): ExitTransition =
        fadeOut(tween(ExitMillis, easing = Easing)) + slideOutHorizontally(
            tween(ExitMillis, easing = Easing), targetOffsetX = { distance })

    val GroupEnter = expandVertically(tween(EnterMillis, easing = Easing)) + fadeIn(tween(EnterMillis, easing = Easing))
    val GroupExit = shrinkVertically(tween(ExitMillis, easing = Easing)) + fadeOut(tween(ExitMillis, easing = Easing))
    val CheckboxEnter = expandHorizontally(tween(EnterMillis, easing = Easing)) + fadeIn(tween(EnterMillis, easing = Easing))
    val CheckboxExit = shrinkHorizontally(tween(ExitMillis, easing = Easing)) + fadeOut(tween(ExitMillis, easing = Easing))
    val StateChange = tween<Float>(EnterMillis, easing = Easing)
    val ListFadeIn = StateChange
    val ListFadeOut = tween<Float>(ExitMillis, easing = Easing)
    val ListPlacement = spring<IntOffset>(dampingRatio = DampingRatio, stiffness = Stiffness)
}
