package com.metergames.pastebounce

import android.os.Build
import android.view.View
import android.view.WindowInsets

/** From Android 15 on, apps draw behind the system bars. This keeps the content clear of them and of the keyboard. */
fun padForSystemBars(view: View, top: Boolean) {
    if (Build.VERSION.SDK_INT < 35) return
    val left = view.paddingLeft
    val above = view.paddingTop
    val right = view.paddingRight
    val below = view.paddingBottom
    view.setOnApplyWindowInsetsListener { v, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        v.setPadding(left + bars.left, above + if (top) bars.top else 0, right + bars.right, below + bars.bottom)
        insets
    }
}
