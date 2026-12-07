package com.multipicture.next.wallpaper

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.util.LruCache
import android.view.Choreographer
import android.view.Display
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.ViewConfiguration
import com.multipicture.next.R
import com.multipicture.next.data.BackgroundMode
import com.multipicture.next.data.FolderScanner
import com.multipicture.next.data.ImageRef
import com.multipicture.next.data.ScaleMode
import com.multipicture.next.data.ShardIndex
import com.multipicture.next.data.SortOrder
import com.multipicture.next.data.ScanResult
import com.multipicture.next.data.ScreenTransition
import com.multipicture.next.data.TransitionMode
import com.multipicture.next.data.WallpaperConfig
import com.multipicture.next.data.WallpaperPrefs
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 多图动态壁纸服务。
 *
 * 线程模型：所有绘制与状态都在主线程（WallpaperService 回调线程），按 Choreographer 帧节拍合并重绘；
 * 文件夹扫描（scanThread）与图片解码（decodeThread）拆分为两个独立后台线程，
 * 避免 20 万级图库扫描阻塞单张切图解码。
 */
class MultiPictureWallpaperService : WallpaperService() {

    private lateinit var scanThread: HandlerThread
    private lateinit var scanHandler: Handler
    private lateinit var decodeThread: HandlerThread
    private lateinit var decodeHandler: Handler

