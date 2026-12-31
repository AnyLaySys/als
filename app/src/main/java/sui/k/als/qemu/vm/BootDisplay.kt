package sui.k.als.qemu.vm

/** Main-thread state for one cold boot. Missing samples break a run of black frames. */
internal class BootDisplay(private val started: Long) {
    private var stopped = false
    private var blank = 0

    fun stop() { stopped = true }
    fun active(now: Long) = !stopped && now - started in 0L until 90_000L

    fun sample(now: Long, nonBlack: Int): Boolean {
        if (!active(now)) return false
        // Stop sampling permanently on a full picture. Small firmware
        // logos and console text hide the hint without ending the handoff.
        if (nonBlack >= WIDTH * HEIGHT / 4) stop()
        blank = if (nonBlack == 0) blank + 1 else 0
        return blank >= 3
    }

    companion object {
        const val WIDTH = 72
        const val HEIGHT = 128
    }
}
