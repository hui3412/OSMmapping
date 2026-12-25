package net.osmand.plus.base.containers

import androidx.annotation.ColorInt

data class PaintedText @JvmOverloads constructor(
	val text: CharSequence,
	@ColorInt val color: Int,
	val bold: Boolean = false
)
