package sui.k.als.qemu.vm

import android.app.*
import android.content.*
import android.content.ClipboardManager
import android.content.res.*
import android.graphics.*
import android.view.*
import android.view.ViewConfiguration
import android.view.inputmethod.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.*
import androidx.core.view.*
import sui.k.als.R
import sui.k.als.peakRefreshRate
import sui.k.als.Session
import sui.k.als.DisplayControls

class VMView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    private val worker = VMRuntime.selected
    private var bufferWidth = 1
    private var bufferHeight = 1
    private var refreshRate = 0f
    private var pointerX = Float.NaN
    private var pointerY = Float.NaN
    private var pointerButtons = 0
    private val pressedKeys = HashSet<Int>()

    init {
        holder.addCallback(this)
        holder.setFormat(PixelFormat.OPAQUE)
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
    }

    fun configure(width: Int, height: Int) {
        if (bufferWidth == width && bufferHeight == height) {
            return
        }
        bufferWidth = width
        bufferHeight = height
        holder.setFixedSize(bufferWidth, bufferHeight)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        requestFocus()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        refreshRate = display.peakRefreshRate()
        applyFrameRate(holder.surface)
        worker.attach(holder.surface, refreshRate)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        try { releaseButtons(); releaseKeys() } finally { worker.detach(refreshRate, holder.surface) }
    }

    private fun applyFrameRate(surface: Surface) {
        if (refreshRate > 0f && surface.isValid) {
            surface.setFrameRate(
                refreshRate,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        }
    }

    private fun pointer(event: MotionEvent, buttons: Int) {
        if (width <= 0 || height <= 0) {
            return
        }
        setPointer(
            event.x * bufferWidth / width, event.y * bufferHeight / height, buttons
        )
    }

    private fun setPointer(x: Float, y: Float, buttons: Int) {
        pointerX = x.coerceIn(0f, bufferWidth.toFloat())
        pointerY = y.coerceIn(0f, bufferHeight.toFloat())
        pointerButtons = buttons
        worker.pointer(
            pointerX, pointerY, buttons
        )
    }

    internal fun movePointer(dx: Float, dy: Float) {
        val x = pointerX.takeUnless { it.isNaN() } ?: (bufferWidth / 2f)
        val y = pointerY.takeUnless { it.isNaN() } ?: (bufferHeight / 2f)
        val scaleX = bufferWidth.toFloat() / width.coerceAtLeast(1)
        val scaleY = bufferHeight.toFloat() / height.coerceAtLeast(1)
        setPointer(x + dx * scaleX, y + dy * scaleY, pointerButtons)
    }

    internal fun setPointerButton(button: Int, down: Boolean) {
        val buttons = if (down) {
            pointerButtons or button
        } else {
            pointerButtons and button.inv()
        }
        val x = pointerX.takeUnless { it.isNaN() } ?: (bufferWidth / 2f)
        val y = pointerY.takeUnless { it.isNaN() } ?: (bufferHeight / 2f)
        setPointer(x, y, buttons)
    }

    internal fun clickPointer(button: Int) {
        setPointerButton(button, true)
        setPointerButton(button, false)
    }

    internal fun scrollPointer(x: Float, y: Float) {
        worker.scroll(x, y)
    }

    var capture=true
    var relative = false
        set(value) {
            if (field != value) releaseButtons()
            field = value
        }

    private enum class Gesture { Idle, Pending, Moving }
    private var gesture = Gesture.Idle
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var lastX = 0f
    private var lastY = 0f
    private var deadline = 0L
    private val longPress = Runnable {
        if (gesture == Gesture.Pending) {
            gesture = Gesture.Idle
            if (isAttachedToWindow && hasWindowFocus()) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                clickPointer(MotionEvent.BUTTON_SECONDARY)
            }
        }
    }

    private fun cancelGesture() {
        removeCallbacks(longPress)
        val releaseDrag = gesture == Gesture.Moving && !relative
        gesture = Gesture.Idle
        if (releaseDrag) setPointerButton(MotionEvent.BUTTON_PRIMARY, false)
    }

    fun releaseButtons() {
        cancelGesture()
        if (pointerButtons != 0) setPointer(pointerX, pointerY, 0)
        if (hasPointerCapture()) releasePointerCapture()
    }

    private fun moveFinger(event: MotionEvent) {
        if (gesture == Gesture.Idle) return
        val dx = event.x - lastX
        val dy = event.y - lastY
        if (gesture == Gesture.Pending) {
            if (dx * dx + dy * dy <= slop * slop) return
            removeCallbacks(longPress)
            gesture = Gesture.Moving
            // Start an absolute drag at the down point. Trackpad motion only moves the cursor.
            if (!relative) setPointerButton(MotionEvent.BUTTON_PRIMARY, true)
        }
        if (relative) movePointer(dx, dy) else pointer(event, pointerButtons)
        lastX = event.x
        lastY = event.y
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            cancelGesture()
            if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
            pointer(event, if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0 else event.buttonState)
            return true
        }
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelGesture()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelGesture()
                requestFocus()
                lastX = event.x
                lastY = event.y
                if (!relative) pointer(event, pointerButtons)
                gesture = Gesture.Pending
                deadline = event.downTime + ViewConfiguration.getLongPressTimeout()
                handler.postAtTime(longPress, deadline)
            }
            MotionEvent.ACTION_MOVE -> moveFinger(event)
            MotionEvent.ACTION_UP -> {
                moveFinger(event)
                if (gesture == Gesture.Pending) {
                    if (event.eventTime >= deadline) {
                        longPress.run()
                    } else {
                        clickPointer(MotionEvent.BUTTON_PRIMARY)
                        performClick()
                    }
                }
                cancelGesture()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                pointer(event, event.buttonState)
                return true
            }

            MotionEvent.ACTION_SCROLL -> {
                worker.scroll(
                    event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                    -event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                )
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon =
        PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this@VMView, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                editable?.clear()
                return sendText(text?.toString().orEmpty())
            }
            override fun finishComposingText(): Boolean {
                val word=editable?.toString().orEmpty()
                editable?.clear()
                return sendText(word)
            }
            override fun deleteSurroundingText(beforeLength:Int, afterLength:Int):Boolean {
                if(!editable.isNullOrEmpty())return super.deleteSurroundingText(beforeLength,afterLength)
                repeat(beforeLength.coerceIn(0,256)){tapKeyCode(KeyEvent.KEYCODE_DEL)}
                repeat(afterLength.coerceIn(0,256)){tapKeyCode(KeyEvent.KEYCODE_FORWARD_DEL)}
                return true
            }
            override fun performEditorAction(actionCode:Int):Boolean {
                finishComposingText()
                tapKeyCode(KeyEvent.KEYCODE_ENTER)
                return true
            }
        }
    }

    private val pending=ArrayDeque<KeyEvent>()
    private val typeNext=object:Runnable {
        override fun run(){
            if(!isAttachedToWindow || !hasWindowFocus() || worker!==VMRuntime.selected){pending.clear();return}
            repeat(4){
                val e=pending.removeFirstOrNull() ?: return
                setKeyCode(e.keyCode,e.action==KeyEvent.ACTION_DOWN)
            }
            if(pending.isNotEmpty())postDelayed(this,12)
        }
    }

    internal fun sendText(text:String, desktop:Boolean=false):Boolean {
        if(text.isEmpty())return true
        fun reject(message:String):Boolean {
            android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        if(text.length>4096)return reject(context.getString(sui.k.als.R.string.clip_err_too_long))
        val chars=text.replace("\r\n","\n").replace('\r','\n')
        val events=KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(chars.toCharArray())
        if(desktop || events==null || events.any{linuxScanCode(it.keyCode)<=0}) {
            val channel = worker.clipboard?.takeIf { it.ready }
                ?: return reject(context.getString(sui.k.als.R.string.clip_err_disconnected))
            channel.offer(chars) { sent ->
                if(!sent) reject(context.getString(sui.k.als.R.string.clip_err_send_failed))
                else postDelayed({
                    if(isAttachedToWindow && hasWindowFocus() && worker === VMRuntime.selected && worker.clipboard === channel) {
                        val ctrl = KeyEvent.KEYCODE_CTRL_LEFT
                        val held = isKeyCodeDown(ctrl)
                        if(!held) setKeyCode(ctrl,true)
                        tapKeyCode(KeyEvent.KEYCODE_V)
                        if(!held) setKeyCode(ctrl,false)
                    }
                },150)
            }
            return true
        }
        val start=pending.isEmpty()
        pending.addAll(events)
        if(start)post(typeNext)
        return true
    }

    internal fun handleHardwareKey(event: KeyEvent): Boolean {
        if(!capture)return false
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        val code = event.scanCode.takeIf { it > 0 } ?: linuxScanCode(event.keyCode)
        // Keep Android system controls outside the guest keyboard.
        if (code !in 1..111 && code !in 117..127) return false
        return setScanCode(code, event.action == KeyEvent.ACTION_DOWN)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if(!capture && event.device?.isVirtual==false)return false
        val scanCode = event.scanCode.takeIf { it > 0 } ?: linuxScanCode(keyCode)
        if (!setScanCode(scanCode, true)) {
            return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if(!capture && event.device?.isVirtual==false)return false
        val scanCode = event.scanCode.takeIf { it > 0 } ?: linuxScanCode(keyCode)
        if (!setScanCode(scanCode, false)) {
            return super.onKeyUp(keyCode, event)
        }
        return true
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            releaseButtons()
            releaseKeys()
        }
    }

    internal fun setKeyCode(keyCode: Int, down: Boolean): Boolean =
        setScanCode(linuxScanCode(keyCode), down)

    internal fun tapKeyCode(keyCode: Int) {
        if (setKeyCode(keyCode, true)) {
            setKeyCode(keyCode, false)
        }
    }

    internal fun isKeyCodeDown(keyCode: Int): Boolean = linuxScanCode(keyCode) in pressedKeys

    private fun setScanCode(scanCode: Int, down: Boolean): Boolean {
        if (scanCode <= 0) {
            return false
        }
        if (down) {
            if (pressedKeys.add(scanCode)) {
                worker.key(scanCode, true)
            }
        } else if (pressedKeys.remove(scanCode)) {
            worker.key(scanCode, false)
        }
        return true
    }

    internal fun releaseKeys() {
        removeCallbacks(typeNext)
        pending.clear()
        pressedKeys.forEach { worker.key(it, false) }
        pressedKeys.clear()
    }

    private fun linuxScanCode(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> 1
        KeyEvent.KEYCODE_1 -> 2
        KeyEvent.KEYCODE_2 -> 3
        KeyEvent.KEYCODE_3 -> 4
        KeyEvent.KEYCODE_4 -> 5
        KeyEvent.KEYCODE_5 -> 6
        KeyEvent.KEYCODE_6 -> 7
        KeyEvent.KEYCODE_7 -> 8
        KeyEvent.KEYCODE_8 -> 9
        KeyEvent.KEYCODE_9 -> 10
        KeyEvent.KEYCODE_0 -> 11
        KeyEvent.KEYCODE_MINUS -> 12
        KeyEvent.KEYCODE_EQUALS -> 13
        KeyEvent.KEYCODE_DEL -> 14
        KeyEvent.KEYCODE_TAB -> 15
        KeyEvent.KEYCODE_Q -> 16
        KeyEvent.KEYCODE_W -> 17
        KeyEvent.KEYCODE_E -> 18
        KeyEvent.KEYCODE_R -> 19
        KeyEvent.KEYCODE_T -> 20
        KeyEvent.KEYCODE_Y -> 21
        KeyEvent.KEYCODE_U -> 22
        KeyEvent.KEYCODE_I -> 23
        KeyEvent.KEYCODE_O -> 24
        KeyEvent.KEYCODE_P -> 25
        KeyEvent.KEYCODE_LEFT_BRACKET -> 26
        KeyEvent.KEYCODE_RIGHT_BRACKET -> 27
        KeyEvent.KEYCODE_ENTER -> 28
        KeyEvent.KEYCODE_CTRL_LEFT -> 29
        KeyEvent.KEYCODE_A -> 30
        KeyEvent.KEYCODE_S -> 31
        KeyEvent.KEYCODE_D -> 32
        KeyEvent.KEYCODE_F -> 33
        KeyEvent.KEYCODE_G -> 34
        KeyEvent.KEYCODE_H -> 35
        KeyEvent.KEYCODE_J -> 36
        KeyEvent.KEYCODE_K -> 37
        KeyEvent.KEYCODE_L -> 38
        KeyEvent.KEYCODE_SEMICOLON -> 39
        KeyEvent.KEYCODE_APOSTROPHE -> 40
        KeyEvent.KEYCODE_GRAVE -> 41
        KeyEvent.KEYCODE_SHIFT_LEFT -> 42
        KeyEvent.KEYCODE_BACKSLASH -> 43
        KeyEvent.KEYCODE_Z -> 44
        KeyEvent.KEYCODE_X -> 45
        KeyEvent.KEYCODE_C -> 46
        KeyEvent.KEYCODE_V -> 47
        KeyEvent.KEYCODE_B -> 48
        KeyEvent.KEYCODE_N -> 49
        KeyEvent.KEYCODE_M -> 50
        KeyEvent.KEYCODE_COMMA -> 51
        KeyEvent.KEYCODE_PERIOD -> 52
        KeyEvent.KEYCODE_SLASH -> 53
        KeyEvent.KEYCODE_SHIFT_RIGHT -> 54
        KeyEvent.KEYCODE_ALT_LEFT -> 56
        KeyEvent.KEYCODE_SPACE -> 57
        KeyEvent.KEYCODE_CAPS_LOCK -> 58
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F10 -> 59 + keyCode - KeyEvent.KEYCODE_F1
        KeyEvent.KEYCODE_F11 -> 87
        KeyEvent.KEYCODE_F12 -> 88
        KeyEvent.KEYCODE_CTRL_RIGHT -> 97
        KeyEvent.KEYCODE_ALT_RIGHT -> 100
        KeyEvent.KEYCODE_MOVE_HOME -> 102
        KeyEvent.KEYCODE_DPAD_UP -> 103
        KeyEvent.KEYCODE_PAGE_UP -> 104
        KeyEvent.KEYCODE_DPAD_LEFT -> 105
        KeyEvent.KEYCODE_DPAD_RIGHT -> 106
        KeyEvent.KEYCODE_MOVE_END -> 107
        KeyEvent.KEYCODE_DPAD_DOWN -> 108
        KeyEvent.KEYCODE_PAGE_DOWN -> 109
        KeyEvent.KEYCODE_INSERT -> 110
        KeyEvent.KEYCODE_FORWARD_DEL -> 111
        KeyEvent.KEYCODE_META_LEFT -> 125
        KeyEvent.KEYCODE_META_RIGHT -> 126
        else -> 0
    }
}

