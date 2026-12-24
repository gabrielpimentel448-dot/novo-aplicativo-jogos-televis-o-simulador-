package com.philco.ps5livedb.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Injeta o cabecalho com Logo Neon |S| + badges ao vivo (Wi-Fi / Dados Games / TV-40)
 * no topo da tela principal da Smart TV sem bloquear a abertura nem quebrar o layout.
 */
object TvDesignOverlayHelper {

    private fun dp(activity: Activity, v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun pill(activity: Activity, fill: String, stroke: String): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 99f * activity.resources.displayMetrics.density
        setColor(Color.parseColor(fill))
        setStroke(2, Color.parseColor(stroke))
    }

    fun attach(activity: Activity, dadosConnected: Boolean = false) {
        val content = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (content.findViewWithTag<LinearLayout>("tv_neon_header_tag") != null) return

        val header = LinearLayout(activity).apply {
            tag = "tv_neon_header_tag"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 12))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#E6060A18"), Color.parseColor("#CC14102E"))
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        header.addView(TvBrandLogoView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)).apply {
                marginEnd = dp(activity, 12)
            }
        })

        val titleBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleBox.addView(TextView(activity).apply {
            text = "Philco 40\" PS5 GameHub TV"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        val st = TvAutoWifiNetworkEngine.getStatus(activity)
        titleBox.addView(TextView(activity).apply {
            text = "${st.transport} • ${st.ipAddress} • TV-40"
            textSize = 12f
            setTextColor(Color.parseColor("#93C5FD"))
        })
        header.addView(titleBox)

        header.addView(TextView(activity).apply {
            tag = "tv_badge_dados"
            text = if (dadosConnected) "● Dados Games OK" else "○ Procurando Dados Games"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6))
            background = if (dadosConnected) pill(activity, "#065F46", "#34D399") else pill(activity, "#78350F", "#FBBF24")
        })

        // Empurra o conteudo existente para baixo para o cabecalho nao cobrir botoes
        if (content.childCount > 0) {
            val first = content.getChildAt(0)
            first.setPadding(first.paddingLeft, first.paddingTop + dp(activity, 72), first.paddingRight, first.paddingBottom)
        }
        content.addView(header)
    }

    fun updateDadosBadge(activity: Activity, connected: Boolean, url: String = "") {
        val content = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val badge = content.findViewWithTag<TextView>("tv_badge_dados") ?: return
        badge.text = if (connected) "● Dados Games OK" else "○ Procurando Dados Games"
        badge.background = if (connected) pill(activity, "#065F46", "#34D399") else pill(activity, "#78350F", "#FBBF24")
        if (url.isNotBlank()) badge.contentDescription = url
    }
}
