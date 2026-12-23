package dev.r1os.host.shell

import dev.r1os.host.cast.Cast
import dev.r1os.host.cast.CastDevice
import dev.r1os.host.cast.CastDevices
import dev.r1os.host.ui.Sounds

/**
 * Settings › Cast: where Android apps' sound goes, the R1 or a Cast device on this Wi-Fi. Looks for devices for 12 s when
 * the page opens (and again from "look again"), never in the background.
 */
class CastScreen(shell: Shell) : ListPage(shell, "Cast") {
    private var off: (() -> Unit)? = null

    init {
        list.gap(6f)
        render()
    }

    override fun onShow() {
        off?.invoke()
        off = Cast.onChange { soon { render() } }
        look()
    }

    override fun onHide() {
        super.onHide()
        off?.invoke()
        off = null
        CastDevices.stop()
    }

    override fun onDestroy() = onHide()

    private fun look() = CastDevices.scan(context) { soon { render() } }

    /** Built again whenever something's found or changes; the focus stays where it was. */
    private fun render() {
        val keep = list.focus
        build()
        if (keep >= 0 && list.size > 0) list.setFocus(keep.coerceAtMost(list.size - 1), animate = false)
    }

    private fun build(): Unit = list.rebuild {
        val on = Cast.device
        val here = on == null && Cast.connecting == null
        item(if (here) "check-circle" else "circle", "this R1", if (here) accent else null, sub = if (here) null else "click to stop casting") {
            Sounds.play(Sounds.S.POP)
            Cast.stop()
        }
        section("on your wi-fi")
        // The one in use stays listed, found again or not.
        val found = CastDevices.all
        val used = on ?: Cast.connecting
        for (d in if (used == null || found.any { it.id == used.id }) found else listOf(used) + found) {
            val mine = d.id == on?.id
            item(if (mine) "check-circle" else icon(d), d.name, if (mine) accent else null, sub = sub(d, mine)) {
                Sounds.play(Sounds.S.POP)
                Cast.pick(d)
            }
        }
        if (CastDevices.scanning) note(if (found.isEmpty()) "looking for devices…" else "still looking…")
        else item("arrows-clockwise", "look again", sub = if (found.isEmpty()) "nothing found: is it on the same wi-fi?" else null) { look() }
        Cast.problem?.let { note(it) }
        note(if (on != null) "hold the button and turn for its volume while it plays" else "android apps that can cast play there. everything else stays on the R1")
    }

    private fun sub(d: CastDevice, mine: Boolean): String? = when {
        mine -> when (Cast.state) {
            "playing" -> "playing"
            "paused" -> "paused"
            "loading", "buffering" -> "loading…"
            else -> "connected"
        }
        d.id == Cast.connecting?.id -> "connecting…"
        else -> d.model.ifEmpty { null }
    }

    private fun icon(d: CastDevice) = if (d.screen) "television" else "speaker-hifi"
}
