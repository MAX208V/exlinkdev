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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
        val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?: pkg

        val density = resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        val icon = ImageView(this).apply {
            appInfo?.let { runCatching { setImageDrawable(pm.getApplicationIcon(it)) } }
            layoutParams = LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt())
        }
        val text = TextView(this).apply {
            this.text = "打开" + label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (isDark()) Color.WHITE else Color.parseColor("#1A1A1A"))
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
            y = if (savedY >= 0) savedY else (resources.displayMetrics.heightPixels * 0.62f).toInt()
        }

        runCatching { windowManager.addView(row, lp) }.onSuccess {
            bubble = row
            params = lp
            hideRunnable = Runnable { removeBubble() }.also { handler.postDelayed(it, SHOW_MILLIS) }
            android.util.Log.i(TAG, "bubble shown at y=" + lp.y)
        }.onFailure {
            android.util.Log.w(TAG, "addView failed", it)
        }
    }

    private fun removeBubble() {
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        params = null
    }

    /** 长按 250ms 后才能上下拖动（触发时振动反馈），松手写回位置；短按照常点击。 */
    private fun dragListener(): View.OnTouchListener {
        var downRawY = 0f
        var baseY = 0
        var armed = false
        var dragging = false
        var arm: Runnable? = null
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    baseY = params?.y ?: 0
                    armed = false
                    dragging = false
                    view.isPressed = true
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
                    if (!armed) {
                        // 没长按就先动 = 普通滑动，取消长按并交给正常点击流程
                        if (kotlin.math.abs(event.rawY - downRawY) >
                            (8 * resources.displayMetrics.density)
                        ) {
                            arm?.let { view.removeCallbacks(it) }
                        }
                        return@OnTouchListener false
                    }
                    dragging = true
                    view.isPressed = false
                    val dy = (event.rawY - downRawY).toInt()
                    params?.let { lp ->
                        lp.y = (baseY + dy).coerceIn(0, resources.displayMetrics.heightPixels - 40)
                        runCatching { windowManager.updateViewLayout(view, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    arm?.let { view.removeCallbacks(it) }
                    view.isPressed = false
                    armed = false
                    if (dragging) {
                        params?.let { UiPrefs.setBubbleY(this, it.y) }
                        dragging = false
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
        }
    }

    private fun open(pkg: String, url: String) {
        removeBubble()
        val rules = RuleStore(this).loadDispatch()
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
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).setPackage(pkg.ifBlank { null })
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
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
