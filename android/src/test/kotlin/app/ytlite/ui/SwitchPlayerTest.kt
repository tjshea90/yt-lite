package app.ytlite.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `app.player` is a [SwitchPlayer] (the local player, or the cast receiver), and every [VideoPlayer] member it does not override falls back to the interface's
 * default: `canX` = false, `setX` = nothing. That is how the "60 fps videos" and "Even picture timing" rows of 1.9.0 / 1.10.0 never showed (R8 folded
 * `canHalfRate` to false and removed them) and how the performance test's half-rate and timing steps all ran with the same settings. Found by disassembling the release dex
 * and looking for the rows' strings. This reads the two sources and fails when a member of the interface is not forwarded, so the next one cannot be missed quietly.
 */
class SwitchPlayerTest {
    private fun source(name: String): String =
        listOf(File("../common/src/app/ytlite/ui/$name"), File("common/src/app/ytlite/ui/$name")).firstOrNull { it.exists() }?.readText()
            ?: error("$name not found from ${File(".").absolutePath}")

    private fun block(text: String, start: String): String {
        val from = text.indexOf(start)
        assertTrue("$start not found", from >= 0)
        val rest = text.substring(from)
        val end = Regex("\n}\n").find(rest)?.range?.first ?: rest.length
        return rest.substring(0, end)
    }

    /**
     * Members that are NOT forwarded on purpose or by an old gap, each with its reason. `canSound` / `setSound`: the sound effects (equalizer, loudness) are applied
     * through `Playback.player` = `app.player` = this wrapper, which never forwarded them (the same in the upstream import `a12f01c`); the Sound page reads
     * `app.platform.player.canSound` directly. Forwarding them would switch on audio processing on a 2 GB tablet nobody measured: left alone, see HANDOFF.
     */
    private val notForwarded = setOf("canSound", "setSound")

    @Test fun everyMemberOfTheInterfaceIsForwardedByTheSwitchPlayer() {
        val iface = block(source("Platform.kt"), "interface VideoPlayer")
        val members = Regex("""(?m)^    (?:suspend )?fun (\w+)\(|^    va[lr] (\w+)""").findAll(iface)
            .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
        assertTrue("the parse found only ${members.size} members of VideoPlayer: $members", members.size > 20)
        val sw = block(source("Cast.kt"), "class SwitchPlayer")
        val overridden = Regex("""override (?:suspend )?fun (\w+)\(|override va[lr] (\w+)""").findAll(sw)
            .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
        val missing = members - overridden - notForwarded
        assertEquals("SwitchPlayer does not forward $missing: add an override that calls `local` (or `p`), or list it in notForwarded with the reason", emptySet<String>(), missing)
        assertTrue("notForwarded lists a member that is forwarded now: remove it from the list", notForwarded.none { it in overridden })
    }

    @Test fun theSixtyFpsMembersAreForwardedToTheLocalPlayer() {
        val sw = block(source("Cast.kt"), "class SwitchPlayer")
        for (m in listOf("override val canHalfRate: Boolean get() = local.canHalfRate", "override fun setHalfRate(mode: String) = local.setHalfRate(mode)", "override fun setEvenTiming(on: Boolean) = local.setEvenTiming(on)",
            "override val canGlPicture: Boolean get() = local.canGlPicture", "override fun setGlPicture(on: Boolean) = local.setGlPicture(on)",
            "override fun setGlPace(mode: String) = local.setGlPace(mode)"))
            assertTrue("missing in SwitchPlayer: $m", m in sw)
    }
}
