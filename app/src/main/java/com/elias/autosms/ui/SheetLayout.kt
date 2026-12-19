package com.elias.autosms.ui

import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal fun View.applySheetInsets() {
    val left = paddingLeft
    val right = paddingRight
    val bottom = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.setPadding(left + safe.left, paddingTop, right + safe.right, bottom + safe.bottom)
        insets
    }
}

internal fun View.stackRowIfNeeded() {
    val config = resources.configuration
    if (config.fontScale < 1.3f && config.screenWidthDp >= 360) return
    val row = parent as? LinearLayout ?: return
    row.orientation = LinearLayout.VERTICAL
    for (i in 0 until row.childCount) {
        val child = row.getChildAt(i)
        val params = child.layoutParams as LinearLayout.LayoutParams
        params.weight = 0f
        params.width = LinearLayout.LayoutParams.MATCH_PARENT
        child.layoutParams = params
    }
}