@Composable
internal fun VMScreen(launch: VMLaunch, onRetry: () -> Unit, onConsole: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val worker = VMRuntime.selected
    val activity = context as? Activity
    val pip = rememberVmPip(activity)
    val portraitNow = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    // A window transition must not renegotiate the guest's display mode.
    var lastPortrait by remember(launch.runId) { mutableStateOf(portraitNow) }
    if (!pip) SideEffect { lastPortrait = portraitNow }
    val portrait = if (pip) lastPortrait else portraitNow
    val shortSide = minOf(launch.width, launch.height)
    val longSide = maxOf(launch.width, launch.height)
    val displayWidth = if (portrait) shortSide else longSide
    val displayHeight = if (portrait) longSide else shortSide
    val controls=remember(worker){DisplayControls()}
    DisposableEffect(activity,controls.full) {


        val window = activity?.window
        val previousCutoutMode = window?.attributes?.layoutInDisplayCutoutMode
        val hideSystemBars = {
            if (window != null && controls.full) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener {
            if (it) {
                hideSystemBars()
            }
        }
        if (activity != null) {
            hideSystemBars()
            window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        }
        onDispose {
            window?.decorView?.viewTreeObserver?.takeIf { it.isAlive }
                ?.removeOnWindowFocusChangeListener(focusListener)
            if (window != null) {
                WindowInsetsControllerCompat(
                    window, window.decorView
                ).show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(window, true)
                if (previousCutoutMode != null) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = previousCutoutMode
                    }
                }
            }
        }
    }
    LaunchedEffect(worker.state) {
        if (worker.state == VMRunState.Stopped) activity?.finish()
    }
    if (worker.state == VMRunState.Failed) {
        Box(
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(24.dp),
            Alignment.Center
        ) {
            Card(
                shape = RoundedCornerShape(27.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(Modifier.padding(27.dp)) {
                    Text(
                        stringResource(if (worker.reachedRunning) R.string.vm_interrupted else R.string.qemu_start_failed),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        worker.failureMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .clickable {
                                val message = worker.failureMessage.orEmpty()
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("QEMU", message))
                            })
                    Row(Modifier.padding(top = 16.dp)) {
                        Button(onClick = onRetry) { Text(stringResource(R.string.vm_retry)) }
                        TextButton(onClick = onConsole) { Text(stringResource(R.string.vm_logs)) }
                    }
                }
            }
        }
    } else {
        var hidden by worker.keysHidden
        DisposableEffect(activity){
            val original=activity?.requestedOrientation
            onDispose{if(original!=null)activity.requestedOrientation=original}
        }
        val imeUp=androidx.compose.foundation.layout.WindowInsets.ime.getBottom(LocalDensity.current)>0
        val view=remember(worker){VMDisplay(context)}
        Box(modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).then(if(pip || controls.full)Modifier else Modifier.systemBarsPadding())){
            key(worker){AndroidView(factory = {
                view
            }, modifier = Modifier.fillMaxSize(), update = {
                it.configure(displayWidth, displayHeight, pip || hidden || imeUp) { hidden=true }
                it.screen.capture=controls.capture
                it.screen.relative=controls.relative
                val fit=pip || controls.fit
                it.post{it.scaleTo(fit,displayWidth,displayHeight)}
            })}
            Session(launch,hidden,{hidden=!hidden},onConsole,controls,view,displayWidth,displayHeight,pip)
        }
    }
}
