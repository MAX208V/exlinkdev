package io.github.sol01st.nobrowser.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.sol01st.nobrowser.R
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.UrlUtil

/**
 * 自绘的「打开 XX」悬浮气泡（HyperCopy / LinkGo 那种自己做 UI 的方案）。
 *
 * 为什么不复用 aicr 的气泡：那条 cue 由系统渲染，触摸事件在 aicr 的容器里就被消费掉了，
 * 没法可靠地做拖动。自己加一个 overlay 窗口，手势、位置、样式全部可控。
 *
 * 触发来自 Xposed 侧（系统剪贴板写入，或 aicr 读取剪贴板兜底），通过
 * ChooserPosProvider 的 show 方法进来。服务常驻（前台通知），这样跨进程调用时
 * 不会撞上 Android 12+ 的后台启动前台服务限制。
 */
class BubbleOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var bubble: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var hideRunnable: Runnable? = null

    /** 用户记住的目标 y。键盘避让只在气泡存活期间临时夹住，不改这个值，收起键盘能回原位。 */
    private var desiredY = 0
    private var imeWatch: Runnable? = null
    /** 气泡出现的时间点：头 1 秒内加密查询键盘位置。 */
    private var watchStartAt = 0L

    /** 键盘顶边在屏幕上的 y（0 = 没有键盘）；悬浮窗自己拿不到 ime inset，只能靠 root 查 WMS。 */
    private var lastIme = 0
    @Volatile
    private var imeBusy = false
    /** 反射拿到过键盘高度就为 true，之后不再走 root 那条路。 */
    private var reflectOk = false
    private val imeIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "bubble-ime").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra(EXTRA_PKG)
        val url = intent?.getStringExtra(EXTRA_URL)
        if (!pkg.isNullOrBlank() && !url.isNullOrBlank()) {
            handler.post { display(pkg, url) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        removeBubble()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- 气泡

    private fun display(pkg: String, url: String) {
        if (!Settings.canDrawOverlays(this)) {
            android.util.Log.w(TAG, "no overlay permission")
            return
        }
        removeBubble()

        val pm = packageManager
        // pkg 为空 = 没命中任何规则，改弹「用浏览器打开」：图标用系统默认浏览器
        val targetPkg = if (pkg.isNotBlank()) {
            pkg
        } else {
            runCatching {
                val probe = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                pm.resolveActivity(probe, 0)?.activityInfo?.packageName
            }.getOrNull().orEmpty()
        }
        val appInfo = runCatching { pm.getApplicationInfo(targetPkg, 0) }.getOrNull()
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?: if (targetPkg.isBlank()) "浏览器" else targetPkg

        val density = resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        val icon = ImageView(this).apply {
            val drawable = appInfo?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
                ?: runCatching { pm.defaultActivityIcon }.getOrNull()
            drawable?.let { setImageDrawable(it) }
            layoutParams = LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt())
        }
        val text = TextView(this).apply {
            // 应用名单独染成柔和的蓝，和「打开」区分开（饱和度别太高，浅色下容易刺眼）
            val accent = if (isDark()) Color.parseColor("#8FB4E8") else Color.parseColor("#4E7FC4")
            val base = if (isDark()) Color.WHITE else Color.parseColor("#1A1A1A")
            val span = android.text.SpannableStringBuilder("打开" + label)
            span.setSpan(
                android.text.style.ForegroundColorSpan(accent),
                2,
                2 + label.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            this.text = span
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            // 中等偏粗，和官方气泡的字重接近（纯 BOLD 在小字号上会糊）
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(base)
            setPadding((8 * density).toInt(), 0, 0, 0)
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = 26 * density
                setColor(if (isDark()) Color.parseColor("#F0202020") else Color.parseColor("#FAFFFFFF"))
                setStroke((0.5f * density).toInt(), Color.parseColor("#33000000"))
            }
            elevation = 6 * density
            addView(icon)
            addView(text)
            setOnClickListener { open(pkg, url) }
            setOnTouchListener(dragListener())
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            // 贴右边：gravity=END 时 x 是「距右边界」的偏移，尽量对齐官方气泡
            gravity = Gravity.TOP or Gravity.END
            x = (6 * resources.displayMetrics.density).toInt()
            val savedY = UiPrefs.bubbleY(this@BubbleOverlayService)
            desiredY = if (savedY >= 0) {
                savedY
            } else {
                (resources.displayMetrics.heightPixels * 0.62f).toInt()
            }
            y = desiredY
            // 让窗口参与 ime inset 的分发，这样 view 上的 onApplyWindowInsets 才可能拿到键盘高度
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { fitInsetsTypes = WindowInsets.Type.ime() }
            }
        }

        // 悬浮窗能不能收到 ime inset 因机型而异（本机实测恒为 0），能收到才接管位置
        row.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                // 统一换算成「键盘顶边在屏幕上的 y」，0 表示没有键盘
                val top = if (ime > 0) {
                    screenRealHeight() - ime
                } else {
                    0
                }
                // 只有真的读到高度时才接管位置：多数机型这里恒为 0，
                // 让它每次布局都写 0 会把反射算出来的位置反复冲掉。
                if (ime > 0 && top != lastIme) {
                    lastIme = top
                    clampAboveIme()
                }
            }
            insets
        }

        runCatching { windowManager.addView(row, lp) }.onSuccess {
            bubble = row
            params = lp
            // 弹出动画：对标官方气泡，从下方轻微上浮 + 由 0.88 放到 1 + 淡入
            val rise = 12 * density
            row.alpha = 0f
            row.scaleX = 0.88f
            row.scaleY = 0.88f
            row.translationY = rise
            row.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
            // 先按当前输入法高度夹一次，之后气泡存活期间持续跟随键盘的弹出 / 收起
            row.post { clampAboveIme() }
            startImeWatch()
            hideRunnable = Runnable { removeBubble() }.also { handler.postDelayed(it, SHOW_MILLIS) }
            android.util.Log.i(TAG, "bubble shown at y=" + lp.y)
        }.onFailure {
            android.util.Log.w(TAG, "addView failed", it)
        }
    }

    /**
     * 反射 InputMethodManager#getInputMethodWindowVisibleHeight()。
     *
     * 这是悬浮窗不靠 root 唯一有可能读到键盘高度的口子（隐藏 API，可能被 hiddenapi 限制拦掉）。
     * 拿不到就返回 0，不影响气泡正常显示。
     */
    private fun imeHeightReflect(): Int = runCatching {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val method = imm.javaClass.getDeclaredMethod("getInputMethodWindowVisibleHeight")
        method.isAccessible = true
        (method.invoke(imm) as? Int) ?: 0
    }.getOrDefault(0)

    /** 屏幕物理高度（含状态栏）。displayMetrics 会少掉状态栏那一截，拿它算键盘顶边会偏上。 */
    private fun screenRealHeight(): Int = runCatching {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        dm.heightPixels
    }.getOrDefault(resources.displayMetrics.heightPixels)

    /** 主线程直接问一次键盘高度，成功就更新 lastIme（键盘顶边）。 */
    private fun refreshImeFromReflect() {
        if (bubble == null) return
        val height = imeHeightReflect()
        val realH = screenRealHeight()
        val top = if (height in 1..realH) realH - height else 0
        if (height > 0) reflectOk = true
        if (top != lastIme) {
            lastIme = top
            clampAboveIme()
        }
    }

    /**
     * 从 dumpsys 里读输入法窗口顶边（需要 root）。
     *
     * 悬浮窗在 Android 上拿不到 ime inset（实测 view inset 和 currentWindowMetrics 都是 0），
     * 只有 WMS 的 InsetsSource 里有真实 frame，所以退一步用 root 读。
     * 返回 -1 表示没读到（没 root / 命令失败），0 表示键盘不在。
     */
    private fun imeTopFromRoot(): Int {
        val out = RootShell.capture(
            "dumpsys window displays 2>/dev/null | grep -m1 'type=ime'",
        ) ?: return -1
        if (!out.contains("visible=true")) return 0
        val frame = Regex("frame=\\[\\d+,(\\d+)\\]").find(out) ?: return -1
        return frame.groupValues[1].toIntOrNull() ?: -1
    }

    /** 后台线程查一次键盘顶边，结果回主线程应用（su 会阻塞，不能在主线程跑）。 */
    private fun refreshImeFromRoot() {
        if (imeBusy) return
        imeBusy = true
        imeIo.execute {
            val top = runCatching {
                if (RootShell.hasRoot()) imeTopFromRoot() else -1
            }.getOrDefault(-1)
            handler.post {
                imeBusy = false
                if (bubble == null) return@post
                val normalized = if (top > 0) top else 0
                if (normalized != lastIme) {
                    lastIme = normalized
                    clampAboveIme()
                }
            }
        }
    }

    /** 键盘弹起时把气泡抬到键盘上方；不动 desiredY，所以键盘收起能回到用户记的位置。 */
    private fun clampAboveIme() {
        val view = bubble ?: return
        val lp = params ?: return
        val screenH = screenRealHeight()
        val height = if (view.height > 0) view.height else (44 * resources.displayMetrics.density).toInt()
        val margin = (10 * resources.displayMetrics.density).toInt()
        // lastIme 存的是「键盘顶边 y」，0 = 没有键盘
        val hasIme = lastIme in 1 until screenH
        val limit = (if (hasIme) lastIme else screenH) - height - margin
        val target = if (hasIme) minOf(desiredY, limit) else desiredY
        if (target != lp.y) {
            lp.y = target.coerceAtLeast(0)
            runCatching { windowManager.updateViewLayout(view, lp) }
        }
    }

    /** 气泡存活期间每 400ms 让后台查一次键盘顶边，随键盘弹出 / 收起跟随。 */
    private fun startImeWatch() {
        stopImeWatch()
        val runnable = object : Runnable {
            override fun run() {
                if (bubble == null) return
                refreshImeFromReflect()
                // 反射能读到高度就不用再折腾 su
                if (!reflectOk) refreshImeFromRoot()
                // 刚弹出的头 1 秒查得密一点：键盘刚弹起时第一次可能还是 0，避免一次可见的错位
                val elapsed = android.os.SystemClock.elapsedRealtime() - watchStartAt
                handler.postDelayed(this, if (elapsed < 1000L) 80L else 300L)
            }
        }
        imeWatch = runnable
        watchStartAt = android.os.SystemClock.elapsedRealtime()
        // 立刻查一次，别让用户先看到 400ms 的错位
        handler.post(runnable)
    }

    private fun stopImeWatch() {
        imeWatch?.let { handler.removeCallbacks(it) }
        imeWatch = null
        lastIme = 0
    }

    private fun removeBubble() {
        stopImeWatch()
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        params = null
    }

    /**
     * 手势分三种：
     * - 轻点：打开链接
     * - 没长按就横向滑：跟着手指走、越滑越淡，松手超过阈值就飞出去消失
     * - 长按 250ms 后拖动：上下挪位置，松手写回（和官方气泡一致）
     */
    private fun dragListener(): View.OnTouchListener {
        val density = resources.displayMetrics.density
        val slop = 10 * density
        val dismissPx = (resources.displayMetrics.widthPixels * 0.26f).toInt()
        val margin = (10 * density).toInt()
        var downRawX = 0f
        var downRawY = 0f
        var baseX = 0
        var baseY = 0
        var armed = false
        var dragging = false
        var swiping = false
        var arm: Runnable? = null
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    baseX = params?.x ?: 0
                    baseY = params?.y ?: 0
                    armed = false
                    dragging = false
                    swiping = false
                    val runnable = Runnable {
                        armed = true
                        // 进入拖动状态给一次长按反馈，免得用户不知道抓住了
                        runCatching {
                            view.performHapticFeedback(
                                android.view.HapticFeedbackConstants.LONG_PRESS,
                            )
                        }
                    }
                    arm = runnable
                    view.postDelayed(runnable, 250)
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!armed && !dragging && !swiping &&
                        kotlin.math.hypot(dx.toDouble(), dy.toDouble()) > slop
                    ) {
                        // 一离开就取消长按：横向为主算滑走，纵向为主也不接管（交回点击流程）
                        arm?.let { view.removeCallbacks(it) }
                        if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) swiping = true
                    }
                    if (swiping) {
                        params?.let { lp ->
                            lp.x = (baseX - dx.toInt()).coerceAtLeast(-view.width)
                            runCatching { windowManager.updateViewLayout(view, lp) }
                        }
                        // 越滑越淡，滑到阈值附近基本透明
                        val solid = 1f - (kotlin.math.abs(dx) / (dismissPx * 1.5f)).coerceIn(0f, 1f)
                        view.alpha = solid.coerceAtLeast(0.12f)
                        return@OnTouchListener true
                    }
                    if (armed) {
                        dragging = true
                        val screenH = screenRealHeight()
                        val bubbleH = if (view.height > 0) view.height else (44 * density).toInt()
                        // 键盘弹着的时候拖不进键盘区，上限正好卡在键盘上沿
                        val upper = if (lastIme in 1 until screenH) lastIme - bubbleH - margin else screenH - 40
                        params?.let { lp ->
                            lp.y = (baseY + dy.toInt()).coerceIn(0, upper.coerceAtLeast(0))
                            runCatching { windowManager.updateViewLayout(view, lp) }
                        }
                        return@OnTouchListener true
                    }
                    false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    arm?.let { view.removeCallbacks(it) }
                    armed = false
                    when {
                        swiping -> {
                            swiping = false
                            val moved = (params?.x ?: baseX) - baseX
                            if (kotlin.math.abs(moved) > dismissPx) {
                                flyOut(moved.toFloat())
                            } else {
                                // 没滑够就弹回原位
                                params?.let { lp ->
                                    lp.x = baseX
                                    runCatching { windowManager.updateViewLayout(view, lp) }
                                }
                                view.animate().alpha(1f).setDuration(140).start()
                            }
                            true
                        }

                        dragging -> {
                            dragging = false
                            params?.let {
                                desiredY = it.y
                                UiPrefs.setBubbleY(this, it.y)
                            }
                            // 松手再确认一次，保证不会停在键盘下面
                            clampAboveIme()
                            true
                        }

                        else -> false
                    }
                }

                else -> false
            }
        }
    }

    /** 滑走：继续朝滑动方向甩出屏幕，同时淡出，结束后移除气泡。 */
    private fun flyOut(movedX: Float) {
        val view = bubble ?: return
        val lp = params ?: return
        stopImeWatch()
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        val dir = if (movedX > 0) 1 else -1
        @Suppress("DEPRECATION")
        val targetX = lp.x + dir * (resources.displayMetrics.widthPixels + view.width)
        val startX = lp.x
        val anim = android.animation.ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { a ->
                lp.x = a.animatedValue as Int
                runCatching { windowManager.updateViewLayout(view, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    removeBubble()
                }
            })
        }
        view.animate().alpha(0f).setDuration(180).start()
        anim.start()
    }

    private fun open(pkg: String, url: String) {
        removeBubble()
        val store = RuleStore(this)
        // 总开关关掉时按空规则表处理：直接交给浏览器，和「规则全部失效」的语义保持一致
        val rules = if (store.loadRulesEnabled()) store.loadDispatch() else emptyList()
        val rule = UrlUtil.matchDispatch(url, rules, DispatchRule.FROM_COPY)
        val intent = if (rule != null) {
            val intent = when (rule.action) {
                DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                }

                DispatchRule.OPEN_SCHEME -> {
                    val expanded = UrlUtil.expandDispatch(url, rule)
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(expanded.ifBlank { rule.scheme }))
                }

                else -> Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
            }
            if (rule.activity.isNotBlank() && rule.action != DispatchRule.OPEN_SEND) {
                intent.setClassName(rule.target, rule.activity)
            } else {
                intent.setPackage(rule.target)
            }
            intent
        } else {
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                if (pkg.isNotBlank()) setPackage(pkg)
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // 默认不碰 root：有悬浮窗权限就已经是后台启动的合法豁免项，
        // 加上 system_server 侧 hook 会放行我们自己的后台启动，普通用户完全够用。
        // 只有显式打开「用 root 加速」才走 am start，那时 su 授权框才可能出现。
        val boost = store.loadRootBoost()
        if (boost && startViaRoot(intent)) return

        val handler = intent.resolveActivity(packageManager)
        if (handler == null) {
            toast("目标不收这条链接，改用浏览器")
            openBrowser(url, boost)
            return
        }
        runCatching { startActivity(intent) }.onFailure {
            if (boost && startViaRoot(intent)) return
            toast("启动失败 " + it.javaClass.simpleName)
            openBrowser(url, boost)
        }
    }

    /**
     * 用 root 的 `am start` 拉起目标。
     *
     * 这是这一版的关键修复：气泡是后台服务，Android 10+ 不允许后台应用直接 startActivity，
     * 目标 App 收不到就表现为「点了没反应」，之前只能靠浏览器兜底，看起来像规则不生效。
     */
    private fun startViaRoot(intent: Intent): Boolean {
        if (!RootShell.hasRoot()) return false
        val cmd = StringBuilder("am start --user 0")
        when (intent.action) {
            Intent.ACTION_SEND -> {
                cmd.append(" -a android.intent.action.SEND -t 'text/plain'")
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) cmd.append(" --es android.intent.extra.TEXT ").append(quote(text))
            }

            else -> {
                cmd.append(" -a android.intent.action.VIEW")
                val data = intent.dataString
                if (!data.isNullOrBlank()) cmd.append(" -d ").append(quote(data))
            }
        }
        val component = intent.component
        val target = intent.`package`
        if (component != null) {
            cmd.append(" -n ").append(component.flattenToShortString())
        } else if (!target.isNullOrBlank()) {
            cmd.append(" -p ").append(target)
        }
        val out = RootShell.capture(cmd.toString()) ?: return false
        val ok = out.contains("Starting:") || out.contains("Warning: Activity not started")
        if (!ok) android.util.Log.w(TAG, "am start failed: " + out.take(200))
        return ok
    }

    private fun quote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    /** 兜底：规则目标起不来时至少让用户看到浏览器打开了网页。 */
    private fun openBrowser(url: String, boost: Boolean = false) {
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (boost && startViaRoot(intent)) return
        runCatching { startActivity(intent) }
    }

    private fun toast(msg: String) {
        runCatching {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun isDark(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "复制气泡", NotificationManager.IMPORTANCE_MIN),
            )
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pi = intent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("复制直达气泡已开启")
            .setContentText("复制链接时会弹出「打开 XX」提示")
            .setOngoing(true)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
    }

    companion object {
        private const val TAG = "ExLinkBubble"
        private const val CHANNEL_ID = "bubble_overlay"
        private const val NOTIFICATION_ID = 1001
        private const val SHOW_MILLIS = 5000L

        @Volatile
        private var instance: BubbleOverlayService? = null

        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_URL = "url"

        /**
         * 跨进程调用的入口。
         *
         * 不依赖静态实例：直接把内容塞进 Intent 让服务自己处理，
         * 这样即使 app 进程刚被回收、服务刚重建也不会丢（之前 show 用静态 instance
         * 判断，进程一换就永远是 null，气泡一次都不显示）。
         */
        fun show(context: Context, pkg: String, url: String): Boolean {
            val intent = Intent(context, BubbleOverlayService::class.java)
                .putExtra(EXTRA_PKG, pkg)
                .putExtra(EXTRA_URL, url)
            return runCatching {
                if (instance == null) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            }.getOrDefault(false)
        }

        fun isRunning(): Boolean = instance != null
    }
}
