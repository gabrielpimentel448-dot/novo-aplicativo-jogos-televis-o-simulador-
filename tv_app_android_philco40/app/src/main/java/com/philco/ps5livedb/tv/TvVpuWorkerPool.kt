package com.philco.ps5livedb.tv

import android.os.Process
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Pool nativo de VPUs para Android TV (perfil tv_bridge):
 * - vpu_pad_0 (input_pad): prioridade maxima para controle
 * - vpu_tv_0  (tv_bridge): descoberta e ponte Wi-Fi UDP/WS
 * - vpu_save_0 (save_vault): saves SAV1 / cache local
 * - vpu_io_0  (asset_stream): download de jogos do Dados Games
 */
object TvVpuWorkerPool {
    val vpuPad: ExecutorService = Executors.newSingleThreadExecutor(named("vpu_pad_0", Process.THREAD_PRIORITY_URGENT_DISPLAY))
    val vpuTv: ExecutorService = Executors.newSingleThreadExecutor(named("vpu_tv_0", Process.THREAD_PRIORITY_FOREGROUND))
    val vpuSave: ExecutorService = Executors.newSingleThreadExecutor(named("vpu_save_0", Process.THREAD_PRIORITY_BACKGROUND))
    val vpuIo: ExecutorService = Executors.newSingleThreadExecutor(named("vpu_io_0", Process.THREAD_PRIORITY_BACKGROUND))

    private fun named(label: String, priority: Int): ThreadFactory = ThreadFactory { r ->
        Thread {
            try { Process.setThreadPriority(priority) } catch (_: Exception) {}
            r.run()
        }.apply { name = label; isDaemon = true }
    }

    fun summaryJson(): String {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return JSONObject()
            .put("profile", "tv_bridge")
            .put("cores", cores)
            .put("vpu_pad_0", "input_pad (URGENT)")
            .put("vpu_tv_0", "tv_bridge (FOREGROUND)")
            .put("vpu_save_0", "save_vault (SAV1/CACHE)")
            .put("vpu_io_0", "asset_stream (HTTP)")
            .toString()
    }
}
