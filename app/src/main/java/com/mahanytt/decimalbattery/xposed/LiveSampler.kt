package com.mahanytt.decimalbattery.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.SamplingPolicy
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.number
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the displayed number current while the screen is on.
 *
 * Reading the fuel gauge can mean an I2C transfer, so it happens on a background thread; draw
 * calls only ever see the cached result. The UI is told to refresh when the visible text changes,
 * not on every reading, and nothing runs while the screen is off.
 *
 * @param prepare called on the sampler thread before each reading; returns the app context if known
 * @param onChanged called on the sampler thread; the flag says whether sizes may have changed
 */
internal class LiveSampler(
    private val prepare: () -> Context?,
    private val onChanged: (relayout: Boolean) -> Unit
) {
    private val started = AtomicBoolean(false)
    private val thread = HandlerThread("DecimalBattery", Process.THREAD_PRIORITY_BACKGROUND)
    private lateinit var handler: Handler

    // Everything below is confined to the sampler thread.
    private var screenOn = true
    private var receiverRegistered = false
    private var forceRelayout = false
    private var unchangedTicks = 0
    private var lastText = ""
    private var lastCritical = false
    private var lastConfig: DecimalBatterySettings? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        thread.start()
        handler = Handler(thread.looper)
        handler.postDelayed(poll, 500L)
    }

    /** Settings changed: refresh right away even if the number stays the same. */
    fun refreshNow() {
        if (!started.get()) return
        handler.post {
            forceRelayout = true
            unchangedTicks = 0
            poll.run()
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val cfg = XposedConfig.get()
            try {
                prepare()?.let(::registerReceiver)
                if (screenOn || forceRelayout) sample(cfg)
            } catch (t: Throwable) {
                XposedBridge.log("DecimalBattery: sampler error: $t")
            }
            if (screenOn) {
                val base = if (cfg.enabled) cfg.updateIntervalMs else SamplingPolicy.MAX_IDLE_DELAY_MS
                handler.postDelayed(this, SamplingPolicy.nextDelayMs(base, unchangedTicks))
            }
        }
    }

    private fun sample(cfg: DecimalBatterySettings) {
        val relayout = forceRelayout || cfg != lastConfig
        forceRelayout = false
        lastConfig = cfg
        if (!cfg.enabled) {
            if (relayout) onChanged(true)
            return
        }

        val snap = cfg.snapshot(prepare(), fresh = true)
        if (screenOn) FuelGaugeReader.cacheLifetimeMs = CACHE_WHILE_SAMPLING_MS
        val text = cfg.number(snap.percent)
        // The "!" appears without the number getting longer (5.0 -> 4.9) but needs room.
        val resized = text.length != lastText.length || snap.isCritical != lastCritical
        if (text == lastText && !resized && !relayout) {
            unchangedTicks++
            return
        }
        unchangedTicks = 0
        lastText = text
        lastCritical = snap.isCritical
        onChanged(relayout || resized)
    }

    private fun registerReceiver(context: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOn = false
                        handler.removeCallbacks(poll)
                        FuelGaugeReader.resetCacheLifetime()
                        return
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOn = true
                        unchangedTicks = 0
                    }
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> unchangedTicks = 0
                }
                if (screenOn) poll.run()
            }
        }, filter, null, handler, Context.RECEIVER_NOT_EXPORTED)
        screenOn = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
    }

    private companion object {
        /** Longer than the slowest poll, so a draw never falls through to the hardware. */
        const val CACHE_WHILE_SAMPLING_MS = SamplingPolicy.MAX_IDLE_DELAY_MS + 1_000L
    }
}
