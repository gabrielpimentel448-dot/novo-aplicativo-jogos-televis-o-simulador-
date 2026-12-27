package com.philco.ps5livedb.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout

object TvQuickBarHelper {

    private fun dp(activity: Activity, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

    private fun makeBg(fillHex: String, strokeHex: String, strokePx: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 26f
            setColor(Color.parseColor(fillHex))
            setStroke(strokePx, Color.parseColor(strokeHex))
        }

    fun attach(activity: Activity) {
        val root = activity.window.decorView as FrameLayout
        if (root.findViewWithTag<View>("tv_quick_bar_v6") != null) return

        val bar = LinearLayout(activity).apply {
            tag = "tv_quick_bar_v6"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = makeBg("#CC071326", "#6638BDF8", 2)
            setPadding(dp(activity, 6), dp(activity, 4), dp(activity, 6), dp(activity, 4))
        }

        val group = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.VISIBLE
        }

        fun makeBtn(label: String, fillHex: String, strokeHex: String, onClick: () -> Unit): Button {
            val normal = makeBg(fillHex, strokeHex, 2)
            val focused = makeBg("#EE0284C7", "#FFFFFF", 3)
            return Button(activity).apply {
                text = label
                textSize = 10.5f
                isAllCaps = false
                isFocusable = true
                setTextColor(Color.WHITE)
                background = normal
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(activity, 10), dp(activity, 5), dp(activity, 10), dp(activity, 5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(activity, 5) }
                setOnFocusChangeListener { _, hasFocus -> background = if (hasFocus) focused else normal }
                setOnClickListener { onClick() }
            }
        }

        val toggleBtn = makeBtn("⚡", "#DD0F172A", "#9938BDF8") {
            group.visibility = if (group.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        group.addView(makeBtn("📶 Wi-Fi", "#CC0A5C6B", "#9922D3EE") { WifiBluetoothHelper.showWifiDialog(activity) })
        group.addView(makeBtn("🔵 BT", "#CC1E3A8A", "#9960A5FA") { WifiBluetoothHelper.showBluetoothDialog(activity) })
        group.addView(makeBtn("📺 Jogos/Emu", "#CC4C1D95", "#99A855F7") { TvEmulatorPlayerHelper.showMenu(activity) })

        bar.addView(toggleBtn)
        bar.addView(group)

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ).apply { setMargins(dp(activity, 12), 0, 0, dp(activity, 14)) }

        activity.addContentView(bar, lp)
    }
}
