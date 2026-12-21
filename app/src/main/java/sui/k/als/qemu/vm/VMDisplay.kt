package sui.k.als.qemu.vm

import android.content.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import sui.k.als.*

class VMDisplay(context: Context) : FrameLayout(context) {
    private val display = VMView(context)
    private val keyboard = VMKeyboard(context, display)
    private val softKeyboardButton =
        LayoutInflater.from(context).inflate(R.layout.vm_keyboard, this, false) as ImageView

    init {
        addView(
            display, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(keyboard)
        addView(softKeyboardButton)
        softKeyboardButton.setOnClickListener {
            display.requestFocus()
            display.post {
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(display, 0)
            }
        }
        post(keyboard::applyLayout)
    }

    fun configure(width: Int, height: Int, hideKeyboard: Boolean, softKeyboard: Boolean) {
        display.configure(width, height)
        if (hideKeyboard && keyboard.visibility == VISIBLE) keyboard.release()
        keyboard.visibility = if (hideKeyboard) GONE else VISIBLE
        softKeyboardButton.visibility = if (softKeyboard) VISIBLE else GONE
    }

    // Route physical keyboards before the IME consumes navigation and shortcuts.
    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (hasWindowFocus() && event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            event.device?.isVirtual == false && display.handleHardwareKey(event)
        ) return true
        return super.dispatchKeyEventPreIme(event)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        keyboard.applyLayout()
    }

    override fun onDetachedFromWindow() {
        keyboard.release()
        display.releaseKeys()
        super.onDetachedFromWindow()
    }
}