package app.ytlite.android

import app.ytlite.ui.ClockReading
import java.io.File

/**
 * The CPU's and GPU's clocks as the kernel tells them in sysfs, for the performance test's report: does the tablet run at a lower clock in one
 * part of the test than in another, and what may it do at all? Best effort: a file an app may not read, or one this chip does not have, is left
 * out and the report says so. Only small reads, nothing is written. The test samples once a second while it runs, never otherwise.
 */
object Clocks {
    private const val CPU = "/sys/devices/system/cpu/cpu0/cpufreq/"

    /** the GPU's devfreq directory (Mali, Adreno, ...) when the kernel has one this app may read, found once */
    private val gpu: File? by lazy {
        runCatching {
            File("/sys/class/devfreq").listFiles()
                ?.filter { d -> d.name.lowercase().let { "mali" in it || "gpu" in it || "kgsl" in it } && File(d, "cur_freq").canRead() }
                ?.minByOrNull { it.name }
        }.getOrNull()
    }

    private fun text(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    private fun number(path: String): Long? = text(path)?.toLongOrNull()

    /** both clocks in kHz (a clock that could not be read: 0); null when neither could */
    fun read(): ClockReading? {
        val cpu = number(CPU + "scaling_cur_freq")?.toInt() ?: 0
        val gpuKHz = gpu?.let { number(File(it, "cur_freq").path) }?.div(1000)?.toInt() ?: 0
        return if (cpu <= 0 && gpuKHz <= 0) null else ClockReading(cpu, gpuKHz)
    }

    /** what the tablet allows (once, at the start of the test): the line for the head of the report */
    fun facts(): String {
        val gov = text(CPU + "scaling_governor")
        val min = number(CPU + "scaling_min_freq")
        val max = number(CPU + "scaling_max_freq")
        val steps = text(CPU + "scaling_available_frequencies")?.split(' ')?.mapNotNull { it.trim().toLongOrNull()?.div(1000) }?.takeIf { it.isNotEmpty() }
        val online = text("/sys/devices/system/cpu/online")
        val cpu = if (gov == null && min == null && max == null && online == null) {
            "the tablet does not let the app read the CPU's clock settings"
        } else {
            buildString {
                append("CPU governor ").append(gov ?: "?")
                if (min != null && max != null) append(", allowed ").append(min / 1000).append(" to ").append(max / 1000).append(" MHz")
                if (steps != null) append(", steps ").append(steps.joinToString("/")).append(" MHz")
                if (online != null) append(", cores online ").append(online)
            }
        }
        val g = gpu
        val gpuText = if (g == null) {
            "the GPU's clock is not readable"
        } else {
            buildString {
                append("GPU ").append(g.name)
                text(File(g, "governor").path)?.let { append(", governor ").append(it) }
                val lo = number(File(g, "min_freq").path)
                val hi = number(File(g, "max_freq").path)
                if (lo != null && hi != null) append(", allowed ").append(lo / 1_000_000).append(" to ").append(hi / 1_000_000).append(" MHz")
            }
        }
        return "Clocks the tablet allows: $cpu; $gpuText."
    }
}
