package dev.klio.dictor

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.Button
import kotlin.math.roundToInt

internal object DictorColors {
    val background = Color.rgb(26, 30, 39)
    val panel = Color.rgb(36, 42, 54)
    val inset = Color.rgb(29, 34, 45)
    val border = Color.rgb(65, 76, 95)
    val text = Color.rgb(244, 248, 255)
    val muted = Color.rgb(181, 191, 208)
    val blue = Color.rgb(37, 88, 201)
    val blueLight = Color.rgb(145, 183, 255)
    val selected = Color.rgb(229, 237, 252)
    val stop = Color.rgb(157, 49, 80)
    val error = Color.rgb(255, 145, 169)
    val paper = Color.rgb(243, 246, 251)
    val paperBorder = Color.rgb(169, 185, 207)
    val paperLine = Color.rgb(213, 222, 236)
    val paperDraft = Color.rgb(232, 238, 248)
    val paperMuted = Color.rgb(70, 90, 120)
    val ink = Color.rgb(22, 38, 65)
}

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()

internal fun Context.surface(fill: Int, radius: Int, border: Int = fill) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius).toFloat()
    setStroke(dp(1), border)
}

internal fun Button.tintSurface(fill: Int, radius: Int, edge: Int = fill) {
    if (tag == fill) return
    tag = fill
    val disabled = intArrayOf(-android.R.attr.state_enabled)
    val focused = intArrayOf(android.R.attr.state_focused)
    val states = arrayOf(disabled, focused, intArrayOf())
    val onPaper = fill == DictorColors.paper
    val selected = fill == DictorColors.selected
    val light = onPaper || selected
    val disabledFill = if (light) fill else DictorColors.inset
    val disabledEdge = if (light) DictorColors.paperLine else DictorColors.border
    val focusEdge = if (light) DictorColors.blue else DictorColors.blueLight
    val textColor = if (light) DictorColors.ink else DictorColors.text
    val disabledText = if (light) DictorColors.paperMuted else DictorColors.muted
    val shape = context.surface(fill, radius, edge).apply {
        setColor(ColorStateList(states, intArrayOf(disabledFill, fill, fill)))
        setStroke(context.dp(1), ColorStateList(states, intArrayOf(disabledEdge, focusEdge, edge)))
    }
    background = RippleDrawable(ColorStateList.valueOf(if (light) 0x222558C9 else 0x22FFFFFF), shape, null)
    setTextColor(ColorStateList(states, intArrayOf(disabledText, textColor, textColor)))
}