    override fun onCreate() {
        super.onCreate()
        scanThread = HandlerThread("MultiPicture-Scanner", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        scanHandler = Handler(scanThread.looper)
        decodeThread = HandlerThread("MultiPicture-Decoder", Process.THREAD_PRIORITY_MORE_FAVORABLE).also { it.start() }
        decodeHandler = Handler(decodeThread.looper)
    }

    override fun onDestroy() {
        scanThread.quitSafely()
        decodeThread.quitSafely()
        super.onDestroy()
    }

    override fun onCreateEngine(): Engine = PictureEngine()

    /** 双击判定状态：记录上一次轻点的时间与坐标（触摸通道与 onCommand 通道各自独立）。 */
    private class TapState(var time: Long = 0L, var x: Float = 0f, var y: Float = 0f)

    /** 预取队列里的一项：基准索引 + 当时的 key（key 用于识别图库是否已被重扫替换）。 */
    private class PrefetchItem(val base: Int, val key: String)

    /**
     * 一条倒影带（顶部或底部）的 [PorterDuff.Mode.DST_IN] 渐变缓存。
     *
     * Paint 上的 Xfermode 常驻、[colors] 数组只分配一次；Shader 只在几何/浓度变化时重建，
     * 所以每帧绘制路径里不产生任何新对象。
     */
    private class MirrorGradient {
        val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

        /** 与 companion 中 [MIRROR_STOP_POSITIONS] 一一对应；长度不符时在 [applyMirrorGradient] 重建。 */
        var colors = IntArray(5)
        var gradTop = Float.NaN
        var gradBottom = Float.NaN
        var maxAlpha = -1
        var downwards = false
    }

    inner class PictureEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val service = this@MultiPictureWallpaperService
        private val mainHandler = Handler(Looper.getMainLooper())
        private val choreographer = Choreographer.getInstance()
        private val prefs = WallpaperPrefs.prefs(service)
        private var config: WallpaperConfig = WallpaperPrefs.load(prefs)
        private val shuffleSeed = System.currentTimeMillis()
        private val random = java.util.Random()

        // ---- Surface 状态 ----
        private var surfaceW = 0
        private var surfaceH = 0
        private var surfaceReady = false
        private var visibleNow = false

        /**
         * 本引擎实例建立后是否经历过「不可见 / 表面销毁」。
         *
         * 新建引擎只是把恢复出来的那张图重新画一遍，此时补切是多余的：
         * 点亮瞬间会先看到恢复图、紧接着又换成下一张（若系统同时建了多个实例，每个各补切一次，
         * 就是用户反馈的「点亮后锁屏壁纸快速闪好几张」）。
         */
        private var everHidden = false
        private var isLockScreen = false
        private var useHardwareCanvas = true
        private var squareFixApplied = false
        private val displaySize = Point()

        // ---- 桌面滑动 offset ----
        private var rawX = 0.5f
        private var rawY = 0.5f
        private var xStep = 0f
        private var shownX = 0.5f
        private var animating = false
        private var animFrom = 0f
        private var animTo = 0f
        private var animStart = 0L
        private var systemScrolls = false
        private var frameScheduled = false
        private val frameCallback = Choreographer.FrameCallback { onFrame() }

        // ---- 图片列表与解码缓存（主图源） ----
        private var scan: ScanResult? = null
        private var images: ArrayList<ImageRef> = ArrayList()
        @Volatile
        private var scanGen = 0
        private var lastScanAt = 0L

        // ---- 锁屏图源 ----
        private var lockScan: ScanResult? = null
        private var lockImages: ArrayList<ImageRef> = ArrayList()
        @Volatile
        private var lockScanGen = 0

        // ---- 扫描状态（流式扫描期间为 true） ----
        private var isScanningMain = false
        private var isScanningLock = false

        // ---- 图片索引（当前显示第几张） ----
        private var currentIndex = 0
        private var lockIndex = 0

        /**
         * 上次退出/被系统回收前显示的那一张（key + 序号）。
         *
         * 40 万张的索引表本身就有上百 MB 常驻内存，内存紧张时系统会回收壁纸进程；没有这份记录，
         * 进程重启后 `currentIndex` 从 0 开始，观感就是「卡一下之后回到刚设壁纸时那张」。
         */
        private var restoreKey: String? = prefs.getString(WallpaperPrefs.KEY_LAST_SHOWN_KEY, null)
        private var restoreIndex: Int = prefs.getInt(WallpaperPrefs.KEY_LAST_SHOWN_INDEX, 0)
        private var positionRestored = false

        // ---- 分区索引（大图库专用：只把一个分区读进内存，按时间轮换） ----
        /** 当前是否处于分区索引模式（false = 整库常驻内存的旧模式）。 */
        private var shardMode = false
        /** 当前分区号；-1 表示尚未选定。 */
        private var currentShard = -1
        /** 进入当前分区的时间（elapsedRealtime），用于按 [WallpaperPrefs.SHARD_PERIOD_MS] 轮换。 */
        private var shardSince = 0L
        /** 本轮轮转顺序（洗牌后的分区号），以及走到第几个。 */
        private var shardOrder: List<Int> = emptyList()
        private var shardOrderPos = 0
        /** 分区内的洗牌袋：保证一轮之内不重样。 */
        private var shardBag: IntArray? = null
        private var shardBagPos = 0

        // ---- 自动切换计时 ----
        // 初始化为当前时间，防止 elapsed=now-0 导致首次 scheduleAutoSwitch delay=0 无限循环
        private var lastSwitchAt = SystemClock.elapsedRealtime()

        /** 上次自动切图的墙上时间：唯一的计时基准，进程重建后也有效。 */
        private var lastSwitchWall = 0L

        /** 本次引擎生命周期内自动切图的次数（写进偏好，状态卡展示，用于定位「到底有没有跑」）。 */
        private var autoSwitchFires = 0

        // ---- 双击检测（触摸通道与 onCommand 通道独立状态，避免坐标空间/双派发互相覆盖） ----
        private val touchTap = TapState()
        private val commandTap = TapState()
        private var lastDoubleTapAt = 0L
        private var touchDownTime = 0L
        private var touchDownX = 0f
        private var touchDownY = 0f
        private var touchMoved = false
        private val touchSlopSq: Float
        private val doubleTapSlopSq: Float

        init {
            val vc = ViewConfiguration.get(service)
            val density = service.resources.displayMetrics.density
            val touchSlop = vc.scaledTouchSlop.toFloat().coerceAtLeast(16f * density)
            val doubleTapSlop = vc.scaledDoubleTapSlop.toFloat().coerceAtLeast(100f * density)
            touchSlopSq = touchSlop * touchSlop
            doubleTapSlopSq = doubleTapSlop * doubleTapSlop
        }

        /** 最近一次成功绘制的解码图：新图异步解码期间用于兜底，避免切图闪黑。 */
        private var lastDrawnPic: DecodedPicture? = null

        // ---- 过渡动画状态 ----
        /** 正在淡出的旧图（过渡期间保持引用，结束后置 null 交还缓存管理）。 */
        private var transitionOldPic: DecodedPicture? = null
        private var transitionOldIndex = 0
        private var transitionProgress = 0f    // 0..1，1 = 结束
        private var transitionStart = 0L
        private var inTransition = false
        private val transitionRandom = java.util.Random()
        /** RANDOM 模式下本次实际使用的类型（从 FADE/SLIDE/ZOOM/FLIP 中随机选）。 */
        private var resolvedTransitionMode = TransitionMode.NONE

        // ---- 屏间过渡（桌面翻页时相邻两屏各自的位移 / 缩放 / 透明度） ----
        /** 随机模式下本轮待选的效果（不含 RANDOM 自身），按轮转顺序取用，取完一轮重新洗牌。 */
        private val randomScreenTransitions = ScreenTransition.entries
            .filter { it != ScreenTransition.RANDOM }
            .toMutableList()
        private var randomScreenTransitionIndex = -1
        /** 本次翻页实际生效的效果：随机模式在翻页开始时确定，翻页过程中不再变化。 */
        private var resolvedScreenTransition = ScreenTransition.FOLLOW
        /** 上一次采样时是否已处于“两屏之间”，用于判定一次新翻页的开始（原版 is_in_transition 上升沿）。 */
        private var screenScrollInProgress = false
        // 当前这一屏的过渡参数（每帧复用，不分配对象）
        private var screenTranslateX = 0f
        private var screenTranslateY = 0f
        private var screenScale = 1f
        private var screenAlpha = 1f
        private var screenHasClip = false
        private val screenClipRect = RectF()

        @Volatile
        private var decodeGen = 0
        private var decodeViewW = 0
        private var decodeViewH = 0
        private val pending = HashSet<String>()

        /**
         * 解码失败记录：`key -> 上次失败时刻（elapsedRealtime）`。
         *
         * 原先是永久黑名单（HashSet），一次 OOM / 超时就把这张图永久踢掉：选中它时
         * `pictureAt()` 永远返回 null，画面只能退回 `lastDrawnPic`（常常就是第一张图），
         * 于是出现“卡顿一下之后就固定回退同一张图”。现在改成**退避重试**：
         * 距上次失败超过 [DECODE_RETRY_MS] 会重新尝试解码。
         */
        private val failed = HashMap<String, Long>()

        /** 最近随机抽中的图片 key（环形，上限 [RANDOM_HISTORY]）：避免短时间内重复抽到同一张。 */
        private val recentRandomKeys = ArrayDeque<String>(RANDOM_HISTORY)

        /**
         * 预取队列：定时切图/双击切图前就提前算好并解码“下一张”。
         * 20 万级图库单张大图解码可能几百毫秒，等切换那一刻才解码，观感上就是“没切 / 卡住”。
         */
        /** 已经算好并开始解码的后续图片（最多 [PREFETCH_AHEAD] 张），切图时直接取队首。 */
        private val prefetchItems = ArrayDeque<PrefetchItem>()

        /**
         * 待提交的下一张（基准索引 + key）。
         *
         * 双击/定时切图时如果目标图还没解码好，**不移动可见索引**：画面继续显示当前这张，
         * 等解码线程把目标图解好再一次性提交（[resolvePendingSwitch]）。
         * 这样连续快速双击也不会出现「索引一路跳、画面却停在/退回第一张」的观感。
         */
        private var pendingSwitchBase = -1
        private var pendingSwitchKey: String? = null

        /** 待提交目标的记录时间（elapsedRealtime），配合 [PENDING_TIMEOUT_MS] 做看门狗。 */
        private var pendingSince = 0L

        /** 引擎是否仍然存活；onDestroy 置 false，用来终止心跳续命。 */
        private var engineAlive = true

        /**
         * 每屏一图模式下“某一屏被单独换过图”的覆盖表：page -> 图片下标。
         *
         * 双击只影响当前这一屏，其它屏继续按 [baseIndex] 顺延；重扫/换图源/切换缩放时会清空。
         */
        private val pageOverrides = HashMap<Int, Int>()

        /** 单屏切图的待解码目标（哪一屏、换到哪张、key），解码完成即提交。 */
        private var pendingPage = -1
        private var pendingPageIndex = -1
        private var pendingPageKey: String? = null

        /** 上一次真正触发切图的时间（uptimeMillis），用于双击切图的冷却窗口。 */
        private var lastSwitchTriggerAt = 0L

        private val cache = object : LruCache<String, DecodedPicture>(cacheBudgetBytes()) {
            override fun sizeOf(key: String, value: DecodedPicture): Int = value.byteCount
        }

        // ---- 绘制辅助对象（复用，避免每帧分配） ----
        private val viewport = RectF()
        private val pageRect = RectF()
        private val clipRect = RectF()
        private val matrix = Matrix()
        private val matrix2 = Matrix()   // 过渡第二图复用
        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val bitmapPaintAlpha = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val blurPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        // 背景压暗：真模糊底图 + 20% 暗色，既保证留白处有质感又不至于压死模糊纹理
        private val dimPaint = Paint().apply { color = 0x33000000 }
        private val messageBgPaint = Paint()

        // ---- 触摸诊断标记 ----
        // 用于判断桌面到底有没有把轻点事件送到动态壁纸：收到事件就在落点画一个会消退的圆环。
        // 触摸通道画白色圆环，onCommand(COMMAND_TAP) 通道画橙色圆环。
        private var tapMarkUntil = 0L
        private var tapMarkX = 0f
        private var tapMarkY = 0f
        private var tapMarkIsCommand = false
        private val tapMarkFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, 255, 255, 255)
        }
        private val tapMarkRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.argb(220, 255, 255, 255)
        }
        private val reflectPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        /**
         * 倒影层合成用的 Paint：过渡期间用它给整条镜像带乘一个 alpha，
         * 让倒影跟主图一起淡入淡出（之前倒影只在 `t >= 1f` 时补画，导致主图已到位、
         * 倒影却“闪一下”生硬跳出）。alpha = 255 时不传给 saveLayer，保持零额外开销。
         */
        private val reflectLayerPaint = Paint()

        /** 顶部 / 底部倒影各一份渐变遮罩缓存：DST_IN 常驻 Paint，Shader 只在几何变化时重建。 */
        private val reflectionBottomGradient = MirrorGradient()
        private val reflectionTopGradient = MirrorGradient()
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt()
            textAlign = Paint.Align.CENTER
        }

        // ================= 省电模式（暂停动画） =================

        private val powerManager = service.getSystemService(PowerManager::class.java)
        private var powerSaveActive = false
        private var powerReceiverRegistered = false

        private val powerSaveReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                    refreshPowerSaveState()
                }
            }
        }

        /** 省电开关打开且系统真的处于省电模式时：过渡动画与视差平滑全部降级为瞬间完成。 */
        private fun animationsSuspended(): Boolean = config.powerSave && powerSaveActive

        private fun registerPowerSaveReceiver() {
            if (powerReceiverRegistered) return
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            powerReceiverRegistered = try {
                service.registerReceiver(powerSaveReceiver, filter, null, mainHandler)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "register power save receiver failed", t)
                false
            }
            refreshPowerSaveState()
        }

        private fun unregisterPowerSaveReceiver() {
            if (!powerReceiverRegistered) return
            powerReceiverRegistered = false
            try {
                service.unregisterReceiver(powerSaveReceiver)
            } catch (t: Throwable) {
                Log.w(TAG, "unregister power save receiver failed", t)
            }
        }

        /** 主动查询 + 广播回调共用：状态切到省电时立即收敛正在跑的动画，把画面钉住。 */
        private fun refreshPowerSaveState() {
            val active = try {
                powerManager?.isPowerSaveMode == true
            } catch (_: Throwable) {
                false
            }
            if (active == powerSaveActive) return
            powerSaveActive = active
            if (animationsSuspended()) {
                if (animating) {
                    shownX = animTo
                    animating = false
                }
                if (inTransition) {
                    inTransition = false
                    transitionOldPic = null
                }
            }
            scheduleFrame()
        }

        // ================= 生命周期 =================

        /**
         * 内存压力回调：WallpaperService.Engine 本身没有 onTrimMemory，
         * 通过 `Context.registerComponentCallbacks` 挂到 Service 上，销毁时再摘掉。
         */
        private val memoryCallback = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            override fun onTrimMemory(level: Int) = handleTrimMemory(level)
        }

        /**
         * 系统内存吃紧时主动放弃解码缓存。
         *
         * 40 万张的索引表本身很大，若继续死守 LruCache，整进程会被 LMK 直接回收 →
         * 表现为「卡死后回到刚设壁纸时那张」；主动让出缓存能把这种情况推迟到很久之后。
         */
        private fun handleTrimMemory(level: Int) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
            failed.clear()
            cache.evictAll()
            lastDrawnPic = null
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            service.registerComponentCallbacks(memoryCallback)
            setTouchEventsEnabled(config.doubleTap)
            setOffsetNotificationsEnabled(true)
            prefs.registerOnSharedPreferenceChangeListener(this)
            registerPowerSaveReceiver()
            refreshDisplaySize()
            applySquareSurfaceFix()
            lastSwitchWall = prefs.getLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, 0L)
                .takeIf { it > 0L } ?: System.currentTimeMillis()
            autoSwitchFires = prefs.getInt(WallpaperPrefs.KEY_AUTO_FIRES, 0)
            rescan(lock = false, resetList = true)
            rescan(lock = true, resetList = true)
            armAutoTick()
        }

        override fun onDestroy() {
            engineAlive = false
            mainHandler.removeCallbacksAndMessages(AUTO_TICK_TOKEN)
            mainHandler.removeCallbacksAndMessages(IDLE_RESCAN_TOKEN)
            service.unregisterComponentCallbacks(memoryCallback)
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            unregisterPowerSaveReceiver()
            stopFrames()
            scanGen++
            lockScanGen++
            invalidateDecoded()
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceW = width
            surfaceH = height
            surfaceReady = true
            refreshDisplaySize()
            drawFrame(force = true)
            // Surface 重建（如 setFixedSize）后若仍可见，重新恢复自动切图调度
            if (visibleNow) {
                scheduleAutoSwitch()
                onBecameVisible()
            }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            drawFrame(force = true)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
            everHidden = true
            stopFrames()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            visibleNow = visible
            armAutoTick()
            if (visible) {
                animating = false
                shownX = rawX
                refreshDisplaySize()
                if (scan != null) scheduleIdleRescan()
                // 先画一帧保证回来立刻有画面，再按策略决定是否补切
                drawFrame(force = true)
                onBecameVisible()
                scheduleAutoSwitch()
            } else {
                everHidden = true
                stopFrames()
            }
        }

        /**
         * 通过 HOME 键/锁屏判断是否进入锁屏状态。
         * WallpaperService 在系统锁屏时会先 onVisibilityChanged(false) 再 onVisibilityChanged(true)，
         * 且锁屏期间 isPreview=false。用 keyguardManager 是最可靠的方式，但 WallpaperService
         * 拿不到 Activity context；改为在 onVisibilityChanged 时读系统服务。
         */
        private fun refreshLockState() {
            val km = service.getSystemService(android.app.KeyguardManager::class.java)
            isLockScreen = km?.isKeyguardLocked == true
        }

        /** 当前生效的缩放方式：锁屏配置了独立项就用锁屏的，否则沿用桌面（需求 2）。 */
        private fun currentScaleMode(): ScaleMode = config.scaleModeFor(isLockScreen)

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int,
        ) {
            rawX = xOffset
            rawY = yOffset
            xStep = xOffsetStep
            if (!visibleNow) {
                animating = false
                shownX = xOffset
                return
            }
            val pages = WallpaperGeometry.pageCount(xOffsetStep)
            val jumpInPages = abs(xOffset - shownX) * max(pages - 1, 1)
            when {
                // 省电模式下不做平滑插值，直接跳到目标位置（少画几十帧）
                systemScrolls || animationsSuspended() -> {
                    animating = false
                    shownX = xOffset
                }
                jumpInPages >= JUMP_THRESHOLD_PAGES && !animating -> {
                    animFrom = shownX
                    animTo = xOffset
                    animStart = SystemClock.uptimeMillis()
                    animating = true
                }
                animating -> animTo = xOffset
                else -> shownX = xOffset
            }
            scheduleFrame()
        }

        override fun onTouchEvent(event: MotionEvent) {
            if (!config.doubleTap) return
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    markTap(event.x, event.y, false)
                    touchDownTime = SystemClock.uptimeMillis()
                    touchDownX = event.x
                    touchDownY = event.y
                    touchMoved = false
                    // 以“按下”判定轻点：HyperOS 桌面走触摸通道时只保证把 ACTION_DOWN 派发给
                    // 动态壁纸，ACTION_UP / ACTION_MOVE 可能根本不来（真机实测：有白圈但永不切图）。
                    // 按“抬起”判定就永远凑不齐两拍，所以双击改为两次“按下”之间的间隔判定。
                    handleTap(touchTap, event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!touchMoved) {
                        val dx = event.x - touchDownX
                        val dy = event.y - touchDownY
                        if (dx * dx + dy * dy > touchSlopSq) {
                            touchMoved = true
                            // 手指在滑桌面：作废这一拍，避免“滑一下 + 点一下”被误判成双击
                            touchTap.time = 0L
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    touchMoved = true
                    touchTap.time = 0L
                }
                MotionEvent.ACTION_UP -> {
                    // 轻点已在 ACTION_DOWN 计入；抬起只负责清理“被拖动过”的那一拍
                    if (touchMoved) touchTap.time = 0L
                }
            }
        }

        override fun onCommand(
            action: String?,
            x: Int,
            y: Int,
            z: Int,
            extras: android.os.Bundle?,
            resultRequested: Boolean
        ): android.os.Bundle? {
            if (action == WallpaperManager.COMMAND_TAP) {
                // 部分桌面的 COMMAND_TAP 只带 x=0/y=0，落到屏幕中央以便肉眼确认
                val mx = if (x > 0) x.toFloat() else surfaceW / 2f
                val my = if (y > 0) y.toFloat() else surfaceH / 2f
                markTap(mx, my, true)
            }
            if (action == WallpaperManager.COMMAND_TAP && config.doubleTap) {
                handleTap(commandTap, x.toFloat(), y.toFloat())
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        /** 记录一次“收到了轻点”，用于在画面上闪一个指示圆环（诊断用）。 */
        private fun markTap(x: Float, y: Float, fromCommand: Boolean) {
            tapMarkUntil = SystemClock.uptimeMillis() + 1_200L
            tapMarkX = x
            tapMarkY = y
            tapMarkIsCommand = fromCommand
            scheduleFrame()
            mainHandler.postDelayed({ scheduleFrame() }, 1_300L)
        }

        private fun handleTap(state: TapState, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            val dx = x - state.x
            val dy = y - state.y
            val distSq = dx * dx + dy * dy
            val dt = now - state.time
            // 部分桌面会把一次轻点同时经 onTouchEvent 与 onCommand 派发两遍（间隔只有几毫秒）。
            // 这种“重复事件”不能覆盖掉上一拍的记录，否则双击永远凑不齐两拍。
            if (state.time > 0L && dt in 0L until DOUBLE_TAP_MIN_MS) return
            // 防止同一双击同时经由两条通道各触发一次切图（只拦已完成的双击，不再拦截记录）
            if (now - lastDoubleTapAt < DOUBLE_TAP_COOLDOWN_MS) return
            if (state.time > 0L && dt in DOUBLE_TAP_MIN_MS..DOUBLE_TAP_MAX_MS && distSq <= doubleTapSlopSq) {
                // 双击确认：切到下一张并重置自动切图倒计时
                lastDoubleTapAt = now
                touchTap.time = 0L
                commandTap.time = 0L
                // 切图冷却：短时间内连续双击只响应第一次，避免把一串解码任务堆到解码线程上
                // 造成“卡顿 + 画面退回第一张”。窗口大小见 [SWITCH_COOLDOWN_MS]。
                if (now - lastSwitchTriggerAt < SWITCH_COOLDOWN_MS) return
                lastSwitchTriggerAt = now
                // 每屏一图模式下只切“当前这一屏”，只需解码一张图（见 advanceCurrentPage）
                advanceImage(onlyCurrentPage = config.perScreen)
                drawFrame(force = true)
                scheduleAutoSwitch()
            } else {
                state.time = now
                state.x = x
                state.y = y
            }
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            val old = config
            config = WallpaperPrefs.load(prefs)
            when (key) {
                WallpaperPrefs.KEY_FOLDER_URI, WallpaperPrefs.KEY_FOLDER_PATH -> {
                    // 只有主图源路径真正变化才重新扫描主图源
                    if (old.folderUri != config.folderUri || old.folderPath != config.folderPath) {
                        resetShardState(clearIndex = true)
                        rescan(lock = false, resetList = true)
                    }
                }
                WallpaperPrefs.KEY_SHARD_PERIOD -> {
                    if (old.shardPeriodIndex != config.shardPeriodIndex) {
                        resetShardState(clearIndex = false)
                        rescan(lock = false, resetList = true)
                    }
                }
                WallpaperPrefs.KEY_ORDER -> {
                    // 排序方式变化才重新扫描
                    if (old.order != config.order) {
                        rescan(lock = false, resetList = true)
                        if (config.lockEnabled) rescan(lock = true, resetList = true)
                    }
                }
                WallpaperPrefs.KEY_RECURSIVE -> {
                    // 递归开关变化才重新扫描
                    if (old.recursive != config.recursive) {
                        rescan(lock = false, resetList = true)
                        if (config.lockEnabled) rescan(lock = true, resetList = true)
                    }
                }
                WallpaperPrefs.KEY_LOCK_FOLDER_URI, WallpaperPrefs.KEY_LOCK_FOLDER_PATH -> {
                    if (old.lockFolderUri != config.lockFolderUri || old.lockFolderPath != config.lockFolderPath) {
                        rescan(lock = true, resetList = true)
                    }
                }
                WallpaperPrefs.KEY_LOCK_ENABLED -> {
                    if (config.lockEnabled && !old.lockEnabled) rescan(lock = true, resetList = true)
                }
                WallpaperPrefs.KEY_SCALE_MODE, WallpaperPrefs.KEY_LOCK_SCALE_MODE,
                WallpaperPrefs.KEY_EXIF -> invalidateDecoded()
                WallpaperPrefs.KEY_BACKGROUND ->
                    if ((old.background == BackgroundMode.BLUR) != (config.background == BackgroundMode.BLUR)) {
                        invalidateDecoded()
                    }
                WallpaperPrefs.KEY_TRANSITION, WallpaperPrefs.KEY_TRANSITION_DURATION -> {
                    // 过渡模式/时长变化时若当前有未完成过渡则中断它
                    if (inTransition) {
                        inTransition = false
                        transitionOldPic = null
                    }
                }
                // 屏间过渡效果换了：随机序列重新开始，下一帧立刻按新效果重绘
                WallpaperPrefs.KEY_SCREEN_TRANSITION -> {
                    randomScreenTransitionIndex = -1
                    screenScrollInProgress = false
                    resolvedScreenTransition = config.screenTransition
                        .takeIf { it != ScreenTransition.RANDOM } ?: ScreenTransition.FOLLOW
                }
                WallpaperPrefs.KEY_REFLECTION, WallpaperPrefs.KEY_REFLECTION_HEIGHT,
                WallpaperPrefs.KEY_REFLECTION_ALPHA -> { /* 下一帧自动重绘 */ }
                WallpaperPrefs.KEY_SQUARE_FIX -> applySquareSurfaceFix()
                WallpaperPrefs.KEY_INTERVAL -> {
                    lastSwitchAt = SystemClock.elapsedRealtime()
                    scheduleAutoSwitch()
                }
                WallpaperPrefs.KEY_DOUBLE_TAP -> {
                    setTouchEventsEnabled(config.doubleTap)
                    touchTap.time = 0L
                    commandTap.time = 0L
                }
                // “省电模式下暂停动画”开关本身变化：立即按当前省电状态重算动画降级
                WallpaperPrefs.KEY_POWER_SAVE -> refreshPowerSaveState()
                null -> {
                    rescan(lock = false, resetList = true)
                    rescan(lock = true, resetList = true)
                    invalidateDecoded()
                }
            }
            scheduleFrame()
        }

        // ================= 自动切换 =================

        /**
         * 自动切换：只保留**一个**定时源。
         *
         * 旧实现是「postAtTime 一次性定时器 + 15 秒心跳」两套东西，而且都要求 `visibleNow == true`。
         * HyperOS 上 `onVisibilityChanged(true)` 并不可靠——双击走的是触摸 / `onCommand` 通道，
         * 完全不看这个标志，于是就会出现「双击能切、定时永远不切」。
         * 现在改成 5 秒一拍的节拍器，用**墙上时间**判断是否到点，只要求 surface 可用。
         */
        private fun armAutoTick() {
            mainHandler.removeCallbacksAndMessages(AUTO_TICK_TOKEN)
            if (!engineAlive) return
            mainHandler.postAtTime({
                if (!engineAlive) return@postAtTime
                tickAutoSwitch()
                armAutoTick()
            }, AUTO_TICK_TOKEN, SystemClock.uptimeMillis() + AUTO_TICK_MS)
        }

        /** 兼容旧调用点：排定时器 = 挂上节拍。 */
        private fun scheduleAutoSwitch() = armAutoTick()

        private fun tickAutoSwitch() {
            if (config.intervalMs <= 0L) return   // 「仅手动」
            if (!surfaceReady) return             // 屏幕熄灭 / 表面销毁：等下一拍
            // 不可见时不换图：离屏期间只让时间走，避免把切换"浪费"在用户看不到的时候
            if (!visibleNow) return
            val now = System.currentTimeMillis()
            val base = if (lastSwitchWall > 0L) lastSwitchWall else now
            if (now - base < config.intervalMs) return
            fireAutoSwitch()
        }

        /**
         * 回到桌面时的补切：
         * - 开关关闭（默认）：离屏期间不换图，回来时若已过一整个间隔就立刻补切一次；
         * - 开关打开：只要上次切换距今超过 [RETURN_MIN_INTERVAL_MS] 就换一张，
         *   制造「每次回桌面都有新图」的体感。
         * 两种情况都受 [RETURN_MIN_INTERVAL_MS] 节流，避免频繁切 App 造成密集换图。
         */
        private fun onBecameVisible() {
            if (config.intervalMs <= 0L) return
            if (!surfaceReady) return
            // 引擎新建后的第一次可见不是「回来」，而是恢复：画面本身就是用户离开前那张，
            // 此时补切只会让点亮瞬间莫名其妙换一张。顺手把计时起点对齐到此刻，
            // 否则 5 秒后的节拍器会拿着几个小时前的旧时间戳立刻补切。
            if (!everHidden) {
                rememberSwitchClock()
                return
            }
            val now = System.currentTimeMillis()
            // 多个引擎实例并存时各自的 lastSwitchWall 可能还是旧值，取持久值兜底，
            // 避免一个实例刚切完、另一个实例又补切一次。
            val persisted = prefs.getLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, 0L)
            val base = maxOf(lastSwitchWall, persisted).takeIf { it > 0L } ?: now
            val elapsed = now - base
            val gate = if (config.returnSwitch) RETURN_MIN_INTERVAL_MS else config.intervalMs
            if (elapsed < gate) return
            if (elapsed < RETURN_MIN_INTERVAL_MS) return
            fireAutoSwitch()
        }

        /** 到点切图：先落盘计时起点，再推进索引并强制画一帧。 */
        private fun fireAutoSwitch() {
            lastSwitchWall = System.currentTimeMillis()
            autoSwitchFires++
            prefs.edit()
                .putLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, lastSwitchWall)
                .putInt(WallpaperPrefs.KEY_AUTO_FIRES, autoSwitchFires)
                .apply()
            prefetchNext()
            // 每屏一图模式必须走「只换当前这一屏」的路径：pageOverrides 的优先级高于基准索引，
            // 只推进 currentIndex 的话，被 override 覆盖过的那一屏永远不会变（画面不动但计数在涨）。
            advanceImage(onlyCurrentPage = config.perScreen)
            drawFrame(force = true)
        }

        /** 记录一次切图时间：既作为自动切换的计时起点，也用于进程重建后恢复。 */
        private fun rememberSwitchClock() {
            lastSwitchWall = System.currentTimeMillis()
            prefs.edit()
                .putLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, lastSwitchWall)
                .apply()
        }

        private fun currentDisplayIndex(listSize: Int, baseIndex: Int, x: Float): Int {
            if (listSize <= 0) return 0
            return if (config.perScreen) {
                val pages = WallpaperGeometry.pageCount(xStep)
                var pos = x.coerceIn(0f, 1f) * (pages - 1)
                if (!config.followScroll) pos = pos.roundToInt().toFloat()
                val page = pos.roundToInt().coerceIn(0, pages - 1)
                val override = pageOverrides[page]
                if (override != null && override in 0 until listSize) return override
                ((baseIndex + page) % listSize + listSize) % listSize
            } else {
                baseIndex.coerceIn(0, listSize - 1)
            }
        }

        private fun advanceImage(onlyCurrentPage: Boolean = false) {
            refreshLockState()
            val usingLock = isLockScreen && config.lockEnabled && lockImages.isNotEmpty()
            val list = if (usingLock) lockImages else images
            // 总是更新 lastSwitchAt，防止空列表时 scheduleAutoSwitch 以 delay=0 无限触发
            lastSwitchAt = SystemClock.elapsedRealtime()
            if (list.isEmpty()) return
            val x = if (systemScrolls) rawX else shownX
            // 先捕获当前已解码的旧图，再推进索引
            val committedBase = if (usingLock) lockIndex else currentIndex
            val oldDisplayIdx = currentDisplayIndex(list.size, committedBase, x)
            val oldPic = pictureAt(oldDisplayIdx, list) ?: lastDrawnPic

            // 每屏一图模式：双击只替换“当前这一屏”的图，其它页一张都不动，
            // 因此只需要解码 1 张，冷却时间不必再去覆盖整批预取。
            if (onlyCurrentPage && config.perScreen && list.size > 1) {
                advanceCurrentPage(list, x)
                return
            }

            // 上一个待提交目标是否还有效（列表没变、key 对得上、也没进失败退避）
            val pendingValid = pendingSwitchBase in list.indices &&
                pendingSwitchKey != null &&
                list[pendingSwitchBase].key == pendingSwitchKey &&
                failed[pendingSwitchKey!!] == null &&
                SystemClock.elapsedRealtime() - pendingSince < PENDING_TIMEOUT_MS
            if (!pendingValid) {
                pendingSwitchBase = -1
                pendingSwitchKey = null
            }

            // 前进基准：有 pending 时从 pending 继续往前数，这样连点 3 次就是“前进 3 张”，
            // 而不是每次都从同一张重算（原来会出现连点却始终切不到新图的问题）。
            val cursor = if (pendingValid) pendingSwitchBase else committedBase
            var wanted = if (pendingValid) {
                val cursorDisplay = currentDisplayIndex(list.size, cursor, x)
                nextBaseIndex(list, cursor, cursorDisplay)
            } else {
                // 优先采用预取阶段算好并已解码的那一张（保证“已解好的图”和“实际切换到的图”一致）
                takePrefetched(list, committedBase) ?: nextBaseIndex(list, cursor, oldDisplayIdx)
            }
            // 分区索引 + 随机：用洗牌袋取下一张，一整轮内保证不重样（比随机下去撞更稳）
            if (shardMode && !usingLock && config.order == SortOrder.RANDOM && list.size > 1) {
                val bagged = takeShardBag()
                if (bagged >= 0 && bagged != committedBase) wanted = bagged
            }
            // 兜底：算出来的目标和当前已提交的图是同一张时强行前进一张，否则会出现
            // “双击一下没反应、再点一下才切”的观感（预取队列里正好装着当前这张的时序导致）。
            val targetBase = if (!pendingValid && list.size > 1 && wanted == committedBase) {
                nextBaseIndex(list, committedBase, oldDisplayIdx)
            } else {
                wanted
            }

            // 已解码 → 立即提交；否则只记下目标、保持当前画面并预解码，等解码完成再提交。
            // 这是“不再黑屏、也不再退回第一张”的关键：可见索引在目标图就绪前完全不动。
            if (cache.get(list[targetBase].key) == null) {
                pendingSwitchBase = targetBase
                pendingSwitchKey = list[targetBase].key
                pendingSince = SystemClock.elapsedRealtime()
                pictureAt(currentDisplayIndex(list.size, targetBase, x), list)
                scheduleFrame()
                return
            }
            commitSwitch(usingLock, targetBase, oldPic)
        }

        /** 提交一次切图：推进索引、开过渡并重绘。 */
        private fun commitSwitch(usingLock: Boolean, targetBase: Int, oldPic: DecodedPicture?) {
            if (usingLock) lockIndex = targetBase else currentIndex = targetBase
            pendingSwitchBase = -1
            pendingSwitchKey = null
            rememberPosition(usingLock, targetBase)
            // 分区模式下同步刷新「本区进度」，设置页状态卡据此显示 321/17,482
            if (shardMode && !usingLock) publishShardStats(position = targetBase)
            if (!usingLock) rememberSwitchClock()
            beginTransition(oldPic)
        }

        /**
         * 记录当前显示的那张，供进程被回收后恢复。
         *
         * 只记桌面图源（锁屏图源与桌面共用一份位置没有意义）；`apply()` 异步落盘，不阻塞绘制。
         */
        private fun rememberPosition(usingLock: Boolean, index: Int) {
            if (usingLock) return
            val key = images.getOrNull(index)?.key ?: return
            prefs.edit()
                .putString(WallpaperPrefs.KEY_LAST_SHOWN_KEY, key)
                .putInt(WallpaperPrefs.KEY_LAST_SHOWN_INDEX, index)
                .apply()
        }

        /**
         * 待提交目标解码完成：真正执行这次切图。
         *
         * 从 `requestDecode` 的解码完成回调里调用，此时目标图已在 LruCache 中，
         * `beginTransition` 能立刻拿到新图，过渡从第一帧就是完整的。
         */
        private fun resolvePendingSwitch() {
            val key = pendingSwitchKey ?: return
            val usingLock = isLockScreen && config.lockEnabled && lockImages.isNotEmpty()
            val list = if (usingLock) lockImages else images
            val base = list.indexOfFirst { it.key == key }
            if (base < 0) {
                pendingSwitchBase = -1
                pendingSwitchKey = null
                return
            }
            val oldPic = lastDrawnPic
            commitSwitch(usingLock, base, oldPic)
            drawFrame(force = true)
        }

        /**
         * 定时重扫间隔：固定 24 小时。
         *
         * 不按图库张数调档——张数本身要靠扫描才知道，拿某一刻的数字当标准只会自我循环；
         * 真正要保证的是「别在切图/过渡的当口扫」，见 [canRescanIdle]。
         */
        private fun rescanIntervalMs(): Long = RESCAN_INTERVAL_MS

        /**
         * 现在是否适合重扫（只在空闲时做）。
         *
         * - 不能正在过渡、桌面滑动动画、或等待解码提交；
         * - 距上次切图至少 [RESCAN_IDLE_GRACE_MS]，避免刚换完图立刻抢 IO；
         * - 不能在扫描中，且壁纸必须可见（息屏时扫没有意义，还会拖慢唤醒）。
         */
        private fun canRescanIdle(): Boolean =
            visibleNow && !isScanningMain && !inTransition && !animating &&
                pendingSwitchKey == null &&
                (lastSwitchAt == 0L ||
                    SystemClock.elapsedRealtime() - lastSwitchAt >= RESCAN_IDLE_GRACE_MS)

        /**
         * 到期就挑一个空闲时机再扫，而不是一到点就抢线程。
         *
         * 到期但当前正忙（过渡中 / 刚切完图）时，[RESCAN_IDLE_RETRY_MS] 后再试，直到扫成功。
         */
        private fun scheduleIdleRescan() {
            mainHandler.removeCallbacksAndMessages(IDLE_RESCAN_TOKEN)
            if (!visibleNow) return
            if (SystemClock.elapsedRealtime() - lastScanAt <= rescanIntervalMs()) return
            mainHandler.postAtTime({
                if (!visibleNow) return@postAtTime
                if (canRescanIdle()) {
                    // 后台静默刷新：不清空当前列表、不重置当前索引
                    rescan(lock = false, resetList = false)
                    if (config.lockEnabled && !isScanningLock) {
                        rescan(lock = true, resetList = false)
                    }
                } else {
                    scheduleIdleRescan()
                }
            }, IDLE_RESCAN_TOKEN, SystemClock.uptimeMillis() + RESCAN_IDLE_RETRY_MS)
        }

        /** 取出预取的下一张；列表已变（重扫/切换图源）时丢弃。 */
        private fun takePrefetched(list: List<ImageRef>, currentBase: Int): Int? {
            while (prefetchItems.isNotEmpty()) {
                val item = prefetchItems.removeFirst()
                if (item.base !in list.indices) continue
                // 图库被重扫/替换后 key 会对不上，这一项直接丢弃
                if (list[item.base].key != item.key) continue
                // 队列可能是在上次提交前算好的：等于当前这张就跳过，避免“切到同一张”空转
                if (item.base == currentBase) continue
                return item.base
            }
            return null
        }

        /**
         * 计算下一个基准索引。
         *
         * - 顺序 / 时间排序：环形前进一张；
         * - 随机：全表随机，但必须同时避开「当前基准索引」「当前屏幕上真正显示的那张」以及
         *   最近 [RANDOM_HISTORY] 张。原实现只避开 base、且用的是 `do/while` 无界重试，
         *   在 perScreen（基准索引 ≠ 显示索引）或小图库时容易连续抽中同一张，看起来就是“卡住不动”；
         * - 有界重试 [MAX_RANDOM_ATTEMPTS] 次后按环形顺序兜底，**保证 size > 1 时一定换一张**。
         */
        private fun nextBaseIndex(list: List<ImageRef>, baseIndex: Int, displayIndex: Int): Int {
            val n = list.size
            if (n <= 1) return 0
            if (config.order != SortOrder.RANDOM) return (baseIndex + 1) % n
            val currentKey = list.getOrNull(displayIndex)?.key
            var candidate = baseIndex
            for (attempt in 0 until MAX_RANDOM_ATTEMPTS) {
                candidate = random.nextInt(n)
                val key = list[candidate].key
                if (candidate != baseIndex && key != currentKey && key !in recentRandomKeys) {
                    rememberRandom(key)
                    return candidate
                }
            }
            // 兜底：从当前显示位置往后找第一张不在最近历史里的
            for (step in 1..n) {
                val idx = (displayIndex + step) % n
                val key = list[idx].key
                if (idx != baseIndex && key != currentKey && key !in recentRandomKeys) {
                    rememberRandom(key)
                    return idx
                }
            }
            rememberRandom(list[candidate].key)
            return candidate
        }

        private fun rememberRandom(key: String) {
            if (recentRandomKeys.size >= RANDOM_HISTORY) recentRandomKeys.removeFirst()
            recentRandomKeys.addLast(key)
        }

        /**
         * 提前算好并预解码“下一张”。
         *
         * 在每次安排定时切图之后调用：等真正切图时图已经解好，`beginTransition` 能立刻拿到
         * 新图，不会出现“旧图停住 → 黑一下 → 才换”的观感。
         */
        private fun prefetchNext() {
            val usingLock = isLockScreen && config.lockEnabled && lockImages.isNotEmpty()
            val list = if (usingLock) lockImages else images
            if (list.size <= 1) {
                prefetchItems.clear()
                return
            }
            // 有待提交目标时从它继续往前排，否则从当前这张往后排
            val startBase = if (pendingSwitchBase in list.indices) {
                pendingSwitchBase
            } else if (usingLock) {
                lockIndex
            } else {
                currentIndex
            }
            refillPrefetch(list, startBase)
        }

        /**
         * 把预取队列补满到 [PREFETCH_AHEAD] 张。
         *
         * 每张都会触发一次解码（走 [pictureAt]，命中缓存则不重复解码）；队列里已经排过的索引不再重复排队，
         * 因此连续双击时后面几张大概率已经在缓存里，切图是“立刻落图”而不是“先黑一下再出来”。
         */
        private fun refillPrefetch(list: List<ImageRef>, startBase: Int) {
            while (prefetchItems.size > PREFETCH_AHEAD) prefetchItems.removeLast()
            val x = if (systemScrolls) rawX else shownX
            var cursor = prefetchItems.lastOrNull()?.base ?: startBase
            var guard = 0
            while (prefetchItems.size < PREFETCH_AHEAD && guard++ < PREFETCH_AHEAD * 4) {
                val display = currentDisplayIndex(list.size, cursor, x)
                val next = nextBaseIndex(list, cursor, display)
                if (next == startBase || prefetchItems.any { it.base == next }) break
                prefetchItems.addLast(PrefetchItem(next, list[next].key))
                // 按显示索引预解码（perScreen 下基准索引与显示索引不同）
                pictureAt(currentDisplayIndex(list.size, next, x), list)
                cursor = next
            }
        }

        /**
         * 启动切图过渡。旧图引用保存在 [transitionOldPic]（强引用，确保 LruCache 淘汰后过渡期间仍可绘制）；
         * 过渡结束（或不可见/无过渡）时置 null，位图交还 LruCache 统一管理。
         */
        private fun beginTransition(oldPic: DecodedPicture?) {
            // 上一个过渡未结束就再次切换：立即结束旧过渡
            if (inTransition) {
                transitionOldPic = null
                inTransition = false
            }
            val mode = config.transitionMode
            // 省电模式下的“暂停动画”：过渡直接退化为瞬间切换，不进入渐变帧循环
            if (mode == TransitionMode.NONE || oldPic == null || !visibleNow || animationsSuspended()) return
            resolvedTransitionMode = if (mode == TransitionMode.RANDOM) {
                val pool = listOf(
                    TransitionMode.FADE, TransitionMode.SLIDE,
                    TransitionMode.ZOOM, TransitionMode.FLIP,
                )
                pool[transitionRandom.nextInt(pool.size)]
            } else {
                mode
            }
            transitionOldPic = oldPic
            transitionStart = SystemClock.uptimeMillis()
            transitionProgress = 0f
            inTransition = true
            scheduleFrame()
        }

        /** 由 render/onFrame 调用：推进过渡进度；结束时释放旧图引用。 */
        private fun updateTransitionProgress() {
            if (!inTransition) return
            val dur = config.transitionDurationMs
            transitionProgress = if (dur <= 0L) 1f else {
                ((SystemClock.uptimeMillis() - transitionStart).toFloat() / dur).coerceIn(0f, 1f)
            }
            if (transitionProgress >= 1f) {
                inTransition = false
                transitionOldPic = null
                bitmapPaintAlpha.alpha = 255
            }
        }

        // ================= 帧调度 =================

        private fun scheduleFrame() {
            if (frameScheduled || !surfaceReady) return
            frameScheduled = true
            choreographer.postFrameCallback(frameCallback)
        }

        private fun stopFrames() {
            if (frameScheduled) choreographer.removeFrameCallback(frameCallback)
            frameScheduled = false
            mainHandler.removeCallbacksAndMessages(AUTO_SWITCH_TOKEN)
            if (animating) {
                animating = false
                shownX = animTo
            }
        }

        private fun onFrame() {
            frameScheduled = false
            // 分区到点：切到下一个分区（放到帧回调里做，既不需要额外 Alarm，也不阻塞绘制）
            maybeRotateShard()
            // 省电模式：正在跑的滑动动画直接收敛到终点，不再逐帧插值
            if (animating && animationsSuspended()) {
                shownX = animTo
                animating = false
            }
            if (animating) {
                val t = (SystemClock.uptimeMillis() - animStart).toFloat() / JUMP_ANIM_MS
                if (t >= 1f) {
                    shownX = animTo
                    animating = false
                } else {
                    val eased = 1f - (1f - t) * (1f - t) * (1f - t)
                    shownX = animFrom + (animTo - animFrom) * eased
                    scheduleFrame()
                }
            }
            drawFrame(force = false)
        }

        // ================= 绘制 =================

        private fun drawFrame(force: Boolean) {
            if (!surfaceReady || surfaceW <= 0 || surfaceH <= 0) return
            if (!visibleNow && !force) return
            val holder = surfaceHolder
            val canvas = lockCanvas(holder) ?: return
            try {
                render(canvas)
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "unlockCanvasAndPost failed", e)
                }
            }
        }

        private fun lockCanvas(holder: SurfaceHolder): Canvas? {
            if (useHardwareCanvas) {
                try {
                    return holder.lockHardwareCanvas()
                } catch (_: UnsupportedOperationException) {
                    useHardwareCanvas = false
                } catch (_: IllegalStateException) {
                    return null
                } catch (_: IllegalArgumentException) {
                    return null
                }
            }
            return try {
                holder.lockCanvas()
            } catch (_: Exception) {
                null
            }
        }

        private fun render(canvas: Canvas) {
            refreshLockState()
            updateTransitionProgress()
            systemScrolls = WallpaperGeometry.visibleViewport(
                surfaceW, surfaceH, displaySize.x, displaySize.y, rawX, rawY, viewport,
            )
            ensureDecodeViewport(viewport.width().roundToInt(), viewport.height().roundToInt())

            canvas.drawColor(if (config.background == BackgroundMode.WHITE) Color.WHITE else Color.BLACK)

            // 选择图源：锁屏独立图源开启且有图时使用锁屏列表，否则回退主图源
            val useList = if (isLockScreen && config.lockEnabled && lockImages.isNotEmpty()) {
                lockImages
            } else {
                images
            }
            val activeIndex = if (isLockScreen && config.lockEnabled && lockImages.isNotEmpty()) {
                lockIndex
            } else {
                currentIndex
            }
            val activeResult = if (isLockScreen && config.lockEnabled) {
                lockScan ?: scan
            } else {
                scan
            }

            // 流式扫描期间 scan==null 但 images 可能已有首批，仍需继续绘制
            val isScanning = if (isLockScreen && config.lockEnabled) isScanningLock else isScanningMain
            if (useList.isEmpty()) {
                when {
                    isScanning -> drawMessage(canvas, service.getString(R.string.wallpaper_hint_scanning))
                    activeResult == null -> return   // 尚未开始任何扫描
                    else -> drawMessage(canvas, messageFor(activeResult))
                }
                return
            }
            val x = if (systemScrolls) rawX else shownX
            if (inTransition) {
                val displayIndex = currentDisplayIndex(useList.size, activeIndex, x)
                drawTransitionFrame(canvas, x, useList, displayIndex)
                scheduleFrame()   // 过渡期间每帧驱动动画
            } else {
                if (config.perScreen) {
                    drawPerScreen(canvas, x, useList, activeIndex)
                } else {
                    drawPanorama(canvas, x, useList, activeIndex)
                }
            }
            drawTapMark(canvas)
        }

        private fun drawTapMark(canvas: Canvas) {
            val left = tapMarkUntil - SystemClock.uptimeMillis()
            if (left <= 0L) return
            // 半径随剩余时间收缩，肉眼能看出“刚点过”
            val progress = (left / 1_200f).coerceIn(0f, 1f)
            val radius = 34f + 26f * progress
            if (tapMarkIsCommand) {
                tapMarkRingPaint.color = Color.argb((210 * progress).toInt(), 255, 176, 64)
                tapMarkFillPaint.color = Color.argb((60 * progress).toInt(), 255, 176, 64)
            } else {
                tapMarkRingPaint.color = Color.argb((210 * progress).toInt(), 255, 255, 255)
                tapMarkFillPaint.color = Color.argb((60 * progress).toInt(), 255, 255, 255)
            }
            canvas.drawCircle(tapMarkX, tapMarkY, radius, tapMarkFillPaint)
            canvas.drawCircle(tapMarkX, tapMarkY, radius, tapMarkRingPaint)
            // 还在显示期内就安排下一帧，让圆环平滑消退
            scheduleFrame()
        }

        private fun drawPanorama(canvas: Canvas, x: Float, list: List<ImageRef>, index: Int) {
            val idx = index.coerceIn(0, list.lastIndex)
            val decoded = pictureAt(idx, list)
            if (decoded != null) {
                lastDrawnPic = decoded
            }
            val pic = decoded ?: lastDrawnPic ?: return
            val pan = if (config.followScroll) x else 0.5f
            drawPicture(canvas, pic, viewport, viewport, pan)
            drawReflection(canvas, pic, viewport, viewport, pan)
        }

        /**
         * 每屏一张图（perScreen）的绘制：先按桌面偏移确定“这一屏自己的位置”，再套一层屏间过渡。
         *
         * 过渡参数对齐原版 MultiPictureLiveWallpaper 的 `getTransitionEffect()`：原版在 GL 单位里
         * 以屏幕中心为原点、屏宽 = 2*wratio、屏高 = 2，换算到像素后正好是
         * 「一个屏宽 = viewport.width()，一个屏高 = viewport.height()」，于是：
         *   - `translate(dx * 2 * wratio)` → `dx * vw`（1:1 跟手，即原版 slide）；
         *   - `translate(dx * wratio)`     → `dx * vw / 2`（半速视差，即原版 zoom_inout）；
         *   - `scale(fact)`                → 以屏中心为基准缩放。
         * 位置换算与缩放都在 [prepareScreenEffect] 里完成，这里只做绘制。
         */
        /** 第 [page] 屏实际显示的图片下标：[pageOverrides] 优先，否则按基准索引顺延。 */
        private fun pageImageIndex(list: List<ImageRef>, baseIndex: Int, page: Int): Int {
            val n = list.size
            if (n <= 0) return 0
            val override = pageOverrides[page]
            if (override != null && override in list.indices) return override
            return ((baseIndex + page) % n + n) % n
        }

        /** 单屏模式下的“下一张”：顺序模式顺延，随机模式避开当前这张与最近历史。 */
        private fun nextPageIndex(list: List<ImageRef>, current: Int): Int {
            val n = list.size
            if (n <= 1) return current
            if (config.order != SortOrder.RANDOM) return (current + 1) % n
            var candidate = current
            for (attempt in 0 until MAX_RANDOM_ATTEMPTS) {
                candidate = random.nextInt(n)
                val key = list[candidate].key
                if (candidate != current && key !in recentRandomKeys) {
                    rememberRandom(key)
                    return candidate
                }
            }
            for (step in 1..n) {
                val idx = (current + step) % n
                val key = list[idx].key
                if (idx != current && key !in recentRandomKeys) {
                    rememberRandom(key)
                    return idx
                }
            }
            return if (candidate == current) (current + 1) % n else candidate
        }

        /**
         * 每屏一图模式下的单屏切图：只替换手指所在这一屏的图。
         *
         * 目标图已解码就直接换；没解码好则记下待提交目标、只解码这一张，画面保持原样。
         */
        private fun advanceCurrentPage(list: List<ImageRef>, x: Float) {
            val n = list.size
            if (n <= 1) return
            val pages = WallpaperGeometry.pageCount(xStep)
            var pos = x.coerceIn(0f, 1f) * (pages - 1)
            if (!config.followScroll) pos = pos.roundToInt().toFloat()
            val page = pos.roundToInt().coerceIn(0, pages - 1)
            val current = pageImageIndex(list, currentIndex, page)
            val target = nextPageIndex(list, current)
            if (target == current) return
            val ref = list[target]
            if (cache.get(ref.key) != null) {
                pageOverrides[page] = target
                clearPendingPage()
                rememberPosition(false, target)
                rememberSwitchClock()
                drawFrame(force = true)
            } else {
                pendingPage = page
                pendingPageIndex = target
                pendingPageKey = ref.key
                pictureAt(target, list)
                scheduleFrame()
            }
            scheduleAutoSwitch()
        }

        private fun clearPendingPage() {
            pendingPage = -1
            pendingPageIndex = -1
            pendingPageKey = null
        }

        /** 单屏切图的目标解码完成：落到覆盖表并立即重绘。 */
        private fun resolvePendingPage() {
            val key = pendingPageKey ?: return
            val page = pendingPage
            val index = pendingPageIndex
            val usingLock = isLockScreen && config.lockEnabled && lockImages.isNotEmpty()
            val list = if (usingLock) lockImages else images
            val pages = WallpaperGeometry.pageCount(xStep)
            if (list.none { it.key == key } || page !in 0 until pages || index !in list.indices) {
                clearPendingPage()
                return
            }
            pageOverrides[page] = index
            clearPendingPage()
            drawFrame(force = true)
        }

        private fun drawPerScreen(canvas: Canvas, x: Float, list: List<ImageRef>, baseIndex: Int) {
            val pages = WallpaperGeometry.pageCount(xStep)
            val n = list.size
            var pos = x.coerceIn(0f, 1f) * (pages - 1)
            if (!config.followScroll) pos = pos.roundToInt().toFloat()
            val vw = viewport.width()
            val vh = viewport.height()
            if (vw <= 0f || vh <= 0f) return
            val transition = resolveScreenTransition(pos, vw)
            val current = pos.roundToInt().coerceIn(0, pages - 1)
            val first = floor(pos).toInt().coerceIn(0, pages - 1)
            val last = min(first + 1, pages - 1)
            for (i in first..last) {
                // 不可见的屏（交叉淡入的远端、缩放归零等）直接跳过，省一次绘制
                if (!prepareScreenEffect(transition, i - pos, 0f, vw, vh)) continue
                val idx = pageImageIndex(list, baseIndex, i)
                val decoded = pictureAt(idx, list)
                if (i == current) {
                    // 当前这一屏的新图还没解码好时沿用上一帧，避免滑动途中整屏闪黑
                    val pic = decoded ?: lastDrawnPic ?: continue
                    lastDrawnPic = pic
                    drawScreenPage(canvas, pic)
                } else if (decoded != null) {
                    drawScreenPage(canvas, decoded)
                }
            }
            // 预取相邻页，避免真正滑过去时才开始解码
            for (i in (first - 1)..(last + 1)) {
                if (i in 0 until pages) {
                    val idx = pageImageIndex(list, baseIndex, i)
                    pictureAt(idx, list)
                }
            }
        }

        /**
         * 决定本次翻页使用哪种屏间过渡。
         *
         * - 固定效果：直接用配置值；
         * - 随机（对齐原版 random）：只在「开始一次新翻页」时换效果——原版用 `is_in_transition`
         *   的上升沿 + `TRANSITION_RANDOM_TIMEOUT` 判定，否则一次滑动途中效果会中途跳变；
         * - 省电模式（开关打开且系统处于省电）或关闭了跟随滚动：退化成跟手滑动，不做额外合成。
         */
        private fun resolveScreenTransition(pos: Float, vw: Float): ScreenTransition {
            if (animationsSuspended() || !config.followScroll) {
                screenScrollInProgress = false
                return ScreenTransition.FOLLOW
            }
            val configured = config.screenTransition
            if (configured != ScreenTransition.RANDOM) {
                screenScrollInProgress = false
                return configured
            }
            // 离开整数屏位超过 1px 即视为“正在两屏之间滑动”
            val scrolling = abs(pos - pos.roundToInt()) * vw >= 1f
            if (scrolling && !screenScrollInProgress) {
                if (randomScreenTransitionIndex + 1 >= randomScreenTransitions.size) {
                    randomScreenTransitions.shuffle(random)
                    randomScreenTransitionIndex = -1
                }
                randomScreenTransitionIndex++
                resolvedScreenTransition = randomScreenTransitions[randomScreenTransitionIndex]
            }
            screenScrollInProgress = scrolling
            return resolvedScreenTransition
        }

        /**
         * 计算一屏在当前偏移下的过渡参数，写进 [screenTranslateX] 等字段（不分配对象）。
         *
         * @param dx 这一屏相对“当前位置”的屏数：正数表示在右侧，0 = 正好在眼前。
         * @param dy 纵向屏数（本项目只有一排桌面，恒为 0，保留以获得与原版一致的公式）。
         * @return false 表示这一屏完全不可见，调用方直接跳过。
         */
        private fun prepareScreenEffect(
            kind: ScreenTransition,
            dx: Float,
            dy: Float,
            vw: Float,
            vh: Float,
        ): Boolean {
            screenTranslateX = 0f
            screenTranslateY = 0f
            screenScale = 1f
            screenAlpha = 1f
            screenHasClip = false
            val ax = abs(dx)
            val ay = abs(dy)
            // 屏位差 ≥ 1 屏时这一屏完全在视口之外（跟手平移出去 / 卡片移出去 / 淡到 0），先统一剔除
            if (ax >= 1f || ay >= 1f) return false
            when (kind) {
                // 原版 slide：translate(dx * 2 * wratio, -dy * 2) → 像素 (dx * vw, -dy * vh)
                ScreenTransition.FOLLOW -> {
                    screenTranslateX = dx * vw
                    screenTranslateY = -dy * vh
                }
                // 原版 crossfade：alpha *= (1 - |dx|) * (1 - |dy|)，位置不动
                ScreenTransition.CROSSFADE -> {
                    if (ax >= 1f || ay >= 1f) return false
                    screenAlpha = (1f - ax) * (1f - ay)
                }
                // 原版 fade_inout：alpha *= 1 - max(|dx|,|dy|) * 2，位置不动
                ScreenTransition.FADE_INOUT -> {
                    if (ax >= 0.5f || ay >= 0.5f) return false
                    screenAlpha = 1f - max(ax, ay) * 2f
                }
                // 原版 zoom_inout：半速平移 + fact = 1 - max(|dx|,|dy|) 缩放
                ScreenTransition.ZOOM_INOUT -> {
                    val fact = 1f - max(ax, ay)
                    if (fact <= 0f) return false
                    screenTranslateX = dx * vw * 0.5f
                    screenTranslateY = -dy * vh * 0.5f
                    screenScale = fact
                }
                // 原版 zoom_slide：跟手平移 + fact = 1 - (1 - min(1, max*1.25))^2 缩放 + 尾部淡出
                ScreenTransition.ZOOM_SLIDE -> {
                    val dxy = ax + ay
                    val dr = abs(dx - dx.roundToInt()) + abs(dy - dy.roundToInt())
                    val raw = 1f - min(1f, max(ax, ay) * 1.25f)
                    screenTranslateX = dx * vw
                    screenTranslateY = -dy * vh
                    screenScale = 1f - raw * raw
                    screenAlpha = if (dxy < 0.5f) 1f else min(1f, dr * 8f)
                }
                // 原版 wipe：位置不动，只按 dx/dy 露出一条向屏中心收放的矩形
                ScreenTransition.WIPE -> {
                    if (ax >= 1f || ay >= 1f) return false
                    screenClipRect.set(
                        viewport.left + max(dx, 0f) * vw,
                        viewport.top + min(dy, 0f) * vh,
                        viewport.left + (min(dx, 0f) + 1f) * vw,
                        viewport.top + (1f + min(dy, 0f)) * vh,
                    )
                    screenHasClip = true
                }
                // 原版 card：只让右侧/下方那一屏跟着走，旧的一屏留在原位
                ScreenTransition.CARD -> {
                    if (dx <= -1f || dy <= -1f) return false
                    screenTranslateX = max(dx, 0f) * vw
                    screenTranslateY = -max(dy, 0f) * vh
                }
                // 已在上一步解析成具体效果，不会走到这里；保守按跟手处理
                ScreenTransition.RANDOM -> {
                    screenTranslateX = dx * vw
                    screenTranslateY = -dy * vh
                }
            }
            return screenAlpha > 0.002f
        }

        /**
         * 按 [prepareScreenEffect] 算好的参数画一屏：位移 → 缩放 → 裁剪 → 整层透明度。
         *
         * 图片与倒影在**同一个变换空间**里绘制，倒影才会跟着这一屏一起平移/缩放；
         * 透明度只在真正需要（淡入淡出类效果）时才开离屏层，跟手滑动时零额外开销。
         */
        private fun drawScreenPage(canvas: Canvas, pic: DecodedPicture) {
            val save = if (screenAlpha < 0.999f) {
                canvas.saveLayerAlpha(
                    viewport.left,
                    viewport.top,
                    viewport.right,
                    viewport.bottom,
                    (screenAlpha.coerceIn(0f, 1f) * 255f).roundToInt(),
                )
            } else {
                canvas.save()
            }
            if (screenTranslateX != 0f || screenTranslateY != 0f) {
                canvas.translate(screenTranslateX, screenTranslateY)
            }
            if (screenScale != 1f) {
                canvas.scale(screenScale, screenScale, viewport.centerX(), viewport.centerY())
            }
            if (screenHasClip) {
                canvas.clipRect(screenClipRect)
            }
            drawPicture(canvas, pic, viewport, viewport, 0.5f)
            drawReflection(canvas, pic, viewport, viewport, 0.5f)
            canvas.restoreToCount(save)
        }

        /**
         * 过渡帧绘制。[transitionOldPic] 是旧图（强引用），当前 index 对应新图。
         * 支持 FADE / SLIDE / ZOOM / FLIP（简化为缩放交叉淡入淡出）四种效果。
         */
        private fun drawTransitionFrame(canvas: Canvas, x: Float, list: List<ImageRef>, index: Int) {
            val idx = index.coerceIn(0, list.lastIndex)
            // 旧图：过渡开始时抓到的强引用；万一没有（例如刚好清过缓存），退回上一帧画过的图，
            // 保证任何情况下都有东西可画，不会出现“整屏黑掉等解码”。
            val oldPic = transitionOldPic ?: lastDrawnPic
            val newPic = pictureAt(idx, list)
            val pan = if (config.followScroll) x else 0.5f
            // 新图还没解码出来（正在解码 / 解码失败退避中）：保持旧图并推迟过渡起点。
            // 以前这里还额外要求「不在失败名单里」，导致解码失败时旧图淡出后什么都不画，
            // 画面直接黑掉 —— 这正是“卡顿后黑屏”的直接来源，现在一律兜底。
            if (newPic == null) {
                transitionStart = SystemClock.uptimeMillis()
                transitionProgress = 0f
                if (oldPic != null) {
                    drawPicture(canvas, oldPic, viewport, viewport, pan)
                    drawReflection(canvas, oldPic, viewport, viewport, pan)
                }
                return
            }
            // 目标跟旧图是同一张（例如列表只有一张、或随机兜底回到同一张）：
            // 直接结束过渡，避免“淡出又淡入同一张”的闪烁与无意义的整帧重绘。
            // 缓存返回的是同一个 DecodedPicture 实例，因此用位图对象引用比较即可。
            if (oldPic != null && oldPic.bitmap === newPic.bitmap) {
                inTransition = false
                transitionOldPic = null
                transitionProgress = 1f
                lastDrawnPic = newPic
                drawPicture(canvas, newPic, viewport, viewport, pan)
                drawReflection(canvas, newPic, viewport, viewport, pan)
                return
            }
            lastDrawnPic = newPic
            val p = transitionProgress  // 0..1，三次缓出
            val t = p * p * (3f - 2f * p)   // smoothstep

            when (resolvedTransitionMode) {
                TransitionMode.FADE -> {
                    // 旧图淡出，新图淡入；倒影跟随各自的透明度一起淡，避免“主图到位后倒影才跳出”
                    if (oldPic != null) {
                        bitmapPaintAlpha.alpha = ((1f - t) * 255f).toInt().coerceIn(0, 255)
                        drawPictureWithPaint(canvas, oldPic, viewport, viewport, pan, bitmapPaintAlpha)
                        drawReflection(canvas, oldPic, viewport, viewport, pan, 1f - t)
                    }
                    bitmapPaintAlpha.alpha = (t * 255f).toInt().coerceIn(0, 255)
                    drawPictureWithPaint(canvas, newPic, viewport, viewport, pan, bitmapPaintAlpha)
                    drawReflection(canvas, newPic, viewport, viewport, pan, t)
                }
                TransitionMode.SLIDE -> {
                    // 旧图向左滑出，新图从右滑入（倒影与各自的主图同位移，一起滑）
                    val vw = viewport.width()
                    val oldOffset = -t * vw
                    val newOffset = (1f - t) * vw
                    if (oldPic != null) {
                        pageRect.set(viewport); pageRect.offset(oldOffset, 0f)
                        clipRect.set(viewport)
                        canvas.save(); canvas.clipRect(viewport)
                        drawPicture(canvas, oldPic, pageRect, clipRect, pan)
                        drawReflection(canvas, oldPic, pageRect, clipRect, pan)
                        canvas.restore()
                    }
                    // 新图非空（上面的兜底已保证），倒影与主图同位移一起滑出/滑入
                    pageRect.set(viewport); pageRect.offset(newOffset, 0f)
                    clipRect.set(viewport)
                    canvas.save(); canvas.clipRect(viewport)
                    drawPicture(canvas, newPic, pageRect, clipRect, pan)
                    drawReflection(canvas, newPic, pageRect, clipRect, pan)
                    canvas.restore()
                }
                TransitionMode.ZOOM -> {
                    // 旧图缩小淡出（scale 1→0.85），新图放大淡入（scale 1.15→1）
                    if (oldPic != null) {
                        val scale = 1f - t * 0.15f
                        bitmapPaintAlpha.alpha = ((1f - t) * 255f).toInt().coerceIn(0, 255)
                        canvas.save()
                        canvas.scale(scale, scale, viewport.centerX(), viewport.centerY())
                        drawPictureWithPaint(canvas, oldPic, viewport, viewport, pan, bitmapPaintAlpha)
                        drawReflection(canvas, oldPic, viewport, viewport, pan, 1f - t)
                        canvas.restore()
                    }
                    val scale = 1.15f - t * 0.15f
                    bitmapPaintAlpha.alpha = (t * 255f).toInt().coerceIn(0, 255)
                    canvas.save()
                    canvas.scale(scale, scale, viewport.centerX(), viewport.centerY())
                    drawPictureWithPaint(canvas, newPic, viewport, viewport, pan, bitmapPaintAlpha)
                    drawReflection(canvas, newPic, viewport, viewport, pan, t)
                    canvas.restore()
                }
                TransitionMode.FLIP -> {
                    // 简化翻转：前半段旧图缩窄（scaleX 1→0），后半段新图展开（scaleX 0→1）
                    if (t < 0.5f) {
                        val scaleX = 1f - t * 2f
                        if (oldPic != null) {
                            canvas.save()
                            canvas.scale(scaleX, 1f, viewport.centerX(), viewport.centerY())
                            drawPicture(canvas, oldPic, viewport, viewport, pan)
                            drawReflection(canvas, oldPic, viewport, viewport, pan, 1f - t * 2f)
                            canvas.restore()
                        }
                    } else {
                        val scaleX = (t - 0.5f) * 2f
                        canvas.save()
                        canvas.scale(scaleX, 1f, viewport.centerX(), viewport.centerY())
                        drawPicture(canvas, newPic, viewport, viewport, pan)
                        drawReflection(canvas, newPic, viewport, viewport, pan, (t - 0.5f) * 2f)
                        canvas.restore()
                    }
                }
                else -> {
                    // NONE / fallback：直接绘制新图
                    drawPicture(canvas, newPic, viewport, viewport, pan)
                    drawReflection(canvas, newPic, viewport, viewport, pan)
                }
            }
        }

        /**
         * 上下镜像倒影：以图片**真实的顶边 / 底边**为镜面，把贴边的那一段分别向上、向下翻转
         * [WallpaperConfig.reflectionHeightRatio] 比例的高度，再各叠一条 [PorterDuff.Mode.DST_IN]
         * 渐变遮罩，让倒影自然溶进留白/背景，接缝处不留硬边。
         *
         * 参考旧项目 MultiPictureRenderer 的镜像矩阵思路（setScale(1f, -1f) 垂直翻转），
         * 但旧实现绕“屏幕中线”翻转、只有底部、且没有渐变；这里：
         * - 底部倒影镜面 = 图片底边（`dy + ch`）；
         * - 顶部倒影镜面 = 图片顶边（`dy`），与底部完全对称（同样的高度比例、浓度、pan、裁剪）。
         *
         * 渐变一律铺满**裁剪后的可见带**：镜面端最浓，可见带另一端严格 alpha 0，
         * 所以倒影既不会在“倒影高度末端”截断，也不会在裁剪边界（留白/屏幕底边）留横线。
         *
         * 所有 Matrix / Paint / Shader 都复用字段，Shader 只在镜面位置变化时重建，
         * 因此每帧不会新分配 Bitmap 或大对象。
         */
        private fun drawReflection(
            canvas: Canvas,
            pic: DecodedPicture,
            page: RectF,
            clip: RectF = page,
            pan: Float = 0.5f,
            alpha: Float = 1f,
        ) {
            if (!config.showReflection) return
            if (alpha <= 0.004f) return
            val ratio = config.reflectionHeightRatio
            if (ratio <= 0f) return
            val pw = page.width()
            val ph = page.height()
            if (pw <= 0f || ph <= 0f) return

            val ow = pic.orientedWidth.toFloat()
            val oh = pic.orientedHeight.toFloat()
            val s = WallpaperGeometry.scaleFor(currentScaleMode(), ow, oh, pw, ph)
            val cw = ow * s
            val ch = oh * s
            if (cw <= 0f || ch <= 0f) return

            // pan 只影响水平位置；镜面 Y 由图片的真实上下边缘决定
            val panClamped = pan.coerceIn(0f, 1f)
            val dx = if (cw > pw) page.left - (cw - pw) * panClamped else page.left + (pw - cw) / 2f
            val dy = page.top + (ph - ch) / 2f

            val left = maxOf(clip.left, page.left)
            val right = minOf(clip.right, page.right)
            val clipTop = maxOf(clip.top, page.top)
            val clipBottom = minOf(clip.bottom, page.bottom)
            if (left >= right || clipTop >= clipBottom) return

            val refH = ch * ratio
            // 底部倒影：镜面向下（图片下方没有留白时会被裁剪掉，等价于不画）
            drawMirrorBand(
                canvas = canvas,
                pic = pic,
                scale = s,
                dx = dx,
                dy = dy,
                axisY = dy + ch,
                refH = refH,
                left = left,
                right = right,
                clipTop = clipTop,
                clipBottom = clipBottom,
                gradient = reflectionBottomGradient,
                downwards = true,
                alpha = alpha,
            )
            // 顶部倒影：镜面向上，与底部完全对称
            drawMirrorBand(
                canvas = canvas,
                pic = pic,
                scale = s,
                dx = dx,
                dy = dy,
                axisY = dy,
                refH = refH,
                left = left,
                right = right,
                clipTop = clipTop,
                clipBottom = clipBottom,
                gradient = reflectionTopGradient,
                downwards = false,
                alpha = alpha,
            )
        }

        /**
         * 画一条倒影带（[downwards] = true 主图下方，false 主图上方）。
         *
         * 带的两端先与可见裁剪区求交，渐变严格铺在求交后的 [layerTop]..[layerBottom] 上，
         * 保证 alpha 在可见带末端正好归零 —— 这是“底部倒影最底下一条线”的根因修复。
         */
        private fun drawMirrorBand(
            canvas: Canvas,
            pic: DecodedPicture,
            scale: Float,
            dx: Float,
            dy: Float,
            axisY: Float,
            refH: Float,
            left: Float,
            right: Float,
            clipTop: Float,
            clipBottom: Float,
            gradient: MirrorGradient,
            downwards: Boolean,
            alpha: Float = 1f,
        ) {
            val bandTop = if (downwards) axisY else axisY - refH
            val bandBottom = if (downwards) axisY + refH else axisY

            // 取整策略：镜面端向外取整（和主图严丝合缝，不留亚像素缝），羽化端向内取整；
            // 然后在羽化端外再扩 [MIRROR_EDGE_PAD] 像素 —— 那一段渐变早已 CLAMP 到 alpha 0，
            // 于是 saveLayer 的裁剪边永远落在“完全透明”的区域里，任何取整/合成缝隙都不可见。
            val top = if (downwards) {
                floor(maxOf(bandTop, clipTop)).toInt()
            } else {
                ceil(maxOf(bandTop, clipTop)).toInt()
            }
            val bottom = if (downwards) {
                floor(minOf(bandBottom, clipBottom)).toInt()
            } else {
                ceil(minOf(bandBottom, clipBottom)).toInt()
            }
            if (bottom - top < 1) return

            val iLeft = floor(left).toInt()
            val iRight = ceil(right).toInt()
            val layerTop = if (downwards) top else top - MIRROR_EDGE_PAD
            val layerBottom = if (downwards) bottom + MIRROR_EDGE_PAD else bottom
            if (iLeft >= iRight || layerTop >= layerBottom) return

            // 独立 layer：DST_IN 只作用在 layer 内的倒影像素上，不影响 layer 之外的画面。
            // 过渡期间用 reflectLayerPaint 给整条带乘 alpha（跟随主图一起淡入淡出）；
            // alpha = 1 时传 null，保持与之前完全一致的零额外开销路径。
            val layerPaint = if (alpha >= 0.999f) {
                null
            } else {
                reflectLayerPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                reflectLayerPaint
            }
            canvas.saveLayer(
                iLeft.toFloat(), layerTop.toFloat(), iRight.toFloat(), layerBottom.toFloat(), layerPaint,
            )

            matrix2.reset()
            WallpaperGeometry.setOrientation(matrix2, pic.orientation, pic.bitmap.width, pic.bitmap.height)
            matrix2.postScale(scale, scale)
            matrix2.postTranslate(dx, dy)
            // 绕镜面 axisY 垂直翻转：图片贴边的那一段被映射到镜像带内
            matrix2.postScale(1f, -1f, 0f, axisY)
            reflectPaint.alpha = 255
            canvas.drawBitmap(pic.bitmap, matrix2, reflectPaint)

            // 渐变严格铺在“镜面端 → 羽化端”上：镜面端最浓，羽化端（含外扩的 pad）恒为 0
            applyMirrorGradient(gradient, top.toFloat(), bottom.toFloat(), downwards)
            // 遮罩覆盖整层并再外扩 1px：层内不存在任何未被遮罩的像素，
            // 也就不会出现“末端残留一整行全不透明镜像像素”的横线
            canvas.drawRect(
                iLeft - 1f, layerTop - 1f, iRight + 1f, layerBottom + 1f,
                gradient.paint,
            )
            canvas.restore()
        }

        /**
         * 只在“渐变两端 Y / 浓度 / 方向”变化时重建 Shader（同一张图连续多帧直接复用）。
         *
         * 浓度曲线用 5 个停靠点逼近 smoothstep：镜面端 100%，向羽化端快速收敛，
         * 末档严格 alpha 0。旧实现只有首末两个停靠点，线性收尾时最后一像素仍有
         * `maxA / refH` 的残留 alpha；一旦该端刚好是裁剪边界，就会被放大成一条横线。
         */
        private fun applyMirrorGradient(
            gradient: MirrorGradient,
            gradTop: Float,
            gradBottom: Float,
            downwards: Boolean,
        ) {
            if (gradBottom <= gradTop) return
            val maxA = (config.reflectionMaxAlpha.coerceIn(0f, 1f) * 255f).toInt()
            if (gradient.gradTop == gradTop &&
                gradient.gradBottom == gradBottom &&
                gradient.maxAlpha == maxA &&
                gradient.downwards == downwards
            ) {
                return
            }
            gradient.gradTop = gradTop
            gradient.gradBottom = gradBottom
            gradient.maxAlpha = maxA
            gradient.downwards = downwards

            // 距离镜面越远 alpha 越低；顶部倒影方向相反，直接用镜像后的曲线采样
            val fractions = if (downwards) MIRROR_FRACTIONS_DOWN else MIRROR_FRACTIONS_UP
            var colors = gradient.colors
            if (colors.size != MIRROR_STOP_POSITIONS.size) {
                colors = IntArray(MIRROR_STOP_POSITIONS.size)
                gradient.colors = colors
            }
            for (i in colors.indices) {
                colors[i] = Color.argb((maxA * fractions[i]).toInt(), 0, 0, 0)
            }
            gradient.paint.shader = LinearGradient(
                0f, gradTop, 0f, gradBottom,
                colors,
                MIRROR_STOP_POSITIONS,
                Shader.TileMode.CLAMP,
            )
        }

        /**
         * 与 [drawPicture] 相同，但使用调用方提供的 [paint]（用于控制透明度/混合）。
         */
        private fun drawPictureWithPaint(
            canvas: Canvas,
            pic: DecodedPicture,
            page: RectF,
            clip: RectF,
            pan: Float,
            paint: Paint,
        ) {
            val ow = pic.orientedWidth.toFloat()
            val oh = pic.orientedHeight.toFloat()
            val pw = page.width()
            val ph = page.height()
            val s = WallpaperGeometry.scaleFor(currentScaleMode(), ow, oh, pw, ph)
            val cw = ow * s
            val ch = oh * s
            val dx = if (cw > pw) page.left - (cw - pw) * pan.coerceIn(0f, 1f) else page.left + (pw - cw) / 2f
            val dy = page.top + (ph - ch) / 2f

            canvas.save()
            canvas.clipRect(clip)
            val letterboxed = cw < pw - 0.5f || ch < ph - 0.5f
            val blurred = pic.blurBackground
            if (letterboxed && config.background == BackgroundMode.BLUR && blurred != null) {
                drawBlurBackground(canvas, blurred, pic.orientation, page)
            }
            WallpaperGeometry.setOrientation(matrix, pic.orientation, pic.bitmap.width, pic.bitmap.height)
            matrix.postScale(s, s)
            matrix.postTranslate(dx, dy)
            canvas.drawBitmap(pic.bitmap, matrix, paint)
            canvas.restore()
        }

        private fun drawPicture(canvas: Canvas, pic: DecodedPicture, page: RectF, clip: RectF, pan: Float) {
            val ow = pic.orientedWidth.toFloat()
            val oh = pic.orientedHeight.toFloat()
            val pw = page.width()
            val ph = page.height()
            val s = WallpaperGeometry.scaleFor(currentScaleMode(), ow, oh, pw, ph)
            val cw = ow * s
            val ch = oh * s
            val dx = if (cw > pw) page.left - (cw - pw) * pan.coerceIn(0f, 1f) else page.left + (pw - cw) / 2f
            val dy = page.top + (ph - ch) / 2f

            canvas.save()
            canvas.clipRect(clip)
            val letterboxed = cw < pw - 0.5f || ch < ph - 0.5f
            val blurred = pic.blurBackground
            if (letterboxed && config.background == BackgroundMode.BLUR && blurred != null) {
                drawBlurBackground(canvas, blurred, pic.orientation, page)
            }
            WallpaperGeometry.setOrientation(matrix, pic.orientation, pic.bitmap.width, pic.bitmap.height)
            matrix.postScale(s, s)
            matrix.postTranslate(dx, dy)
            canvas.drawBitmap(pic.bitmap, matrix, bitmapPaint)
            canvas.restore()
        }

        /**
         * 留白背景（[BackgroundMode.BLUR]）：把解码阶段已经做过**真高斯模糊**的长边 320px 底图
         * 按 CENTER_CROP 铺满整个页面，再压一层轻微暗色保证前景可读。
         *
         * 这里只做一次矩阵变换 + 一次 drawBitmap，模糊本身在 [BitmapLoader]/[ImageBlur] 里算好并
         * 随 [DecodedPicture] 缓存，所以 onDraw 不会重复计算，也不会有马赛克方块。
         */
        private fun drawBlurBackground(
            canvas: Canvas,
            blurred: android.graphics.Bitmap,
            orientation: Int,
            page: RectF,
        ) {
            val swapped = WallpaperGeometry.swapsDimensions(orientation)
            val tw = (if (swapped) blurred.height else blurred.width).toFloat()
            val th = (if (swapped) blurred.width else blurred.height).toFloat()
            if (tw <= 0f || th <= 0f) return
            val s = WallpaperGeometry.scaleFor(ScaleMode.CENTER_CROP, tw, th, page.width(), page.height())
            WallpaperGeometry.setOrientation(matrix, orientation, blurred.width, blurred.height)
            matrix.postScale(s, s)
            matrix.postTranslate(
                page.left + (page.width() - tw * s) / 2f,
                page.top + (page.height() - th * s) / 2f,
            )
            canvas.drawBitmap(blurred, matrix, blurPaint)
            canvas.drawRect(page, dimPaint)
        }

        private fun drawMessage(canvas: Canvas, hint: String) {
            val v = viewport
            messageBgPaint.shader = LinearGradient(
                v.left, v.top, v.right, v.bottom,
                0xFF3482FF.toInt(), 0xFF7A5CFF.toInt(),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(v, messageBgPaint)
            val base = min(v.width(), v.height())
            titlePaint.textSize = base * 0.075f
            hintPaint.textSize = base * 0.04f
            val cx = v.centerX()
            val cy = v.centerY()
            canvas.drawText(service.getString(R.string.wallpaper_placeholder_title), cx, cy, titlePaint)
            canvas.drawText(hint, cx, cy + titlePaint.textSize * 1.4f, hintPaint)
        }

        private fun messageFor(result: ScanResult): String = service.getString(
            when (result) {
                ScanResult.NotConfigured -> R.string.wallpaper_placeholder_hint
                ScanResult.Unreadable -> R.string.wallpaper_hint_unreadable
                else -> R.string.wallpaper_hint_empty
            },
        )

        // ================= 扫描与解码 =================

        /**
         * 流式扫描（运行在独立 scanThread，不阻塞 decodeThread）。
         *
         * - [resetList] == true（首次扫描或目录/排序/递归变更）：清空旧列表并边扫边交付首批；
         * - [resetList] == false（周期静默刷新）：保留当前列表与索引正常显示/切换，
         *   扫描排序完成后原子替换并按 currentKey 重映射索引，避免切回固定首图。
         */
        private fun rescan(lock: Boolean, resetList: Boolean = true) {
            if (lock) {
                val gen = ++lockScanGen
                val cfg = config
                if (!cfg.lockEnabled) return
                val streamToList = resetList || lockImages.isEmpty()
                isScanningLock = true
                if (streamToList) {
                    lockImages.clear()
                    lockScan = null
                }
                scanHandler.post {
                    val result = try {
                        FolderScanner.scanStreaming(
                            context = service,
                            folderUri = cfg.lockFolderUri,
                            folderPath = cfg.lockFolderPath,
                            order = cfg.order,
                            seed = shuffleSeed + 1L,
                            recursive = cfg.recursive,
                            isCancelled = { gen != lockScanGen },
                            onBatch = { batch ->
                                if (!streamToList) return@scanStreaming
                                mainHandler.post {
                                    if (gen != lockScanGen) return@post
                                    lockImages.addAll(batch)
                                    if (lockImages.size == batch.size) {
                                        // 首批：重置索引并立即绘制
                                        lockIndex = 0
                                    }
                                    scheduleFrame()
                                }
                            },
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "lock scan failed", e)
                        ScanResult.Unreadable
                    }
                    mainHandler.post {
                        if (gen != lockScanGen) return@post
                        isScanningLock = false
                        lockScan = result
                        // 排序完成后以完整有序列表替换，按 key 重映射索引
                        val sorted = (result as? ScanResult.Success)?.images
                        if (sorted != null) {
                            val currentKey = lockImages.getOrNull(lockIndex)?.key
                            val previous = lockIndex
                            lockImages.clear()
                            lockImages.addAll(sorted)
                            lockIndex = if (sorted.isEmpty()) {
                                0
                            } else if (currentKey != null) {
                                val found = sorted.indexOfFirst { it.key == currentKey }
                                // 找不到（图片被删/改名）时保持原序号并夹紧，绝不跳回第 0 张
                                if (found >= 0) found else previous.coerceIn(0, sorted.lastIndex)
                            } else {
                                previous.coerceIn(0, sorted.lastIndex)
                            }
                        } else {
                            lockImages.clear()
                            lockIndex = 0
                        }
                        // 列表已换，预取队列与待提交目标一起作废（索引已重映射，旧目标不再可信）
                        prefetchItems.clear()
                        pendingSwitchBase = -1
                        pendingSwitchKey = null
                        pageOverrides.clear()
                        clearPendingPage()
                        scheduleFrame()
                    }
                }
            } else {
                // 分区索引模式：只把一个分区的图片读进内存（大图库可从上百 MB 降到几 MB）
                if (config.shardPeriodMs > 0L && !shardMode) {
                    rescanShard(resetList)
                    return
                }
                if (shardMode && !images.isEmpty() && !resetList) {
                    // 已在分区模式且列表可用：静默刷新只需确认索引还在
                    lastScanAt = SystemClock.elapsedRealtime()
                    scheduleFrame()
                    return
                }
                val gen = ++scanGen
                val cfg = config
                val streamToList = resetList || images.isEmpty()
                isScanningMain = true
                if (streamToList) {
                    images.clear()
                    scan = null
                }
                scanHandler.post {
                    val result = try {
                        FolderScanner.scanStreaming(
                            context = service,
                            folderUri = cfg.folderUri,
                            folderPath = cfg.folderPath,
                            order = cfg.order,
                            seed = shuffleSeed,
                            recursive = cfg.recursive,
                            isCancelled = { gen != scanGen },
                            onBatch = { batch ->
                                if (!streamToList) return@scanStreaming
                                mainHandler.post {
                                    if (gen != scanGen) return@post
                                    images.addAll(batch)
                                    if (images.size == batch.size) {
                                        // 首批：重置索引并立即绘制
                                        currentIndex = 0
                                    }
                                    scheduleFrame()
                                }
                            },
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "scan failed", e)
                        ScanResult.Unreadable
                    }
                    mainHandler.post {
                        if (gen != scanGen) return@post
                        isScanningMain = false
                        scan = result
                        // 与 onVisibilityChanged 统一使用 elapsedRealtime 时钟基准
                        lastScanAt = SystemClock.elapsedRealtime()
                        (result as? ScanResult.Success)?.images?.size?.let { total ->
                            if (total > 0) {
                                prefs.edit()
                                    .putInt(WallpaperPrefs.KEY_INDEXED_COUNT, total)
                                    .putLong(WallpaperPrefs.KEY_INDEXED_AT, System.currentTimeMillis())
                                    .apply()
                            }
                        }
                        // 进程重启后的首次扫描：续上上次显示的位置（找不到 key 时退回记录的序号）
                        if (!positionRestored) {
                            positionRestored = true
                            val restoredKey = restoreKey
                            val sortedNow = (result as? ScanResult.Success)?.images
                            if (restoredKey != null && !sortedNow.isNullOrEmpty()) {
                                val found = sortedNow.indexOfFirst { it.key == restoredKey }
                                currentIndex = if (found >= 0) found else restoreIndex.coerceIn(0, sortedNow.lastIndex)
                            }
                        }
                        // 图库越大，索引常驻内存越多：把解码缓存预算让出来，降低整进程被 LMK 回收的概率
                        if (images.size > 200_000) cache.resize(cacheBudgetBytes() / 8)
                        else cache.resize(cacheBudgetBytes() / 4)
                        // 排序完成后以完整有序列表替换，按 key 重映射索引
                        val sorted = (result as? ScanResult.Success)?.images
                        if (sorted != null) {
                            val currentKey = images.getOrNull(currentIndex)?.key
                            val previous = currentIndex
                            images.clear()
                            images.addAll(sorted)
                            currentIndex = if (sorted.isEmpty()) {
                                0
                            } else if (currentKey != null) {
                                val found = sorted.indexOfFirst { it.key == currentKey }
                                // 找不到（图片被删/改名）时保持原序号并夹紧，绝不跳回第 0 张
                                if (found >= 0) found else previous.coerceIn(0, sorted.lastIndex)
                            } else {
                                previous.coerceIn(0, sorted.lastIndex)
                            }
                        } else {
                            images.clear()
                            currentIndex = 0
                        }
                        // 列表已换，预取队列与待提交目标一起作废（索引已重映射，旧目标不再可信）
                        prefetchItems.clear()
                        pendingSwitchBase = -1
                        pendingSwitchKey = null
                        pageOverrides.clear()
                        clearPendingPage()
                        scheduleFrame()
                    }
                }
            }
        }

        private fun ensureDecodeViewport(vw: Int, vh: Int) {
            if (vw == decodeViewW && vh == decodeViewH) return
            decodeViewW = vw
            decodeViewH = vh
            invalidateDecoded()
        }

        private fun invalidateDecoded() {
            decodeGen++
            cache.evictAll()
            pending.clear()
            failed.clear()
            prefetchItems.clear()
            pendingSwitchBase = -1
            pendingSwitchKey = null
            pageOverrides.clear()
            clearPendingPage()
            // 注意：这里**不再**把 lastDrawnPic 置空。
            // 缩放方式/视口变化后旧 Bitmap 依然可画，留着它可以让画面继续显示上一张，
            // 等新尺寸的图解码好再替换；直接置空会让过渡帧找不到兜底图，表现为黑屏一闪。
        }

        private fun pictureAt(index: Int, list: List<ImageRef>): DecodedPicture? {
            val ref = list.getOrNull(index) ?: return null
            cache.get(ref.key)?.let { return it }
            requestDecode(ref)
            return null
        }

        // ================= 分区索引（大图库：按时间轮换分区） =================

        /** 分区索引最多沿用多久；超过就整库重建一次（图片新增/删除能被感知）。 */
        private val shardIndexMaxAgeMs: Long
            get() = RESCAN_INTERVAL_MS

        /** 清空分区运行态；[clearIndex] 为真时连磁盘索引一起删（换图源时）。 */
        private fun resetShardState(clearIndex: Boolean) {
            shardMode = false
            currentShard = -1
            shardSince = 0L
            shardOrder = emptyList()
            shardOrderPos = 0
            shardBag = null
            shardBagPos = 0
            prefs.edit()
                .remove(WallpaperPrefs.KEY_SHARD_INDEX)
                .remove(WallpaperPrefs.KEY_SHARD_SIZE)
                .remove(WallpaperPrefs.KEY_SHARD_POS)
                .remove(WallpaperPrefs.KEY_SHARD_COUNT)
                .putLong(WallpaperPrefs.KEY_SHARD_NEXT_AT, 0L)
                .apply()
            if (clearIndex) ShardIndex.clear(service)
        }

        /**
         * 分区模式下的“扫描”：确保磁盘索引可用，然后只加载**一个**分区。
         *
         * 磁盘索引缺失或过期时先在 [scanHandler] 上做一次流式遍历（不常驻列表），
         * 之后每次切区只是读一个文件，毫秒级完成。
         */
        private fun rescanShard(resetList: Boolean) {
            val gen = ++scanGen
            val cfg = config
            isScanningMain = true
            if (resetList) {
                images.clear()
                scan = null
            }
            scanHandler.post {
                if (gen != scanGen) return@post
                // totalCount <= 0 说明索引是旧版本写的（meta 里没有总张数），需要重建一次
                val fresh = ShardIndex.isBuilt(service) &&
                    ShardIndex.totalCount(service) > 0 &&
                    System.currentTimeMillis() - ShardIndex.builtAt(service) in 0 until shardIndexMaxAgeMs
                val ready = fresh || ShardIndex.build(
                    context = service,
                    folderUri = cfg.folderUri,
                    folderPath = cfg.folderPath,
                    recursive = cfg.recursive,
                    isCancelled = { gen != scanGen },
                )
                if (gen != scanGen) return@post
                if (!ready) {
                    // 建索引失败（无权限 / 空目录 / 被取消）：退回整库模式，绝不把壁纸停在空白
                    Log.w(TAG, "shard index unavailable, fallback to full scan")
                    mainHandler.post {
                        if (gen != scanGen) return@post
                        isScanningMain = false
                        shardMode = false
                        rescan(lock = false, resetList = true)
                    }
                    return@post
                }
                if (currentShard !in 0 until ShardIndex.SHARDS) {
                    resetShardOrder()
                    currentShard = shardOrder.firstOrNull() ?: 0
                    shardOrderPos = 1
                }
                val shard = currentShard
                val list = ShardIndex.load(service, shard, cfg.folderUri)
                mainHandler.post {
                    if (gen != scanGen) return@post
                    if (list.isEmpty()) {
                        // 这个分区刚好没有图片：换下一个分区继续找
                        isScanningMain = false
                        currentShard = nextShard()
                        rescanShard(resetList = false)
                        return@post
                    }
                    isScanningMain = false
                    applyShardList(shard, list)
                }
            }
        }

        /** 把分区运行态写进偏好，供设置页状态卡展示（分区号 / 本区张数 / 下次轮换时间）。 */
        private fun publishShardStats(position: Int = -1) {
            val period = config.shardPeriodMs
            val editor = prefs.edit()
                .putInt(WallpaperPrefs.KEY_SHARD_INDEX, currentShard)
                .putInt(WallpaperPrefs.KEY_SHARD_SIZE, images.size)
                .putInt(WallpaperPrefs.KEY_SHARD_COUNT, shardOrder.size.coerceAtLeast(1))
                .putLong(
                    WallpaperPrefs.KEY_SHARD_NEXT_AT,
                    if (period > 0L) System.currentTimeMillis() + period else 0L,
                )
            if (position >= 0) editor.putInt(WallpaperPrefs.KEY_SHARD_POS, position)
            editor.apply()
        }

        /** 把某个分区的列表换成当前图源，并按 key 续上上次显示的位置。 */
        private fun applyShardList(shard: Int, list: ArrayList<ImageRef>) {
            val previousKey = images.getOrNull(currentIndex)?.key ?: restoreKey
            images = list
            scan = ScanResult.Success(list, true)
            shardMode = true
            currentShard = shard
            shardSince = SystemClock.elapsedRealtime()
            shardBag = null
            shardBagPos = 0
            lastScanAt = SystemClock.elapsedRealtime()
            positionRestored = true
            currentIndex = when {
                list.isEmpty() -> 0
                previousKey != null -> {
                    val found = list.indexOfFirst { it.key == previousKey }
                    if (found >= 0) found else restoreIndex.coerceIn(0, list.lastIndex)
                }
                else -> restoreIndex.coerceIn(0, list.lastIndex)
            }
            // 列表已换：预取队列、待提交目标、分屏覆盖全部作废
            prefetchItems.clear()
            pendingSwitchBase = -1
            pendingSwitchKey = null
            pageOverrides.clear()
            clearPendingPage()
            publishShardStats(position = currentIndex)
            val total = ShardIndex.totalCount(service)
            if (total > 0) {
                prefs.edit()
                    .putInt(WallpaperPrefs.KEY_INDEXED_COUNT, total)
                    .putLong(WallpaperPrefs.KEY_INDEXED_AT, System.currentTimeMillis())
                    .apply()
            }
            scheduleFrame()
            // 分区列表是异步装载的：装载完成后必须重排定时器，否则会一直停在当前这张
            scheduleAutoSwitch()
        }

        /** 洗牌得到一轮分区访问顺序；只保留真正有内容的分区。 */
        private fun resetShardOrder() {
            val ids = (0 until ShardIndex.SHARDS).filter { ShardIndex.hasShard(service, it) }
            val pool = if (ids.isEmpty()) (0 until ShardIndex.SHARDS).toList() else ids
            shardOrder = pool.shuffled(random)
            shardOrderPos = 0
        }

        /** 取下一个分区（一轮走完自动重新洗牌，且不会连续两次落在同一分区）。 */
        private fun nextShard(): Int {
            if (shardOrder.isEmpty() || shardOrderPos >= shardOrder.size) resetShardOrder()
            var next = shardOrder[shardOrderPos % shardOrder.size]
            shardOrderPos++
            if (next == currentShard && shardOrder.size > 1) {
                next = shardOrder[shardOrderPos % shardOrder.size]
                shardOrderPos++
            }
            return next
        }

        /** 到时间就把当前分区换成下一个，并重新映射索引（观感上等于“换一批图继续轮播”）。 */
        private fun maybeRotateShard() {
            if (!shardMode) return
            val period = config.shardPeriodMs
            if (period <= 0L) return
            val now = SystemClock.elapsedRealtime()
            if (now - shardSince < period) return
            shardSince = now
            val target = nextShard()
            if (target == currentShard) return
            val cfg = config
            scanHandler.post {
                val list = ShardIndex.load(service, target, cfg.folderUri)
                mainHandler.post {
                    if (list.isEmpty()) return@post
                    applyShardList(target, list)
                }
            }
        }

        /** 分区内洗牌袋：一轮之内不重复，取完自动重洗。 */
        private fun takeShardBag(): Int {
            val n = images.size
            if (n <= 1) return 0
            var bag = shardBag
            if (bag == null || bag.size != n) {
                bag = IntArray(n) { it }
                for (i in n - 1 downTo 1) {
                    val j = random.nextInt(i + 1)
                    val t = bag[i]
                    bag[i] = bag[j]
                    bag[j] = t
                }
                shardBag = bag
                shardBagPos = 0
            }
            if (shardBagPos >= bag.size) {
                for (i in bag.size - 1 downTo 1) {
                    val j = random.nextInt(i + 1)
                    val t = bag[i]
                    bag[i] = bag[j]
                    bag[j] = t
                }
                shardBagPos = 0
            }
            return bag[shardBagPos++]
        }

        private fun requestDecode(ref: ImageRef) {
            if (decodeViewW <= 0 || decodeViewH <= 0) return
            val failedAt = failed[ref.key]
            if (failedAt != null) {
                // 退避窗口内不再重试；窗口结束后移除记录重新尝试（不再永久拉黑）
                if (SystemClock.elapsedRealtime() - failedAt < DECODE_RETRY_MS) return
                failed.remove(ref.key)
            }
            if (!pending.add(ref.key)) return
            val gen = decodeGen
            val vw = decodeViewW
            val vh = decodeViewH
            val mode = currentScaleMode()
            val exif = config.respectExif
            val blur = config.background == BackgroundMode.BLUR
            decodeHandler.post {
                if (gen != decodeGen) {
                    // 代际已变（缩放方式 / 视口重建）：这条解码结果作废，但必须把 key 从
                    // “解码中”集合里摘掉，否则该图之后永远不会再被解码，切到它就一直卡住。
                    pending.remove(ref.key)
                    return@post
                }
                val pic = try {
                    BitmapLoader.decode(service, ref, vw, vh, mode, exif, blur)
                } catch (t: Throwable) {
                    if (t is OutOfMemoryError) {
                        // 20 万级图库下 OOM 是“卡顿一下然后画面不动”的常见诱因：
                        // 立刻腾空缓存（LruCache 内部已同步）再重试一次，仍失败则走退避重试。
                        Log.w(TAG, "decode OOM, evicting cache and retrying: ${ref.name}", t)
                        cache.evictAll()
                        try {
                            BitmapLoader.decode(service, ref, vw, vh, mode, exif, blur)
                        } catch (t2: Throwable) {
                            Log.w(TAG, "decode retry after OOM failed: ${ref.name}", t2)
                            null
                        }
                    } else {
                        Log.w(TAG, "decode failed: ${ref.name}", t)
                        null
                    }
                }
                mainHandler.post {
                    if (gen != decodeGen) {
                        pending.remove(ref.key)
                        return@post
                    }
                    pending.remove(ref.key)
                    if (pic != null) {
                        cache.put(ref.key, pic)
                        // 这张正是双击/定时切图等待的目标：解码一好就提交，画面全程停在上一张
                        if (pendingSwitchKey == ref.key) resolvePendingSwitch()
                        // 单屏切图（每屏一图模式）的解码完成回调
                        if (pendingPageKey == ref.key) resolvePendingPage()
                        scheduleFrame()
                    } else {
                        failed[ref.key] = SystemClock.elapsedRealtime()
                        // 目标图解码失败：放弃这次待提交，避免后续双击一直被它堵住
                        if (pendingSwitchKey == ref.key) {
                            pendingSwitchBase = -1
                            pendingSwitchKey = null
                        }
                        if (pendingPageKey == ref.key) clearPendingPage()
                        scheduleFrame()
                    }
                }
            }
        }

        // ================= Surface 尺寸辅助 =================

        @Suppress("DEPRECATION")
        private fun refreshDisplaySize() {
            val dm = service.getSystemService(DisplayManager::class.java) ?: return
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(displaySize)
        }

        private fun applySquareSurfaceFix() {
            if (isPreview) return
            if (config.squareSurfaceFix) {
                val size = max(displaySize.x, displaySize.y)
                if (size <= 0 || !allowFixedSize()) return
                try {
                    surfaceHolder.setFixedSize(size, size)
                    squareFixApplied = true
                } catch (e: Exception) {
                    Log.w(TAG, "setFixedSize failed", e)
                }
            } else if (squareFixApplied) {
                try {
                    surfaceHolder.setSizeFromLayout()
                } catch (e: Exception) {
                    Log.w(TAG, "setSizeFromLayout failed", e)
                }
                squareFixApplied = false
            }
        }

        private fun allowFixedSize(): Boolean = try {
            WallpaperService.Engine::class.java
                .getDeclaredMethod("setFixedSizeAllowed", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(this, true)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "setFixedSizeAllowed unavailable", t)
            false
        }
    }

    private companion object {
        const val TAG = "MultiPictureWallpaper"
        const val JUMP_THRESHOLD_PAGES = 0.5f
        const val JUMP_ANIM_MS = 320f
        /** 20 万级图库周期静默刷新间隔（10 分钟）。 */
        /** 定时重扫间隔：24 小时（与图库张数无关，空闲时才真正执行）。 */
        const val RESCAN_INTERVAL_MS = 24L * 60L * 60L * 1000L

        /** 重扫前的空闲宽限：刚切完图这段时间内不抢 IO。 */
        const val RESCAN_IDLE_GRACE_MS = 5_000L

        /** 到期但当前正忙时的重试间隔。 */
        const val RESCAN_IDLE_RETRY_MS = 30_000L

        /** 定时切图心跳间隔：防止 uptime 被系统冻结后定时器彻底失效。 */
        /** 自动切换节拍：每 5 秒检查一次是否到点。 */
        const val AUTO_TICK_MS = 5_000L

        val AUTO_TICK_TOKEN = Any()

        /** 解码失败后的退避重试窗口（ms）：窗口内不重试，窗口外重新尝试，避免永久黑名单。 */
        const val DECODE_RETRY_MS = 4_000L

        /** 随机选图的最大重试次数；超过后按环形顺序兜底，保证 size > 1 时一定会换图。 */
        const val MAX_RANDOM_ATTEMPTS = 12

        /** 随机选图的“最近历史”容量：最近这么多张不会被重复抽中。 */
        const val RANDOM_HISTORY = 8

        /** 单次轻点按下到抬起的最大时长（ms），过滤长按。 */
        const val TAP_MAX_DURATION_MS = 400L

        /**
         * 双击切图的冷却窗口（ms）：窗口内再次双击只当作无效手势，不触发切图。
         *
         * 目的是避免连续双击把多个解码任务串行塞进解码线程（单张大图几百毫秒），
         * 造成“卡顿一下、画面却还停在上一张甚至退回第一张”的观感。
         * 觉得切换太“粘”可以调小（如 350），太容易连切就调大（如 500）。
         */
        const val SWITCH_COOLDOWN_MS = 1_200L
        /** 回到桌面补切的最短间隔：低于这个值时，切出去看一眼再回来不会换图。 */
        const val RETURN_MIN_INTERVAL_MS = 60_000L

        /** 预取队列长度：始终把后面这几张提前解码好，切图时直接落图。 */
        const val PREFETCH_AHEAD = 3

        /** 待提交目标最多等待多久（ms）：超时视为解码异常，直接放弃，避免双击彻底失效。 */
        const val PENDING_TIMEOUT_MS = 3_000L

        /** 双击判定：两次点击时间差下限（ms），与系统 ViewConfiguration.DOUBLE_TAP_MIN_TIME 对齐。 */
        const val DOUBLE_TAP_MIN_MS = 40L

        /** 双击判定：两次点击时间差上限（ms）。 */
        const val DOUBLE_TAP_MAX_MS = 600L

        /** 双击触发后的去重冷却窗口（ms），避免 onTouchEvent 与 onCommand 重复触发。 */
        const val DOUBLE_TAP_COOLDOWN_MS = 250L

        /** mainHandler.postAtTime token，用于取消自动切换任务（旧实现保留，节拍器用 AUTO_TICK_TOKEN）。 */
        val AUTO_SWITCH_TOKEN = Any()

        /** 空闲重扫任务的 token。 */
        private val IDLE_RESCAN_TOKEN = Any()

        /**
         * 倒影带在羽化端额外外扩的像素数：这段区域内渐变已经 CLAMP 到 alpha 0，
         * 让 saveLayer 的裁剪边落在全透明区，避免任何取整/合成缝隙被看成一条横线。
         */
        const val MIRROR_EDGE_PAD = 2

        /** 倒影渐变停靠点：0 = 镜面端，1 = 羽化末端；5 档逼近 smoothstep。 */
        val MIRROR_STOP_POSITIONS = floatArrayOf(0f, 0.32f, 0.60f, 0.85f, 1f)

        /** 底部倒影：自镜面向下，在 0 / 0.32 / 0.60 / 0.85 / 1 处的 alpha 比例（末档必须为 0）。 */
        val MIRROR_FRACTIONS_DOWN = floatArrayOf(1f, 0.66f, 0.30f, 0.08f, 0f)

        /** 顶部倒影：渐变方向相反（远端→镜面），因此比例序列也镜像，末档为镜面处的最浓值。 */
        val MIRROR_FRACTIONS_UP = floatArrayOf(0f, 0.23f, 0.56f, 0.84f, 1f)

        fun cacheBudgetBytes(): Int =
            (Runtime.getRuntime().maxMemory() / 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
