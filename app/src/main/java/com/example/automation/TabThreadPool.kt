package com.example.automation

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

enum class RamTier {
    LOW_RAM,
    MID_RAM,
    HIGH_RAM
}

data class DeviceRamProfile(
    val tier: RamTier,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val isLowMemoryPressure: Boolean,
    val staggerLaunchMs: Long,
    val pollIntervalMs: Long,
    val shimmerWaitMs: Long,
    val clickVerifyWaitMs: Long,
    val delayMultiplier: Double
)

/**
 * Dedicated multi-threaded execution pool for the 4 WebView automation tabs.
 * Keeps heavy automation loops, DOM JSON parsing, HTTP polling, and retry timers
 * completely off the Android Main/UI thread while marshaling all UI/WebView mutations
 * safely onto the Main looper.
 */
class TabThreadPool(
    private val tabCount: Int = DEFAULT_POOL_SIZE
) {
    private val safeTabCount = tabCount.coerceAtLeast(1)
    private val threadSeq = AtomicInteger(1)
    private val assignedThreadNames = arrayOfNulls<String>(safeTabCount)

    private val perTabExecutors: List<ExecutorService> = List(safeTabCount) { tabIdx ->
        Executors.newSingleThreadExecutor { runnable ->
            val seq = threadSeq.getAndIncrement()
            val name = "AutoTask-TabPool-${tabIdx + 1}-$seq"
            assignedThreadNames[tabIdx] = name
            Thread(runnable, name).apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
                setUncaughtExceptionHandler { thread, throwable ->
                    android.util.Log.e("TabThreadPool", "Uncaught exception on ${thread.name}", throwable)
                }
            }
        }
    }

    private val perTabDispatchers: List<ExecutorCoroutineDispatcher> =
        perTabExecutors.map { it.asCoroutineDispatcher() }

    val dispatcher: CoroutineDispatcher
        get() = perTabDispatchers[0]

    fun dispatcherForTab(tabIndex: Int): CoroutineDispatcher =
        perTabDispatchers[tabIndex.coerceIn(0, perTabDispatchers.lastIndex)]

    fun threadNameForTab(tabIndex: Int): String? =
        assignedThreadNames.getOrNull(tabIndex.coerceIn(0, assignedThreadNames.lastIndex))

    @Volatile
    private var isShutdown = false

    fun isActive(): Boolean = !isShutdown && perTabExecutors.none { it.isShutdown }

    fun executeBackground(task: Runnable) {
        if (!isActive()) return
        runCatching { perTabExecutors[0].execute(task) }
    }

    fun executeForTab(tabIndex: Int, task: Runnable) {
        if (!isActive()) return
        val idx = tabIndex.coerceIn(0, perTabExecutors.lastIndex)
        runCatching { perTabExecutors[idx].execute(task) }
    }

    fun shutdown() {
        if (isShutdown) return
        isShutdown = true
        perTabDispatchers.forEach { d -> runCatching { d.close() } }
        perTabExecutors.forEach { ex -> runCatching { ex.shutdownNow() } }
    }

    companion object {
        const val DEFAULT_POOL_SIZE = 4
        const val STAGGERED_TAB_LAUNCH_DELAY_MS = 110L

        private val mainHandler = Handler(Looper.getMainLooper())

        fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

        fun runOnUiThread(block: () -> Unit) {
            if (isMainThread()) {
                runCatching { block() }
            } else {
                mainHandler.post {
                    runCatching { block() }
                }
            }
        }

        fun postOnUiThreadDelayed(delayMs: Long, block: () -> Unit) {
            mainHandler.postDelayed({
                runCatching { block() }
            }, delayMs.coerceAtLeast(0L))
        }

        fun classifyRamProfile(
            totalRamBytes: Long,
            availableRamBytes: Long = totalRamBytes,
            isLowRamFlag: Boolean = false,
            isLowMemoryPressure: Boolean = false
        ): DeviceRamProfile {
            val tier = when {
                isLowRamFlag || (totalRamBytes in 1L..3_800_000_000L) -> RamTier.LOW_RAM
                totalRamBytes in 3_800_000_001L..6_500_000_000L -> RamTier.MID_RAM
                else -> RamTier.HIGH_RAM
            }
            val pressureBonus = if (isLowMemoryPressure) 0.08 else 0.0
            return when (tier) {
                RamTier.LOW_RAM -> DeviceRamProfile(
                    tier = tier,
                    totalRamBytes = totalRamBytes,
                    availableRamBytes = availableRamBytes,
                    isLowMemoryPressure = isLowMemoryPressure,
                    staggerLaunchMs = 135L,
                    pollIntervalMs = 1_500L,
                    shimmerWaitMs = 850L,
                    clickVerifyWaitMs = 180L,
                    delayMultiplier = (0.80 + pressureBonus).coerceAtMost(1.00)
                )
                RamTier.MID_RAM -> DeviceRamProfile(
                    tier = tier,
                    totalRamBytes = totalRamBytes,
                    availableRamBytes = availableRamBytes,
                    isLowMemoryPressure = isLowMemoryPressure,
                    staggerLaunchMs = 115L,
                    pollIntervalMs = 1_250L,
                    shimmerWaitMs = 600L,
                    clickVerifyWaitMs = 120L,
                    delayMultiplier = (0.64 + pressureBonus).coerceAtMost(0.84)
                )
                RamTier.HIGH_RAM -> DeviceRamProfile(
                    tier = tier,
                    totalRamBytes = totalRamBytes,
                    availableRamBytes = availableRamBytes,
                    isLowMemoryPressure = isLowMemoryPressure,
                    staggerLaunchMs = STAGGERED_TAB_LAUNCH_DELAY_MS,
                    pollIntervalMs = 1_050L,
                    shimmerWaitMs = 420L,
                    clickVerifyWaitMs = 80L,
                    delayMultiplier = (0.50 + pressureBonus).coerceAtMost(0.70)
                )
            }
        }

        fun readDeviceRamProfile(context: Context): DeviceRamProfile {
            return runCatching {
                val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am == null) {
                    classifyRamProfile(totalRamBytes = 0L)
                } else {
                    val mi = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(mi)
                    classifyRamProfile(
                        totalRamBytes = mi.totalMem,
                        availableRamBytes = mi.availMem,
                        isLowRamFlag = am.isLowRamDevice,
                        isLowMemoryPressure = mi.lowMemory
                    )
                }
            }.getOrElse { classifyRamProfile(totalRamBytes = 0L) }
        }

        fun computeDynamicDelay(
            baseMs: Long,
            ramProfile: DeviceRamProfile,
            activeTabCount: Int,
            lastNavMs: Long
        ): Long {
            val cleanBase = baseMs.coerceAtLeast(0L)
            if (cleanBase == 0L) return 0L
            val concurrencyMult = when {
                activeTabCount >= 4 -> 1.10
                activeTabCount == 3 -> 1.06
                activeTabCount == 2 -> 1.03
                else -> 1.0
            }
            val netMult = when {
                lastNavMs >= 6_000L -> 1.16
                lastNavMs >= 3_000L -> 1.08
                else -> 1.0
            }
            val totalMult = (ramProfile.delayMultiplier * concurrencyMult * netMult).coerceAtMost(1.42)
            return (cleanBase * totalMult).roundToLong()
        }
    }
}
