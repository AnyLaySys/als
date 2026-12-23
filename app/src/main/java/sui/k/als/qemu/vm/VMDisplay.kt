package sui.k.als.qemu.vm

import android.content.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import sui.k.als.*

class VMDisplay(context: Context) : FrameLayout(context) {
    internal val screen = VMView(context)
    private val display get() = screen
    private val keyboard = VMKeyboard(context, display)
    init {
        addView(
            display, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(keyboard)
        post(keyboard::applyLayout)
    }

    fun configure(width: Int, height: Int, hideKeyboard: Boolean) {
        display.configure(width, height)
        if (hideKeyboard && keyboard.visibility == VISIBLE) keyboard.release()
        keyboard.visibility = if (hideKeyboard) GONE else VISIBLE
    }

    fun hideIme() { context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(screen.windowToken, 0) }

    fun showIme() {
        screen.requestFocus()
        screen.post { context.getSystemService(InputMethodManager::class.java)?.showSoftInput(screen, 0) }
    }

    // Route physical keyboards before the IME consumes navigation and shortcuts.
    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (hasWindowFocus() && event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            event.device?.isVirtual == false && display.handleHardwareKey(event)
        ) return true
        return super.dispatchKeyEventPreIme(event)
    }

    private var resize: (() -> Unit)?=null
    fun scaleTo(fit:Boolean, w:Int, h:Int) {
        resize={scaleTo(fit,w,h)}
        if(width==0 || height==0)return
        val scale=minOf(width.toFloat()/w,height.toFloat()/h,if(fit)Float.MAX_VALUE else 1f)
        val x=(w*scale).toInt()
        val y=(h*scale).toInt()
        val lp=display.layoutParams as LayoutParams
        if(lp.width!=x || lp.height!=y)display.layoutParams=LayoutParams(x,y,Gravity.CENTER)
    }
    fun releaseInput(){
        keyboard.release()
        screen.releaseKeys()
        screen.releaseButtons()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        resize?.invoke()
        keyboard.applyLayout()
    }

    override fun onDetachedFromWindow() {
        keyboard.release()
        display.releaseKeys()
        super.onDetachedFromWindow()
    }
}