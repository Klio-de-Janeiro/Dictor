package dev.klio.dictor

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.Button
import kotlin.math.roundToInt

internal object DictorColors {
    val background = Color.rgb(7, 11, 19)
    val panel = Color.rgb(14, 23, 40)
    val inset = Color.rgb(11, 19, 34)
    val border = Color.rgb(41, 63, 96)
    val text = Color.rgb(238, 245, 255)
    val muted = Color.rgb(168, 190, 220)
    val blue = Color.rgb(25, 88, 216)
    val accent = Color.rgb(126, 202, 255)
    val selected = Color.rgb(24, 60, 112)
    val selectedBorder = Color.rgb(87, 152, 231)
    val stop = Color.rgb(148, 53, 81)
    val error = Color.rgb(255, 145, 169)
    val draft = Color.rgb(17, 31, 54)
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
    val selected = fill == DictorColors.selected
    val disabledFill = if (selected) fill else DictorColors.inset
    val disabledEdge = if (selected) edge else DictorColors.border
    val focusEdge = Color.rgb(184, 228, 255)
    val shape = context.surface(fill, radius, edge).apply {
        setColor(ColorStateList(states, intArrayOf(disabledFill, fill, fill)))
        setStroke(context.dp(1), ColorStateList(states, intArrayOf(disabledEdge, focusEdge, edge)))
    }
    background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), shape, null)
    setTextColor(ColorStateList(states, intArrayOf(DictorColors.muted, DictorColors.text, DictorColors.text)))
}
