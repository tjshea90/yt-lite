package app.ytlite.android

import androidx.profileinstaller.ProfileVerifier
import java.util.concurrent.TimeUnit

/**
 * Whether Android has compiled this app's code with its baseline profile yet (androidx.profileinstaller's own check), for the head of the
 * performance test's report. Until it has, the code is interpreted and compiled as it is used, which makes the first scrolls slower than the later
 * ones: the report of 1.5.0 had the first fast flicks miss 16 % of the refreshes and the same flicks minutes later 7.8 %, and could not say
 * whether that was this. The system compiles the profile when the tablet is idle and charging. Best effort: what cannot be read is said so.
 */
object Compilation {
    fun line(): String = "Compilation of the app's code: " + runCatching { say() }.getOrElse { "not readable (" + (it::class.simpleName ?: "error") + ")" } + "."

    private fun say(): String {
        val s = ProfileVerifier.getCompilationStatusAsync().get(4, TimeUnit.SECONDS)
        return describe(s.profileInstallResultCode, s.isCompiledWithProfile, s.hasProfileEnqueuedForCompilation())
    }

    internal fun describe(code: Int, compiled: Boolean, enqueued: Boolean): String = when {
        compiled -> "compiled with the baseline profile (the first scrolls run as fast as they will; result code $code)"
        enqueued -> "a profile is in place and waits to be compiled (result code $code; it may be the one the app ships or one Android collected itself): Android does that when the tablet is idle and charging, " +
            "until then the code is interpreted and compiled as it is used, so the first scrolls are slower; run the test again after the tablet has been left on its charger for a while"
        // the library's own names for these: 0 = NO_PROFILE_INSTALLED (the profile is in the app, nothing has been installed from it yet), 327680 = ERROR_NO_PROFILE_EMBEDDED
        code == 0 -> "the baseline profile is in the app, but Android has not installed it yet (result code 0): until it does, the code is interpreted and compiled as it is used, so the first scrolls are slower; " +
            "Android installs and compiles it when the tablet is idle and charging, so run the test again after the tablet has been left on its charger for a while"
        code == 327680 -> "this build has no baseline profile in it (result code 327680): the code is compiled only as it is used"
        else -> "not compiled with the baseline profile (result code $code)"
    }
}
