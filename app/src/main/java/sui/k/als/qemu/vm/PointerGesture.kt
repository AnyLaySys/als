package sui.k.als.qemu.vm

import kotlin.math.abs

/** A single mouse shared by the desktop and the keyboard's trackpad. Coordinates are view pixels. */
internal abstract class PointerGesture(
    private val slop: Float,
    private val wheelStep: Float,
    private val doubleTapMs: Int
) {
    private enum class State { Idle, Tap, PendingClick, Retap, Move, Held, Drag, Chord, Scroll, Lifting }

    private var state = State.Idle
    private var relative = false
    private var x = 0f
    private var y = 0f
    private var fingers = 0
    private var span = 0f
    val tapDelayMs = minOf(180, doubleTapMs).toLong()
    val awaitingTap get() = state == State.PendingClick
    private var previousTap = -1L
    private var tapX = 0f
    private var tapY = 0f

    protected abstract fun position(x: Float, y: Float)
    protected abstract fun offset(dx: Float, dy: Float)
    protected abstract fun left(down: Boolean)
    protected abstract fun click(button: Int)
    protected abstract fun wheel(direction: Int)

    private fun moved(dx: Float, dy: Float) = dx * dx + dy * dy > slop * slop

    fun down(px: Float, py: Float, trackpad: Boolean, time: Long) {
        if (awaitingTap) {
            // A close second touch can become one drag. Sending the first click
            // immediately would maximize a Windows title bar on the next down.
            val dx = px - x
            val dy = py - y
            if (trackpad && time - previousTap in 0L..tapDelayMs &&
                dx * dx + dy * dy <= 9f * slop * slop) {
                state = State.Retap
                x = px
                y = py
                return
            }
            finishTap()
        }
        if (state != State.Idle) cancel()
        relative = trackpad
        state = State.Tap
        x = px
        y = py
        fingers = 1
        if (!relative) {
            // Windows expects both halves of a double click at almost exactly the same pixel.
            if (previousTap < 0 || time - previousTap !in 0L..doubleTapMs.toLong() ||
                moved(px - tapX, py - tapY)) {
                tapX = px
                tapY = py
            }
            position(tapX, tapY)
        }
        previousTap = -1
    }

    fun finishTap() {
        if (!awaitingTap) return
        cancel()
        click(1)
    }

    fun hold(): Boolean {
        if (state != State.Tap && state != State.Retap) return false
        state = State.Held
        left(true)
        return true
    }

    // A second finger must not turn a drag or an ongoing cursor move into a right click.
    fun addFinger(count: Int, centerX: Float, centerY: Float, distance: Float) {
        if (state == State.Retap) {
            state = State.Tap
            click(1)
        }
        if (count !in 2..3 || count != fingers + 1 ||
            (state != State.Tap && state != State.Chord)) {
            cancel()
            return
        }
        state = State.Chord
        fingers = count
        x = centerX
        y = centerY
        span = distance
    }

    fun move(px: Float, py: Float, distance: Float) {
        val dx = px - x
        val dy = py - y
        when (state) {
            State.Idle, State.PendingClick -> return
            State.Lifting -> {
                if (moved(dx, dy)) cancel()
                return
            }
            State.Chord -> {
                if (abs(distance - span) > 2 * slop) {
                    cancel()
                    return
                }
                if (!moved(dx, dy)) return
                if (fingers != 2 || abs(dx) > abs(dy)) {
                    cancel()
                    return
                }
                state = State.Scroll
            }
            State.Tap, State.Retap -> {
                if (!moved(dx, dy)) return
                if (relative && state == State.Tap) {
                    state = State.Move
                } else {
                    state = State.Drag
                    left(true)
                }
            }
            State.Held -> {
                if (!moved(dx, dy)) return
                state = State.Drag
            }
            State.Drag, State.Move, State.Scroll -> Unit
        }
        if (state == State.Scroll) {
            // The native input queue emits one wheel detent per event, regardless of magnitude.
            val steps = (dy / wheelStep).toInt()
            if (steps != 0) {
                repeat(abs(steps).coerceAtMost(6)) { wheel(if (steps > 0) -1 else 1) }
                y += steps * wheelStep
            }
        } else {
            if (relative) offset(dx, dy) else position(px, py)
            x = px
            y = py
        }
    }

    fun lift(remainingX: Float, remainingY: Float) {
        if (state != State.Chord && state != State.Lifting) {
            cancel()
            return
        }
        // Ignore centroid jumps as fingers lift. Never resume one-finger cursor motion here.
        state = State.Lifting
        x = remainingX
        y = remainingY
    }

    fun up(time: Long) {
        val finish = state
        cancel()
        when (finish) {
            State.Tap -> {
                previousTap = time
                if (relative) state = State.PendingClick else click(1)
            }
            State.Retap -> {
                click(1)
                click(1)
            }
            State.Lifting -> click(if (fingers == 2) 2 else 4)
            else -> Unit
        }
    }

    fun cancel() {
        val held = state == State.Drag || state == State.Held
        state = State.Idle
        previousTap = -1
        if (held) left(false)
    }
}
