package org.ippoan.nightring.core

/** 今鳴らすか休むかと、次に切り替わる時刻。 */
data class AlarmStep(val sounding: Boolean, val untilMs: Long)

/** 最初は連続で鳴らし、その後は止めるまで 5 分おきに 1 分。 */
object AlarmPlan {
    const val PERIOD_MS = 5 * 60_000L
    const val BURST_MS = 60_000L

    fun at(startedAtMs: Long, nowMs: Long, continuousMs: Long): AlarmStep {
        val elapsed = nowMs - startedAtMs
        if (elapsed < continuousMs) return AlarmStep(true, startedAtMs + continuousMs)
        val intoCycle = elapsed - continuousMs
        val cycle = intoCycle / PERIOD_MS
        val cycleStart = startedAtMs + continuousMs + cycle * PERIOD_MS
        // 最初の周期は連続鳴動の直後なので、まるごと休む
        return if (cycle > 0 && intoCycle % PERIOD_MS < BURST_MS) AlarmStep(true, cycleStart + BURST_MS)
        else AlarmStep(false, cycleStart + PERIOD_MS)
    }
}
