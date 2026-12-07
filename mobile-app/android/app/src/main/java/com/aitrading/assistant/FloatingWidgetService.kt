package com.aitrading.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Foreground service that shows the draggable trading widget.
 *
 * While the widget is open a silent loop keeps reading the chart every few
 * seconds and stores the newest answer, so a tap can deliver a signal at once.
 * The loop alone never shows anything: only a tap on Get signal (or the bubble)
 * renders that one answer and speaks it. Until then the card stays empty, so a
 * placeholder can never be mistaken for a BUY or SELL decision.
 */
class FloatingWidgetService : Service() {

    companion object {
        private const val TAG = "FloatingWidget"

        const val ACTION_START = "com.aitrading.assistant.action.START"
        const val ACTION_STOP = "com.aitrading.assistant.action.STOP"
        const val ACTION_ANALYZE = "com.aitrading.assistant.action.ANALYZE"
        const val ACTION_DELIVER = "com.aitrading.assistant.action.DELIVER"
        const val ACTION_SET_MODE = "com.aitrading.assistant.action.SET_MODE"
        const val ACTION_SET_VOICE = "com.aitrading.assistant.action.SET_VOICE"
        const val ACTION_SET_TRADE_SETTINGS = "com.aitrading.assistant.action.SET_TRADE_SETTINGS"
        const val ACTION_UPDATE_SERVER = "com.aitrading.assistant.action.UPDATE_SERVER"
        const val ACTION_SET_VOICE_LANGUAGE = "com.aitrading.assistant.action.SET_VOICE_LANGUAGE"

        const val ACTION_ANALYSIS = "com.aitrading.assistant.event.ANALYSIS"
        const val ACTION_STATE = "com.aitrading.assistant.event.STATE"
        const val ACTION_ERROR = "com.aitrading.assistant.event.ERROR"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SERVER_URL = "server_url"
        const val EXTRA_USER_TOKEN = "user_token"
        const val EXTRA_MODE = "signal_mode"
        const val EXTRA_VOICE_ENABLED = "voice_enabled"
        const val EXTRA_VOICE_LANGUAGE = "voice_language"
        const val EXTRA_ANALYSIS = "analysis"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_MESSAGE = "message"

        const val PREFS_NAME = "trading_overlay"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_USER_TOKEN = "user_token"
        const val KEY_MODE = "signal_mode"
        const val KEY_VOICE = "voice_enabled"
        const val KEY_VOICE_LANGUAGE = "voice_language"

        // The trader's saved per-mode preferences. They are mirrored into the
        // analysis request so a background scan applies the same threshold,
        // duration/timeframe and custom strategy as the React UI.
        const val KEY_BINARY_MIN_CONFIDENCE = "binary_min_confidence"
        const val KEY_BINARY_DURATION = "binary_duration_seconds"
        const val KEY_BINARY_STRATEGY = "binary_strategy"
        const val KEY_FOREX_MIN_CONFIDENCE = "forex_min_confidence"
        const val KEY_FOREX_TIMEFRAME = "forex_timeframe"
        const val KEY_FOREX_EXPIRY = "forex_expiry_seconds"
        const val KEY_FOREX_STRATEGY = "forex_strategy"

        const val MODE_BINARY = "BINARY"
        const val MODE_FOREX = "FOREX"

        const val UTTERANCE_ID = "SIGNAL_UTTERANCE"

        /** A single tap waits this long so a second tap can open the card. */
        private const val DOUBLE_TAP_MS = 320L
        private const val SINGLE_TAP_DELAY_MS = 260L

        const val VOICE_LANGUAGE_EN = "en"
        private val VOICE_LANGUAGE_CODES = setOf("bn", "en", "ur", "hi", "es", "zh")

        /** Clamps the stored language code to one the widget can speak. */
        fun normalizeVoiceLanguage(value: String?): String {
            val code = value?.trim()?.lowercase(Locale.US).orEmpty()
            return if (code in VOICE_LANGUAGE_CODES) code else VOICE_LANGUAGE_EN
        }

        /** Android TTS locale for each spoken-output language. */
        fun localeForVoiceLanguage(value: String?): Locale = when (normalizeVoiceLanguage(value)) {
            "bn" -> Locale("bn", "BD")
            "ur" -> Locale("ur", "PK")
            "hi" -> Locale("hi", "IN")
            "es" -> Locale("es", "ES")
            "zh" -> Locale.CHINA
            else -> Locale.US
        }

        /**
         * Points an engine at the picked language. An engine that ships several
         * voices for one language is matched by language code, so a bn-BD pick
         * can use an installed bn-IN voice instead of silently dropping back to
         * English, and a missing language is reported rather than hidden.
         */
        fun applySpokenLanguage(engine: TextToSpeech, value: String?): Boolean {
            val locale = localeForVoiceLanguage(value)
            val voices = try {
                engine.voices?.toList().orEmpty()
            } catch (error: Exception) {
                emptyList()
            }
            val match = voices.firstOrNull {
                it.locale.language.equals(locale.language, ignoreCase = true)
            }
            if (match != null) {
                try {
                    engine.voice = match
                    return true
                } catch (ignored: Exception) {
                    // Fall through to setLanguage below.
                }
            }
            for (candidate in listOf(locale, Locale(locale.language))) {
                val result = try {
                    engine.setLanguage(candidate)
                } catch (error: Exception) {
                    TextToSpeech.LANG_NOT_SUPPORTED
                }
                if (result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    return true
                }
            }
            return false
        }

        /** Real model decisions. Anything else means no decision was received. */
        private val DECISIONS = setOf("BUY", "SELL")

        // The activity lines are spoken in the language picked in Settings →
        // Audio settings. They never replace a signal sentence, they are only
        // what the widget says about what it can see on screen.
        private fun lineNoChart(language: String): String = when (normalizeVoiceLanguage(language)) {
            "bn" -> "আমি কোনো ট্রেডিং চার্ট দেখতে পাচ্ছি না। আগে একটি চার্ট ওপেন করুন।"
            "ur" -> "مجھے ابھی کوئی ٹریڈنگ چارٹ نظر نہیں آ رہا۔ چارٹ کھول لیں تو مجھے بتائیں۔"
            "hi" -> "मुझे अभी कोई ट्रेडिंग चार्ट नहीं दिख रहा। चार्ट खोलें तो मुझे बताएं।"
            "es" -> "Ahora mismo no veo ningún gráfico de trading. Abre un gráfico y avísame."
            "zh" -> "我现在看不到交易图表。打开图表后告诉我。"
            else -> "I can't see a trading chart right now. Open a chart and I will read it."
        }

        private fun lineChartSeen(language: String, asset: String): String =
            when (normalizeVoiceLanguage(language)) {
                "bn" -> "আমি এখন $asset চার্ট দেখতে পাচ্ছি।"
                "ur" -> "مجھے ابھی $asset کا چارٹ نظر آ رہا ہے۔"
                "hi" -> "मुझे अभी $asset का चार्ट दिख रहा है।"
                "es" -> "Ahora veo el gráfico de $asset."
                "zh" -> "我现在能看到 $asset 的图表。"
                else -> "I can see the $asset chart now."
            }

        private fun lineOpenChart(language: String): String =
            when (normalizeVoiceLanguage(language)) {
                "bn" -> "আমি কোনো ট্রেডিং চার্ট দেখতে পাচ্ছি না। আগে একটি চার্ট ওপেন করুন।"
                "ur" -> "پہلے ٹریڈنگ چارٹ کھولیں، پھر دوبارہ دبائیں۔"
                "hi" -> "पहले ट्रेडिंग चार्ट खोलें, फिर दोबारा दबाएं।"
                "es" -> "Abre un gráfico de trading primero y vuelve a intentarlo."
                "zh" -> "请先打开交易图表，然后再点一次。"
                else -> "Please open a trading chart first, then tap again."
            }

        /** Sample sentence spoken when the language is changed or tested. */
        fun voiceTestLine(language: String?): String =
            when (normalizeVoiceLanguage(language)) {
                "bn" -> "ভয়েস অ্যালার্ট চালু আছে। আমি এখন আপনার চার্ট পড়তে প্রস্তুত।"
                "ur" -> "وائس الرٹ چالو ہے۔ میں آپ کا چارٹ پڑھنے کے لیے تیار ہوں۔"
                "hi" -> "वॉइस अलर्ट चालू है। मैं आपका चार्ट पढ़ने के लिए तैयार हूं।"
                "es" -> "Las alertas de voz funcionan. Estoy listo para leer tu gráfico."
                "zh" -> "语音提醒已开启。我已准备好读取您的图表。"
                else -> "Voice alerts are working. I am ready to read your chart."
            }

        /** BUY/SELL are said as words, so no voice spells them letter by letter. */
        private fun spokenDirection(language: String, signal: String): String {
            val sell = signal.equals("SELL", ignoreCase = true)
            return when (normalizeVoiceLanguage(language)) {
                "bn" -> if (sell) "সেল" else "বাই"
                "ur" -> if (sell) "سیل" else "بائ"
                "hi" -> if (sell) "सेल" else "बाय"
                "es" -> if (sell) "venta" else "compra"
                "zh" -> if (sell) "卖出" else "买入"
                else -> if (sell) "Sell" else "Buy"
            }
        }

        /** Says the entry has opened, in the picked language. */
        private fun lineEntryNow(language: String): String =
            when (normalizeVoiceLanguage(language)) {
                "bn" -> "এন্ট্রি এখন।"
                "ur" -> "ابھی انٹری کریں۔"
                "hi" -> "अभी एंट्री करें।"
                "es" -> "Entra ahora."
                "zh" -> "现在进场。"
                else -> "Enter now."
            }
        /** Badge and confidence-bar colours for the two allowed directions. */
        private val SIGNAL_BUY_COLOR = Color.rgb(0x16, 0xA3, 0x4A)
        private val SIGNAL_SELL_COLOR = Color.rgb(0xDC, 0x26, 0x26)
        // Colour.rgb keeps these inside the Int range; a plain 0xFF... literal
        // above Int.MAX does not compile. The collapsed widget is a dark tile,
        // so the neutral labels are light green instead of blue.
        private val BUBBLE_ACCENT = Color.rgb(0x86, 0xEF, 0xAC)
        private val BUBBLE_MUTED = Color.rgb(0xA7, 0xF3, 0xD0)
        private const val SCAN_SWEEP_MS = 1100L
        private const val SCAN_STATE_BUSY = "SCANNING"
        private const val SCAN_STATE_FAILED = "ERROR"

        private const val CHANNEL_ID = "trading_overlay_channel"
        private const val NOTIFICATION_ID = 4310

        /**
         * The chart is read in the background so a tap can answer instantly, but
         * only a tap ever shows a signal; background results just fill the cache.
         */
        private const val ANALYSIS_INTERVAL_MS = 5_000L
        /**
         * A scan takes several seconds to reach the model and answer, so the
         * silent loop starts one this long before the candle open it is aiming at.
         */
        private const val CANDLE_SCAN_LEAD_MS = 12_000L
        private val CANDLE_PERIOD_SECONDS = mapOf(
            "5S" to 5L,
            "15S" to 15L,
            "30S" to 30L,
            "1M" to 60L,
            "2M" to 120L,
            "5M" to 300L,
            "15M" to 900L,
            "30M" to 1_800L,
            "1H" to 3_600L,
            "4H" to 14_400L,
        )
        /** An answer this fresh is delivered on tap without another scan. */
        private const val CACHE_FRESH_MS = 20_000L
        /**
         * A directional call lives until its entry window closes, not until the
         * cache looks old: a next-candle signal made 40 s before the open is
         * still the call for that open, and rescanning it would only add latency.
         */
        private const val CACHED_SIGNAL_MAX_AGE_MS = 45_000L

        /**
         * One signal per trade, not one per tap. After a BUY or SELL is delivered
         * the widget refuses the next trade until that expiry (plus a small
         * buffer) has finished, because a tap 20 s later only re-enters the same
         * setup that is already running.
         */
        private const val SIGNAL_COOLDOWN_BUFFER_MS = 15_000L
        private const val SIGNAL_COOLDOWN_MIN_MS = 75_000L
        private const val CAPTURE_DELAY_MS = 200L
        // A live clip, not a still: the model has to see the candle move. Three
        // frames already show momentum and cut the upload that used to push the
        // signal past the candle open.
        private const val LIVE_FRAME_COUNT = 3
        private const val LIVE_FRAME_GAP_MS = 300L
        private const val LIVE_ROUNDS = 3
        private const val LIVE_ROUND_GAP_MS = 450L
        private const val MAX_CAPTURE_WIDTH = 800
        private const val JPEG_QUALITY = 72
        private const val MAX_FRAME_ATTEMPTS = 8
        private const val FRAME_RETRY_MS = 150L
        // A frame this dark is the mirror surface, never the chart.
        private const val MIN_FRAME_MEAN_LUMA = 10.0
        private const val MIN_FRAME_BRIGHT_RATIO = 0.05

        @Volatile
        var isRunning: Boolean = false
            private set

        fun normalizeMode(value: String?): String =
            if (value?.trim()?.uppercase(Locale.US) == MODE_FOREX) MODE_FOREX else MODE_BINARY
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var bubbleView: View? = null
    private var expandedView: View? = null
    private var dragHandle: View? = null
    private var bubbleMode: TextView? = null
    private var bubbleSignal: TextView? = null
    private var bubbleLogo: ImageView? = null
    private var bubbleTimerGroup: LinearLayout? = null
    private var bubblePhase: TextView? = null
    private var bubbleTimer: TextView? = null
    private var bubbleConfidence: TextView? = null
    /** Confidence of the live call, shown on the collapsed tile as well. */
    private var currentConfidence: Int? = null
    private var signalBadge: TextView? = null
    private var modeBadge: TextView? = null
    private var confidenceText: TextView? = null
    private var confidenceBar: ProgressBar? = null
    private var assetText: TextView? = null
    private var candleText: TextView? = null
    private var timingText: TextView? = null
    private var levelsText: TextView? = null
    private var reasonText: TextView? = null
    private var voiceText: TextView? = null
    private var statusText: TextView? = null
    private var deliverButton: TextView? = null
    private var analyzeButton: TextView? = null
    private var expandButton: TextView? = null
    private var showLessButton: TextView? = null
    private var scanLine: View? = null
    private var hideOverlayForCapture = false
    private var scanAnimator: ValueAnimator? = null
    private var expanded = false

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val liveFrames = mutableListOf<String>()
    private var liveMisses = 0
    private var liveRound = 0
    private var projectionCallback: MediaProjection.Callback? = null

    private val handler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private var analyzing = false
    /** A tap asked for this scan: render it and speak when it lands. */
    @Volatile
    private var deliverWhenReady = false
    /** A manual Rescan/analyze asked for this scan: render it, quietly. */
    @Volatile
    private var showWhenReady = false
    private var serverUrl: String = ""
    private var userToken: String = ""

    private var mode: String = MODE_BINARY
    private var voiceEnabled = true
    /** Latest background answer, shown only when the trader taps for it. */
    private var cachedAnalysis: JSONObject? = null
    private var cachedAt = 0L
    /** A delivered BUY/SELL keeps the widget in cooldown until this moment. */
    private var signalCooldownUntil = 0L
    private var lastDeliveredSignal = ""
    /** The last BUY/SELL card, re-shown during cooldown so a tap never returns WAIT. */
    private var lastDeliveredAnalysis: JSONObject? = null
    /** Ticks the entry countdown, then the expiry countdown, over the widget. */
    private var tradeCountdown: Runnable? = null
    /** When the next scan must start to land on a candle open (0 = none). */
    private var alignedScanAt = 0L
    /** When this scan's capture began, so its share of the latency is logged. */
    @Volatile
    private var scanStartedAt = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    /** Language the live engine speaks; empty when the picked one is unknown. */
    private var appliedTtsLanguage = ""
    private var pendingSpeech: String? = null
    /** True while the last scan saw a readable chart, so only a change is spoken. */
    private var chartVisible = false
    private var announcedAsset = ""
    /** Holds the first tap briefly so a second tap can open the full card. */
    private var lastBubbleTapAt = 0L
    private val singleTapAction = Runnable { deliverSignal() }

    /**
     * Silent background analysis loop that keeps the cache warm. A signal names
     * the next candle it is for, so the loop sleeps until 12 s before that open
     * and captures then: the answer lands on the open instead of mid-candle.
     */
    private val analysisLoop = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val wait = alignedScanAt - System.currentTimeMillis()
            if (alignedScanAt > 0L && wait > 500L) {
                handler.postDelayed(this, wait)
                return
            }
            alignedScanAt = 0L
            if (analyzing) {
                handler.postDelayed(this, 2_000L)
                return
            }
            captureAndAnalyze()
            handler.postDelayed(this, ANALYSIS_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        serverUrl = loadServerUrl()
        userToken = loadUserToken()
        mode = normalizeMode(
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_MODE, MODE_BINARY),
        )
        voiceEnabled = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_VOICE, true)
        createNotificationChannel()
        initTts()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)

            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }

            ACTION_ANALYZE -> {
                // A manual scan from the app: one chart read, one result.
                if (isRunning) {
                    showWhenReady = true
                    clearSignalCard()
                    if (!analyzing) captureAndAnalyze()
                }
            }

            ACTION_DELIVER -> if (isRunning) deliverSignal()

            ACTION_SET_MODE -> {
                val next = normalizeMode(intent.getStringExtra(EXTRA_MODE))
                if (next != mode) {
                    mode = next
                    forgetCachedSignal()
                    persistMode(mode)
                    applyModeBadge()
                    clearSignalCard()
                    updateStatus("${modeLabel()} mode · tap Get signal for one live signal")
                    broadcastState(isRunning)
                    startBackgroundAnalysis(0L)
                }
            }

            ACTION_SET_VOICE -> {
                voiceEnabled = intent.getBooleanExtra(EXTRA_VOICE_ENABLED, voiceEnabled)
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_VOICE, voiceEnabled)
                    .apply()
                updateStatus(if (voiceEnabled) "Voice alerts on" else "Voice alerts off")
            }

            ACTION_SET_TRADE_SETTINGS -> {
                // Settings are mirrored on every app open: never wipe a signal
                // the trader is still reading, but re-read the chart with them.
                forgetCachedSignal()
                updateStatus("${modeLabel()} mode · trade settings updated")
                startBackgroundAnalysis(0L)
            }

            ACTION_UPDATE_SERVER -> {
                intent.getStringExtra(EXTRA_SERVER_URL)?.let {
                    serverUrl = it
                    updateStatus("Server updated")
                }
                intent.getStringExtra(EXTRA_USER_TOKEN)?.let { userToken = it }
            }

            ACTION_SET_VOICE_LANGUAGE -> {
                val language = normalizeVoiceLanguage(intent.getStringExtra(EXTRA_VOICE_LANGUAGE))
                applyVoiceLanguage(language)
                speak(voiceTestLine(language))
            }

            else -> {
                if (!isRunning) stopSelf()
            }
        }
        return START_STICKY
    }

    private fun handleStart(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        intent.getStringExtra(EXTRA_SERVER_URL)?.takeIf { it.isNotBlank() }?.let { serverUrl = it }
        intent.getStringExtra(EXTRA_USER_TOKEN)?.takeIf { it.isNotBlank() }?.let { userToken = it }
        intent.getStringExtra(EXTRA_MODE)?.let {
            mode = normalizeMode(it)
            persistMode(mode)
        }
        if (intent.hasExtra(EXTRA_VOICE_ENABLED)) {
            voiceEnabled = intent.getBooleanExtra(EXTRA_VOICE_ENABLED, voiceEnabled)
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VOICE, voiceEnabled)
                .apply()
        }

        if (resultData == null || resultCode == 0) {
            broadcastError("Screen capture permission was not granted")
            stopSelf()
            return
        }

        if (isRunning) {
            // Already showing the widget: just refresh the capture session.
            return
        }

        startForegroundNotification()

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                broadcastError("Android refused the screen capture session")
                stopEverything()
                return
            }
            mediaProjection = projection
            registerProjectionCallback(projection)
            createVirtualDisplay(projection)
            showOverlay()
            isRunning = true
            broadcastState(true)
            applyModeBadge()
            updateStatus("${modeLabel()} mode · tap the bubble for one live signal")
            // The widget speaks the moment it is switched on, before any scan.
            announceStartState()
            // Warm the cache immediately so the first tap is already instant.
            startBackgroundAnalysis(900L)
        } catch (error: Exception) {
            Log.e(TAG, "Could not start screen capture", error)
            broadcastError("Could not start screen capture: ${error.message}")
            stopEverything()
        }
    }

    private fun registerProjectionCallback(projection: MediaProjection) {
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                handler.post {
                    if (isRunning) broadcastError("Screen capture stopped")
                    stopEverything()
                }
            }
        }
        projectionCallback = callback
        projection.registerCallback(callback, handler)
    }

    private fun createVirtualDisplay(projection: MediaProjection) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "ai-trading-capture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )
    }

    // ---------------------------------------------------------------- overlay

    private fun showOverlay() {
        if (overlayView != null) return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_widget, null)
        overlayView = view
        bubbleView = view.findViewById(R.id.bubble_view)
        expandedView = view.findViewById(R.id.expanded_view)
        dragHandle = view.findViewById(R.id.drag_handle)
        bubbleMode = view.findViewById(R.id.bubble_mode)
        bubbleSignal = view.findViewById(R.id.bubble_signal)
        bubbleLogo = view.findViewById(R.id.bubble_logo)
        bubbleTimerGroup = view.findViewById(R.id.bubble_timer_group)
        bubblePhase = view.findViewById(R.id.bubble_phase)
        bubbleTimer = view.findViewById(R.id.bubble_timer)
        bubbleConfidence = view.findViewById(R.id.bubble_confidence)
        signalBadge = view.findViewById(R.id.signal_badge)
        modeBadge = view.findViewById(R.id.mode_badge)
        confidenceText = view.findViewById(R.id.confidence_text)
        confidenceBar = view.findViewById(R.id.confidence_bar)
        assetText = view.findViewById(R.id.asset_text)
        candleText = view.findViewById(R.id.candle_text)
        timingText = view.findViewById(R.id.timing_text)
        levelsText = view.findViewById(R.id.levels_text)
        reasonText = view.findViewById(R.id.reason_text)
        voiceText = view.findViewById(R.id.voice_text)
        statusText = view.findViewById(R.id.status_text)
        deliverButton = view.findViewById(R.id.deliver_button)
        analyzeButton = view.findViewById(R.id.analyze_button)
        expandButton = view.findViewById(R.id.expand_button)
        showLessButton = view.findViewById(R.id.show_less_button)
        scanLine = view.findViewById(R.id.scan_line)
        expanded = false

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }

        attachDragHandler(dragHandle, params, null)
        attachDragHandler(bubbleView, params) { onBubbleTap() }
        attachActions(view)
        applyModeBadge()
        clearSignalCard()
        updateStatus("Tap Get signal for one live signal.")

        try {
            windowManager.addView(view, params)
        } catch (error: Exception) {
            Log.e(TAG, "Could not add the overlay view", error)
            broadcastError("Could not draw the overlay. Check the draw-over-apps permission.")
            stopEverything()
        }
    }

    /**
     * Drags a view, and optionally reports a tap (press + release without real
     * movement) so the compact bubble can deliver a signal on a single tap.
     */
    private fun attachDragHandler(
        target: View?,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)?,
    ) {
        val handle = target ?: return
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > 8f || abs(dy) > 8f) moved = true
                    if (moved) {
                        params.x = startX + dx.roundToInt()
                        params.y = startY + dy.roundToInt()
                        overlayView?.let { view ->
                            try {
                                windowManager.updateViewLayout(view, params)
                            } catch (ignored: IllegalArgumentException) {
                                // View was removed while dragging.
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap?.invoke()
                    true
                }

                else -> false
            }
        }
    }

    /**
     * One tap asks for a signal, two taps open the full card. The first tap is
     * held for a moment so the second one can cancel it.
     */
    private fun onBubbleTap() {
        val now = SystemClock.uptimeMillis()
        if (now - lastBubbleTapAt <= DOUBLE_TAP_MS && lastBubbleTapAt > 0L) {
            handler.removeCallbacks(singleTapAction)
            lastBubbleTapAt = 0L
            setExpanded(true)
            return
        }
        lastBubbleTapAt = now
        handler.postDelayed(singleTapAction, SINGLE_TAP_DELAY_MS)
    }

    private fun attachActions(view: View) {
        deliverButton?.setOnClickListener { deliverSignal() }
        analyzeButton?.setOnClickListener {
            // Rescan is manual too: one chart read, one result. It still cannot
            // hand out a second trade while the last one is open.
            if (showCooldownIfActive()) return@setOnClickListener
            showWhenReady = true
            clearSignalCard()
            if (!analyzing) captureAndAnalyze()
        }
        expandButton?.setOnClickListener { setExpanded(true) }
        showLessButton?.setOnClickListener { setExpanded(false) }
        view.findViewById<TextView>(R.id.stop_button)?.setOnClickListener { stopEverything() }
    }

    /** Switches between the compact circle and the full signal card. */
    private fun setExpanded(expand: Boolean) {
        if (expanded == expand) return
        expanded = expand

        val show = if (expand) expandedView else bubbleView
        val hide = if (expand) bubbleView else expandedView
        if (show == null || hide == null) return

        show.visibility = View.VISIBLE
        show.alpha = 0f
        show.scaleX = 0.94f
        show.scaleY = 0.94f
        show.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()

        hide.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(110).withEndAction {
            hide.visibility = View.GONE
            hide.alpha = 1f
            hide.scaleX = 1f
            hide.scaleY = 1f
        }.start()
    }

    private fun setActionsEnabled(enabled: Boolean) {
        handler.post {
            deliverButton?.isEnabled = enabled
            analyzeButton?.isEnabled = enabled
        }
    }

    private fun applySignalBadge(badge: TextView?, signal: String, confidence: Int? = null) {
        if (badge == null) return
        val percent = confidence?.coerceIn(0, 100)
        when (signal) {
            "BUY" -> {
                badge.text = if (percent != null) "BUY $percent%" else "BUY"
                badge.setBackgroundResource(R.drawable.signal_buy)
            }

            "SELL" -> {
                badge.text = if (percent != null) "SELL $percent%" else "SELL"
                badge.setBackgroundResource(R.drawable.signal_sell)
            }

            SCAN_STATE_BUSY -> {
                badge.text = "…"
                badge.setBackgroundResource(R.drawable.signal_scan)
            }

            SCAN_STATE_FAILED -> {
                badge.text = "!"
                badge.setBackgroundResource(R.drawable.signal_scan)
            }

            else -> {
                // No decision has been received yet: show nothing at all.
                badge.text = ""
                badge.setBackgroundResource(R.drawable.signal_scan)
            }
        }
    }

    /**
     * Clears every value so the card shows no BUY or SELL until a real answer
     * has arrived from the server.
     */
    private fun clearSignalCard() {
        handler.post {
            stopTradeCountdown()
            applySignalBadge(bubbleSignal, "")
            applySignalBadge(signalBadge, "")
            confidenceText?.text = ""
            confidenceBar?.progress = 0
            currentConfidence = null
            showBubbleConfidence(null)
            assetText?.text = ""
            candleText?.text = ""
            timingText?.text = ""
            levelsText?.text = ""
            reasonText?.text = ""
            voiceText?.text = ""
            applySignalTheme("")
            updateBubbleIdle()
        }
    }

    /**
     * Tints the floating widget by the decision: green for BUY, red for SELL,
     * neutral white otherwise, so the state is readable without opening the card.
     */
    private fun applySignalTheme(signal: String) {
        handler.post {
            when (signal) {
                "BUY" -> {
                    bubbleView?.setBackgroundResource(R.drawable.overlay_bubble_buy)
                    expandedView?.setBackgroundResource(R.drawable.overlay_card_buy)
                    toneBubbleText(Color.WHITE)
                }

                "SELL" -> {
                    bubbleView?.setBackgroundResource(R.drawable.overlay_bubble_sell)
                    expandedView?.setBackgroundResource(R.drawable.overlay_card_sell)
                    toneBubbleText(Color.WHITE)
                }

                else -> {
                    bubbleView?.setBackgroundResource(R.drawable.overlay_bubble)
                    expandedView?.setBackgroundResource(R.drawable.overlay_card)
                    toneBubbleText(BUBBLE_ACCENT)
                }
            }
        }
    }

    private fun toneBubbleText(accent: Int) {
        val muted = if (accent == Color.WHITE) Color.WHITE else BUBBLE_MUTED
        bubbleMode?.setTextColor(accent)
        expandButton?.setTextColor(muted)
    }

    /** Cyber-style sweep: a neon line runs down the widget while one scan runs. */
    private fun startScanEffect() {
        handler.post {
            val line = scanLine ?: return@post
            val root = overlayView ?: return@post
            line.visibility = View.VISIBLE
            line.alpha = 1f
            line.translationY = 0f
            root.post {
                val travel = (root.height - line.height).coerceAtLeast(1).toFloat()
                scanAnimator?.cancel()
                scanAnimator = ValueAnimator.ofFloat(0f, travel).apply {
                    duration = SCAN_SWEEP_MS
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.RESTART
                    interpolator = LinearInterpolator()
                    addUpdateListener { line.translationY = it.animatedValue as Float }
                    start()
                }
            }
        }
    }

    private fun stopScanEffect() {
        handler.post {
            scanAnimator?.cancel()
            scanAnimator = null
            scanLine?.let { line ->
                line.visibility = View.GONE
                line.translationY = 0f
            }
        }
    }

    /** Marks that one scan is in flight, without inventing any signal value. */
    private fun showScanningState() {
        handler.post {
            applySignalBadge(bubbleSignal, SCAN_STATE_BUSY)
            applySignalBadge(signalBadge, SCAN_STATE_BUSY)
            confidenceText?.text = ""
            confidenceBar?.progress = 0
            currentConfidence = null
            showBubbleConfidence(null)
            reasonText?.text = ""
            voiceText?.text = ""
            statusText?.text = "Scanning…"
            applySignalTheme(SCAN_STATE_BUSY)
            updateBubbleSignal()
            startScanEffect()
        }
    }

    /**
     * A scan that could not be completed must not look like a signal, so it
     * replaces the badge and states the reason on the card.
     */
    private fun showScanFailure(message: String) {
        handler.post {
            stopScanEffect()
            applySignalTheme("")
            applySignalBadge(bubbleSignal, SCAN_STATE_FAILED)
            updateBubbleSignal()
            applySignalBadge(signalBadge, SCAN_STATE_FAILED)
            confidenceText?.text = ""
            confidenceBar?.progress = 0
            currentConfidence = null
            showBubbleConfidence(null)
            reasonText?.text = message
            voiceText?.text = ""
            statusText?.text = message
        }
    }

    private fun applyModeBadge() {
        handler.post {
            val label = modeLabel()
            modeBadge?.text = label
            bubbleMode?.text = label
        }
    }

    private fun modeLabel(): String = if (mode == MODE_FOREX) "FX" else "BIN"

    private fun updateStatus(message: String) {
        handler.post { statusText?.text = message }
    }

    /** Renders the full structured card. Speaks only when `speak` is true. */
    private fun renderAnalysis(analysis: JSONObject, speak: Boolean, preface: String? = null) {
        handler.post {
            val signal = analysis.optString("signal").uppercase(Locale.US)
            val hasDecision = signal in DECISIONS
            // The server only returns BUY or SELL; clamp anyway so the card and
            // the progress bar can never show an impossible percentage.
            val confidence = analysis.optInt("confidence", 0).coerceIn(0, 100)
            val resolvedMode = if (analysis.optString("mode", mode).uppercase(Locale.US) == MODE_FOREX) {
                MODE_FOREX
            } else {
                MODE_BINARY
            }

            stopScanEffect()
            stopTradeCountdown()
            applySignalTheme(signal)
            applySignalBadge(bubbleSignal, signal, if (hasDecision) confidence else null)
            currentConfidence = if (hasDecision) confidence else null
            showBubbleConfidence(currentConfidence)
            updateBubbleSignal()
            applySignalBadge(signalBadge, signal, if (hasDecision) confidence else null)

            confidenceText?.text = if (hasDecision) "$confidence%" else ""
            confidenceText?.setTextColor(if (signal == "SELL") SIGNAL_SELL_COLOR else SIGNAL_BUY_COLOR)
            confidenceBar?.progress = if (hasDecision) confidence else 0
            confidenceBar?.progressTintList = android.content.res.ColorStateList.valueOf(
                if (signal == "SELL") SIGNAL_SELL_COLOR else SIGNAL_BUY_COLOR,
            )
            assetText?.text = "${if (resolvedMode == MODE_FOREX) "Forex" else "Binary"} · ${analysis.optString("asset", "—")}"
            candleText?.text = "Candle: " + when (analysis.optString("candle_entry")) {
                "RUNNING_CANDLE" -> "Running Candle"
                "NEXT_CANDLE" -> "Next Candle"
                else -> "—"
            }

            if (resolvedMode == MODE_FOREX) {
                val grade = analysis.optString("setup_grade", "—").ifBlank { "—" }
                val market = analysis.optString("market_type", "—").ifBlank { "—" }
                val expiry = analysis.optString("expiry_label").ifBlank {
                    "${analysis.optInt("duration_seconds", 900)}s"
                }
                timingText?.text =
                    "Timeframe: ${analysis.optString("timeframe", "—")} · Expiry $expiry · " +
                        "Grade $grade · $market"
                levelsText?.text = buildString {
                    append("Entry ").append(analysis.optString("entry_price", "—"))
                    append("  ·  SL ").append(analysis.optString("stop_loss", "—"))
                    append("  ·  TP ").append(analysis.optString("take_profit", "—"))
                }
            } else {
                val seconds = analysis.optInt("duration_seconds", 60)
                val expiry = analysis.optString("expiry_label").ifBlank { "${seconds}s" }
                val grade = analysis.optString("setup_grade", "—").ifBlank { "—" }
                val trend = analysis.optString("trend_bias", "—").ifBlank { "—" }
                val market = analysis.optString("market_type", "—").ifBlank { "—" }
                timingText?.text = "Duration: $expiry  ·  ${analysis.optString("entry_time", "—")}"
                levelsText?.text = "Expiry ${seconds}s · Grade $grade · Trend $trend · $market"
            }

            startTradeCountdown(analysis)

            reasonText?.text = analysis.optString("reason", "")
            voiceText?.text = analysis.optString("voice_summary", "")
            updateStatus(
                "Delivered ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} · ${analysis.optString("mode", mode)}",
            )

            if (speak) {
                // The model writes its summary in English, so every other
                // language is spoken from the structured answer instead.
                val summary = signalSentence(voiceLanguage(), analysis)
                // The chart line comes first, so one tap says which pair is on
                // screen and then what the signal is.
                speak(listOf(preface.orEmpty(), summary).filter { it.isNotBlank() }.joinToString(" "))
            }
        }
    }

    /** Keeps the newest answer for the next tap; the card stays untouched. */
    private fun rememberAnalysis(analysis: JSONObject) {
        cachedAnalysis = analysis
        cachedAt = System.currentTimeMillis()
    }

    private fun forgetCachedSignal() {
        cachedAnalysis = null
        cachedAt = 0L
        alignedScanAt = 0L
    }

    /** Starts (or restarts) the silent loop that keeps the cache warm. */
    private fun startBackgroundAnalysis(delayMs: Long = ANALYSIS_INTERVAL_MS) {
        handler.removeCallbacks(analysisLoop)
        if (!isRunning) return
        handler.postDelayed(analysisLoop, delayMs)
    }

    /**
     * A failed background read stays silent; a failure of the tap the trader
     * made is reported on the card so it can never pass for a trade decision.
     */
    private fun reportFailure(message: String, noChart: Boolean = false) {
        if (noChart) {
            reportNoChart(message)
            return
        }
        if (deliverWhenReady || showWhenReady) {
            broadcastError(message)
            showScanFailure(message)
        } else {
            Log.w(TAG, "Background scan skipped: $message")
        }
    }

    /**
     * A screen without a chart is not a trade. The card explains it instead of
     * showing a blind BUY/SELL, and the voice asks for a chart in the language
     * picked in Audio settings.
     */
    private fun reportNoChart(message: String) {
        val hadChart = chartVisible
        chartVisible = false
        announcedAsset = ""
        if (deliverWhenReady || showWhenReady) {
            broadcastError(message)
            showScanFailure(message)
            speak(lineOpenChart(voiceLanguage()))
        } else {
            Log.i(TAG, "No chart on screen: $message")
            // Said once when the chart goes away, not on every silent scan.
            if (hadChart) speak(lineNoChart(voiceLanguage()))
        }
    }

    // ----------------------------------------------------------------- voice

    /**
     * The sentence a signal is spoken with. English keeps the model's own
     * summary, which reads best there; every other language is built here from
     * the structured answer, because the model always writes that summary in
     * English and mixing it into a Bangla or Urdu sentence made the voice jump
     * between two languages on the same signal.
     */
    private fun signalSentence(language: String, analysis: JSONObject): String {
        val code = normalizeVoiceLanguage(language)
        val modelSummary = analysis.optString("voice_summary").trim()
        if (code == VOICE_LANGUAGE_EN && modelSummary.isNotEmpty()) return modelSummary

        val direction = spokenDirection(code, analysis.optString("signal"))
        val asset = analysis.optString("asset").trim().takeUnless { it == "—" }.orEmpty()
        val confidence = analysis.optInt("confidence", 0).coerceIn(0, 100)
        val head = listOf(direction, asset).filter { it.isNotBlank() }.joinToString(" ")
        val fullStop = when (code) {
            "bn", "hi" -> "।"
            "ur" -> "۔"
            else -> "."
        }
        val confidenceLine = when (code) {
            "bn" -> "কনফিডেন্স $confidence শতাংশ$fullStop"
            "ur" -> "کانفیڈنس $confidence فیصد$fullStop"
            "hi" -> "कॉन्फिडेंस $confidence प्रतिशत$fullStop"
            "es" -> "Confianza $confidence por ciento$fullStop"
            "zh" -> "信心 $confidence%$fullStop"
            else -> "Confidence $confidence percent$fullStop"
        }

        val forex = analysis.optString("mode", mode).uppercase(Locale.US) == MODE_FOREX
        val timingLine = if (forex) {
            val entry = analysis.optString("entry_price").trim()
            val stop = analysis.optString("stop_loss").trim()
            val target = analysis.optString("take_profit").trim()
            val expiry = analysis.optString("expiry_label").ifBlank {
                "${analysis.optInt("duration_seconds", 900)}s"
            }
            when (code) {
                "bn" -> "এন্ট্রি $entry, স্টপ লস $stop, টেক প্রফিট $target, এক্সপায়ারি $expiry$fullStop"
                "ur" -> "انٹری $entry، اسٹاپ لاس $stop، ٹیک پرافٹ $target، میعاد $expiry$fullStop"
                "hi" -> "एंट्री $entry, स्टॉप लॉस $stop, टेक प्रॉफिट $target, एक्सपायरी $expiry$fullStop"
                "es" -> "Entrada $entry, stop loss $stop, objetivo $target, vence en $expiry$fullStop"
                "zh" -> "入场 $entry，止损 $stop，止盈 $target，到期 $expiry$fullStop"
                else -> "Entry $entry, stop loss $stop, take profit $target, expiry $expiry$fullStop"
            }
        } else {
            val expiry = analysis.optString("expiry_label").ifBlank {
                "${analysis.optInt("duration_seconds", 60)}s"
            }
            when (code) {
                "bn" -> "এক্সপায়ারি $expiry$fullStop"
                "ur" -> "میعاد $expiry$fullStop"
                "hi" -> "एक्सपायरी $expiry$fullStop"
                "es" -> "Vence en $expiry$fullStop"
                "zh" -> "到期 $expiry$fullStop"
                else -> "Expiry $expiry$fullStop"
            }
        }
        return listOf("$head$fullStop", confidenceLine, timingLine).joinToString(" ")
    }

    /**
     * Initializes Android text-to-speech on the main thread in the language
     * picked in Settings → Audio settings. Audio attributes use the
     * accessibility usage so the utterance plays even while the overlay is on
     * top of a trading app.
     */
    private fun initTts() {
        if (tts != null) return
        tts = TextToSpeech(applicationContext) { status ->
            handler.post {
                if (status != TextToSpeech.SUCCESS) {
                    ttsReady = false
                    Log.w(TAG, "TextToSpeech init failed with status $status")
                    return@post
                }
                val engine = tts ?: return@post
                val language = voiceLanguage()
                if (applySpokenLanguage(engine, language)) {
                    appliedTtsLanguage = language
                } else {
                    // Say it in the log instead of quietly reading a Bangla
                    // sentence with an English voice.
                    Log.w(TAG, "No installed $language voice; install its text-to-speech data")
                }
                engine.setSpeechRate(1.0f)
                engine.setPitch(1.0f)
                try {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                } catch (ignored: Exception) {
                    // Older engines may not expose audio attributes.
                }
                ttsReady = true
                pendingSpeech?.let { text ->
                    pendingSpeech = null
                    speak(text)
                }
            }
        }
    }

    private fun speak(text: String) {
        if (!voiceEnabled) return
        val message = text.trim()
        if (message.isEmpty()) return
        if (tts == null) initTts()

        val engine = tts
        if (engine == null || !ttsReady) {
            pendingSpeech = message
            return
        }
        // The language can change while the widget runs, so the engine is
        // re-pointed here and not only when the setting is saved.
        val language = voiceLanguage()
        if (appliedTtsLanguage != language && applySpokenLanguage(engine, language)) {
            appliedTtsLanguage = language
        }
        try {
            engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        } catch (error: Exception) {
            Log.w(TAG, "TextToSpeech speak failed", error)
            ttsReady = false
            pendingSpeech = message
        }
    }

    /** The language picked in Settings → Audio settings. */
    private fun voiceLanguage(): String = normalizeVoiceLanguage(
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_VOICE_LANGUAGE, VOICE_LANGUAGE_EN),
    )

    /** Persists the spoken-output language and re-points the live engine at it. */
    private fun applyVoiceLanguage(language: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VOICE_LANGUAGE, language)
            .apply()
        val engine = tts ?: return
        if (!ttsReady) return
        if (applySpokenLanguage(engine, language)) {
            appliedTtsLanguage = language
        } else {
            appliedTtsLanguage = ""
            Log.w(TAG, "No installed $language voice; install its text-to-speech data")
        }
    }

    /**
     * Says what the widget can see the moment it starts: until a scan finds a
     * chart, it has no chart to read.
     */
    private fun announceStartState() {
        chartVisible = false
        announcedAsset = ""
        speak(lineNoChart(voiceLanguage()))
    }

    /**
     * Announcing a chart is separate from announcing a signal: it fires when a
     * chart first appears or when the trader switches to another pair.
     */
    private fun chartAnnouncement(analysis: JSONObject): String? {
        val asset = analysis.optString("asset").trim()
        if (asset.isEmpty() || asset == "—") return null
        val changed = !chartVisible || !asset.equals(announcedAsset, ignoreCase = true)
        chartVisible = true
        if (!changed) return null
        announcedAsset = asset
        return lineChartSeen(voiceLanguage(), asset)
    }

    // ------------------------------------------------------------- analysis

    /**
     * One tap, one signal. The background loop has already read the chart, so
     * the tap normally delivers that answer at once; only a stale cache makes it
     * capture a fresh screenshot first. Nothing shows a signal on its own.
     */
    private fun deliverSignal() {
        if (!isRunning) return

        if (showCooldownIfActive()) return

        val cached = cachedAnalysis
        val cachedAge = System.currentTimeMillis() - cachedAt
        val cachedSignal = cached?.optString("signal")?.uppercase(Locale.US)
        val cachedDirectional = cachedSignal == "BUY" || cachedSignal == "SELL"
        val cachedFresh = cached != null &&
            (cachedAge < CACHE_FRESH_MS || (cachedDirectional && cachedAge < CACHED_SIGNAL_MAX_AGE_MS))
        if (cached != null && cachedFresh && !entryIsLate(cached)) {
            renderAnalysis(cached, speak = true)
            broadcastAnalysis(cached)
            noteDeliveredSignal(cached)
            updateStatus("Signal delivered · ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())}")
            return
        }
        // A cached call whose own entry window has closed is no longer a signal:
        // showing it now is exactly the late entry that loses the expiry.
        if (cached != null && cachedFresh) forgetCachedSignal()

        deliverWhenReady = true
        clearSignalCard()
        updateStatus("Scanning…")
        // A background scan may be in flight: its answer is this tap's signal.
        if (!analyzing) captureAndAnalyze()
    }

    /**
     * A new trade may not start while the previous one is still running. Tapping
     * Get signal inside that window shows the cooldown card instead of entering
     * the same setup again, which is what turned one bad read into eleven trades.
     */
    private fun showCooldownIfActive(): Boolean {
        val remaining = signalCooldownUntil - System.currentTimeMillis()
        if (remaining <= 0L) return false

        // A tap must always answer BUY or SELL, so the cooldown card repeats the
        // last delivered direction with a cooldown note instead of a fake WAIT.
        val secondsLeft = ((remaining + 999) / 1000).toInt()
        val previous = lastDeliveredAnalysis ?: return false
        val analysis = JSONObject(previous.toString())
        val direction = analysis.optString("signal").uppercase(Locale.US)
        if (direction != "BUY" && direction != "SELL") return false

        val confidence = analysis.optInt("confidence", 0).coerceIn(0, 100)
        analysis.put("confidence", confidence)
        // The entry clock is kept so the widget can keep counting this trade
        // down while it refuses a second one.
        analysis.put(
            "reason",
            (
                "Cooldown ${secondsLeft}s: the last $direction trade is still open. " +
                    analysis.optString("reason", "")
                ).trim().take(260),
        )
        analysis.put(
            "voice_summary",
            "$direction, $confidence percent. Cooldown, $secondsLeft seconds left on the last trade.",
        )

        renderAnalysis(analysis, speak = true)
        broadcastAnalysis(analysis)
        return true
    }

    /** Starts the no-new-trade window once a directional signal is delivered. */
    private fun noteDeliveredSignal(analysis: JSONObject) {
        val signal = analysis.optString("signal").uppercase(Locale.US)
        if (signal != "BUY" && signal != "SELL") return

        // Forex expiries run up to four hours, binary up to five minutes.
        val seconds = analysis.optInt("duration_seconds", 60)
            .coerceIn(15, if (mode == MODE_FOREX) 14_400 else 300)
        val now = System.currentTimeMillis()
        // The trade runs from its entry, not from the tap: a next-candle call
        // delivered a minute early still owns the minute after that open.
        val entryAt = analysis.optLong("_entry_at", 0L).coerceAtLeast(now)
        signalCooldownUntil = maxOf(
            now + SIGNAL_COOLDOWN_MIN_MS,
            entryAt + seconds * 1000L + SIGNAL_COOLDOWN_BUFFER_MS,
        )
        lastDeliveredSignal = signal
        lastDeliveredAnalysis = JSONObject(analysis.toString())
        // The cached answer was just traded: a new tap must read the chart again.
        forgetCachedSignal()
    }

    /**
     * The model reports the candle clock with the signal. Stamping absolute entry
     * times here means a countdown still works after the answer was cached, and
     * a call whose open already passed can be told apart from a live one.
     */
    private fun stampEntryWindow(analysis: JSONObject) {
        val signal = analysis.optString("signal").uppercase(Locale.US)
        if (signal != "BUY" && signal != "SELL") return

        val reported = analysis.optInt("next_candle_seconds", 0)
        val nextCandle = secondsToNextCandleOpen(analysis)
        val window = analysis.optInt("entry_window_seconds", 5).coerceIn(1, 120)
        val entryAt = System.currentTimeMillis() + nextCandle * 1000L
        analysis.put("_entry_at", entryAt)
        analysis.put("_entry_until", entryAt + window * 1000L)
        Log.i(
            TAG,
            "Entry clock: model=${reported}s used=${nextCandle}s window=${window}s " +
                "timeframe=${analysis.optString("chart_timeframe", "—")} entry=${analysis.optString("candle_entry", "—")}",
        )
    }

    /**
     * Seconds until the next candle opens. The model reads the chart's candle
     * timer; when it reports nothing, broker candles are aligned to the clock,
     * so the chart timeframe gives the same countdown instead of leaving the
     * card with no entry time at all.
     */
    private fun secondsToNextCandleOpen(analysis: JSONObject): Int {
        val reported = analysis.optInt("next_candle_seconds", 0)
        if (reported in 1..900) return reported
        if (analysis.optString("candle_entry").uppercase(Locale.US) != "NEXT_CANDLE") return 0

        val timeframe = analysis.optString("chart_timeframe").uppercase(Locale.US)
        val period = CANDLE_PERIOD_SECONDS[timeframe] ?: 60L
        val nowSeconds = System.currentTimeMillis() / 1000L
        return (period - nowSeconds % period).toInt().coerceIn(1, period.toInt())
    }

    /** Asks the silent loop to begin a scan just before the candle this call targets. */
    private fun scheduleCandleAlignedScan(analysis: JSONObject) {
        if (mode == MODE_FOREX) return
        val signal = analysis.optString("signal").uppercase(Locale.US)
        if (signal != "BUY" && signal != "SELL") return
        if (analysis.optString("candle_entry").uppercase(Locale.US) != "NEXT_CANDLE") return

        val entryAt = analysis.optLong("_entry_at", 0L)
        if (entryAt <= 0L) return
        val target = entryAt - CANDLE_SCAN_LEAD_MS
        val now = System.currentTimeMillis()
        if (target <= now + 2_000L) return
        // Never park the whole loop on a far-away candle: the cache would go cold.
        if (target - now > 90_000L) return

        alignedScanAt = target
        Log.i(
            TAG,
            "Candle-aligned scan scheduled in ${(target - now) / 1000}s " +
                "(12s before the open of ${analysis.optString("asset", "—")} next candle)",
        )
    }

    /** True when this signal's entry window is already over. */
    private fun entryIsLate(analysis: JSONObject): Boolean {
        val until = analysis.optLong("_entry_until", 0L)
        return until > 0L && System.currentTimeMillis() > until
    }

    /**
     * A BUY/SELL that missed its candle open keeps its direction and drops to 0%
     * with a stale-window note, so the card never invents a WAIT state.
     */
    private fun markLateEntry(analysis: JSONObject): JSONObject {
        val late = JSONObject(analysis.toString())
        val signal = analysis.optString("signal").uppercase(Locale.US)
        late.put("confidence", 0)
        late.put("setup_grade", "—")
        late.put(
            "reason",
            "Stale $signal: the entry window for this candle has closed. " +
                "Tap Get signal for the fresh candle.",
        )
        late.put(
            "voice_summary",
            "$signal, zero percent. That signal missed its candle. Scan again for the fresh candle.",
        )
        late.put("_entry_at", 0L)
        late.put("_entry_until", 0L)
        return late
    }

    /**
     * Runs the trade clock on the widget: it counts down to the candle open,
     * then counts the expiry down, and finally puts the Liven logo back so the
     * bubble is idle again. The collapsed bubble carries the same clock, because
     * that is all the trader can see over the broker app.
     */
    private fun startTradeCountdown(analysis: JSONObject) {
        stopTradeCountdown()
        if (mode == MODE_FOREX) return
        val signal = analysis.optString("signal").uppercase(Locale.US)
        if (signal != "BUY" && signal != "SELL") return
        val entryAt = analysis.optLong("_entry_at", 0L)
        if (entryAt <= 0L) return

        val seconds = analysis.optInt("duration_seconds", 60).coerceIn(5, 3_600)
        val expiryAt = entryAt + seconds * 1_000L
        val expiry = analysis.optString("expiry_label").ifBlank { "${seconds}s" }
        var entered = System.currentTimeMillis() >= entryAt
        val runnable = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                when {
                    now < entryAt -> {
                        val left = ((entryAt - now + 999) / 1000).toInt().coerceAtLeast(1)
                        updateBubbleTimer("$signal · ENTRY", formatClock(left))
                        timingText?.text = "Entry in ${left}s · $expiry"
                        handler.postDelayed(this, 250L)
                    }

                    now < expiryAt -> {
                        if (!entered) {
                            entered = true
                            speak(lineEntryNow(voiceLanguage()))
                        }
                        val left = ((expiryAt - now + 999) / 1000).toInt().coerceAtLeast(1)
                        updateBubbleTimer("$signal · EXPIRY", formatClock(left))
                        timingText?.text = "Expiry in ${left}s · $expiry"
                        handler.postDelayed(this, 250L)
                    }

                    else -> endTradeCountdown(expiry)
                }
            }
        }
        tradeCountdown = runnable
        handler.post(runnable)
    }

    private fun formatClock(seconds: Int): String =
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)

    /** The trade is over: the bubble goes back to the Liven logo. */
    private fun endTradeCountdown(expiry: String) {
        stopTradeCountdown()
        handler.post {
            bubbleView?.setBackgroundResource(R.drawable.overlay_bubble)
            bubbleMode?.setTextColor(BUBBLE_ACCENT)
            expandButton?.setTextColor(BUBBLE_MUTED)
            applySignalBadge(bubbleSignal, "")
            currentConfidence = null
            showBubbleConfidence(null)
            updateBubbleIdle()
            timingText?.text = "Trade window finished · $expiry"
            updateStatus("Trade window finished · tap for the next signal")
        }
    }

    private fun stopTradeCountdown() {
        tradeCountdown?.let { handler.removeCallbacks(it) }
        tradeCountdown = null
    }

    /** Collapsed bubble: the logo is what an idle widget shows. */
    private fun updateBubbleIdle() {
        bubbleLogo?.visibility = View.VISIBLE
        bubbleSignal?.visibility = View.GONE
        bubbleTimerGroup?.visibility = View.GONE
    }

    /** A delivered call without a live clock still shows its direction. */
    private fun updateBubbleSignal() {
        bubbleLogo?.visibility = View.GONE
        bubbleTimerGroup?.visibility = View.GONE
        bubbleSignal?.visibility = View.VISIBLE
    }

    /** Entry and expiry countdown, readable in the show-less bubble. */
    private fun updateBubbleTimer(phase: String, clock: String) {
        bubbleLogo?.visibility = View.GONE
        bubbleSignal?.visibility = View.GONE
        bubbleTimerGroup?.visibility = View.VISIBLE
        bubblePhase?.text = phase
        bubbleTimer?.text = clock
        // The clock replaces the direction badge, so the confidence is repeated
        // here; otherwise it was only visible after a double tap.
        showBubbleConfidence(currentConfidence)
    }

    /** The percent under the clock of the collapsed tile, when there is a call. */
    private fun showBubbleConfidence(confidence: Int?) {
        val view = bubbleConfidence ?: return
        if (confidence == null) {
            view.text = ""
            view.visibility = View.GONE
        } else {
            view.text = "Confidence $confidence%"
            view.visibility = View.VISIBLE
        }
    }

    private fun captureAndAnalyze() {
        if (analyzing || !isRunning) return
        analyzing = true
        scanStartedAt = System.currentTimeMillis()
        setActionsEnabled(false)
        // Only a tap puts the card into a scanning state; the background loop
        // must never wipe the signal the trader is reading.
        if (deliverWhenReady || showWhenReady) showScanningState()

        if (imageReader == null) {
            reportFailure("Screen capture is not ready. Stop and start the widget again.")
            finishAnalysis()
            return
        }

        // The widget itself is part of the screen, and an expanded card covers most
        // of the candles, so a tapped scan hides it for the frame; otherwise the
        // model reads a white panel instead of the chart and returns a blind guess. A
        // background scan keeps the collapsed bubble visible so nothing blinks.
        val hideForFrame = deliverWhenReady || showWhenReady
        handler.post {
            hideOverlayForCapture = hideForFrame
            if (hideForFrame) overlayView?.visibility = View.INVISIBLE
            handler.postDelayed({ beginLiveCapture() }, CAPTURE_DELAY_MS)
        }
    }

    /**
     * Starts one live capture: a short burst of consecutive frames instead of a
     * single still, so the model can see the newest candle actually moving.
     */
    private fun beginLiveCapture() {
        liveFrames.clear()
        liveMisses = 0
        liveRound = 0
        handler.postDelayed({ captureLiveFrame() }, CAPTURE_DELAY_MS)
    }

    /**
     * Grabs one live frame from MediaProjection. A frame that comes back black or
     * empty is thrown away and asked for again: sending it used to make the model
     * answer "the screenshot is completely black" and return a blind guess. When a
     * whole round of frames is black the mirror surface itself is stale, so the
     * virtual display is rebuilt before the next round.
     */
    private fun captureLiveFrame() {
        if (!isRunning) {
            liveCaptureFailed("Screen capture stopped. Start the widget again.")
            return
        }

        val reader = imageReader
        if (reader == null) {
            liveCaptureFailed("Screen capture is not ready. Stop and start the widget again.")
            return
        }

        var image: android.media.Image? = null
        var bitmap: Bitmap? = null
        try {
            image = reader.acquireLatestImage()
            if (image != null && image.width > 0 && image.height > 0) {
                bitmap = imageToBitmap(image)
            }
        } catch (error: Exception) {
            Log.w(TAG, "Screen capture failed", error)
        } finally {
            image?.close()
        }

        // A sized frame can still be an all-black mirror surface.
        if (bitmap != null && !isFrameReadable(bitmap)) {
            bitmap.recycle()
            bitmap = null
        }

        if (bitmap == null) {
            liveMisses += 1
            if (liveMisses < MAX_FRAME_ATTEMPTS) {
                handler.postDelayed({ captureLiveFrame() }, FRAME_RETRY_MS)
                return
            }

            liveMisses = 0
            liveRound += 1
            if (liveRound >= LIVE_ROUNDS) {
                liveCaptureFailed(
                    "The chart came back black. Keep the chart on screen, turn off any " +
                        "'block screenshots' setting in the broker app, then tap again.",
                )
                return
            }
            rebuildCaptureSurface()
            handler.postDelayed({ captureLiveFrame() }, LIVE_ROUND_GAP_MS)
            return
        }

        liveMisses = 0
        liveFrames.add(bitmapToBase64(bitmap))
        bitmap.recycle()

        if (liveFrames.size >= LIVE_FRAME_COUNT) {
            val clip = liveFrames.toList()
            liveFrames.clear()
            // The clip is captured, so the widget can come back while the model runs.
            showOverlayAfterCapture()
            sendForAnalysis(clip)
            return
        }

        handler.postDelayed({ captureLiveFrame() }, LIVE_FRAME_GAP_MS)
    }

    private fun liveCaptureFailed(message: String) {
        liveFrames.clear()
        showOverlayAfterCapture()
        reportFailure(message, noChart = true)
        finishAnalysis(delivered = false)
    }

    /** A 32x32 luminance sample: the chart is bright, a dead mirror frame is black. */
    private fun isFrameReadable(bitmap: Bitmap): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0) return false

        var sample: Bitmap? = null
        return try {
            sample = Bitmap.createScaledBitmap(bitmap, 32, 32, false)
            val pixels = IntArray(32 * 32)
            sample.getPixels(pixels, 0, 32, 0, 0, 32, 32)

            var lumaSum = 0.0
            var bright = 0
            for (pixel in pixels) {
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val luma = 0.2126 * red + 0.7152 * green + 0.0722 * blue
                lumaSum += luma
                if (luma > 24.0) bright += 1
            }

            val mean = lumaSum / pixels.size
            val brightRatio = bright.toDouble() / pixels.size
            val readable = mean >= MIN_FRAME_MEAN_LUMA && brightRatio >= MIN_FRAME_BRIGHT_RATIO
            if (!readable) {
                Log.w(
                    TAG,
                    "Dropped a black frame (mean luma " +
                        String.format(Locale.US, "%.1f", mean) +
                        ")",
                )
            }
            readable
        } catch (error: Exception) {
            Log.w(TAG, "Could not inspect the captured frame", error)
            // Unreadable inspection must not block a real capture.
            true
        } finally {
            sample?.recycle()
        }
    }

    /** Recreates the mirror display so the next frames are freshly composited. */
    private fun rebuildCaptureSurface() {
        val projection = mediaProjection ?: return
        try {
            virtualDisplay?.release()
        } catch (error: Exception) {
            Log.w(TAG, "Could not release the capture display", error)
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (error: Exception) {
            Log.w(TAG, "Could not close the capture reader", error)
        }
        imageReader = null
        try {
            createVirtualDisplay(projection)
        } catch (error: Exception) {
            Log.w(TAG, "Could not rebuild the capture display", error)
        }
    }

    private fun showOverlayAfterCapture() {
        handler.post {
            if (hideOverlayForCapture) {
                hideOverlayForCapture = false
                overlayView?.visibility = View.VISIBLE
            }
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride

        // copyPixelsFromBuffer copies from the buffer's current position, and a
        // frame that was already touched sits at its end. Without the rewind the
        // copy throws on those frames, the capture never yields a bitmap and the
        // widget keeps the placeholder card instead of a signal.
        buffer.rewind()

        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)

        val cropped = if (paddedWidth != image.width) {
            Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
        } else {
            padded
        }

        if (cropped.width <= MAX_CAPTURE_WIDTH) return cropped

        val ratio = MAX_CAPTURE_WIDTH.toFloat() / cropped.width
        val scaled = Bitmap.createScaledBitmap(
            cropped,
            MAX_CAPTURE_WIDTH,
            (cropped.height * ratio).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled != cropped) cropped.recycle()
        return scaled
    }

    private fun bitmapToBase64(bitmap: Bitmap): String {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
        return Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
    }

    private fun sendForAnalysis(frames: List<String>) {
        val imageBase64 = frames.firstOrNull().orEmpty()
        if (serverUrl.isBlank()) {
            reportFailure("This build has no backend URL. Reinstall the official app.")
            finishAnalysis()
            return
        }
        if (userToken.isBlank()) {
            reportFailure("Your session expired. Open the app and sign in again.")
            finishAnalysis()
            return
        }

        val endpoint = "${serverUrl.trimEnd('/')}/api/analyze-chart"
        val requestMode = mode
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val timezone = TimeZone.getDefault().id

        networkExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                // Send the mode plus the trader's saved preferences so the
                // background scan uses exactly the same threshold, expiry /
                // timeframe and custom strategy as the in-app scan.
                val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val body = JSONObject()
                    .put("imageBase64", imageBase64)
                    .put("currentTime", now)
                    .put("timezone", timezone)
                    .put("mode", requestMode)

                // The whole live clip travels with the scan: the first frame stays
                // in imageBase64 so nothing older breaks, the rest let the model
                // read movement between frames.
                if (frames.size > 1) {
                    val clip = org.json.JSONArray()
                    frames.forEach { clip.put(it) }
                    body.put("frames", clip)
                    body.put("frameIntervalMs", LIVE_FRAME_GAP_MS)
                }

                if (requestMode == MODE_FOREX) {
                    body.put(
                        "min_confidence",
                        prefs.getInt(KEY_FOREX_MIN_CONFIDENCE, 60),
                    )
                    body.put("preferred_timeframe", prefs.getString(KEY_FOREX_TIMEFRAME, "15M"))
                    body.put(
                        "preferred_forex_expiry_seconds",
                        prefs.getInt(KEY_FOREX_EXPIRY, 900),
                    )
                    body.put("user_custom_strategy", prefs.getString(KEY_FOREX_STRATEGY, ""))
                } else {
                    body.put(
                        "min_confidence",
                        prefs.getInt(KEY_BINARY_MIN_CONFIDENCE, 60),
                    )
                    body.put(
                        "preferred_duration_seconds",
                        prefs.getInt(KEY_BINARY_DURATION, 60),
                    )
                    body.put("user_custom_strategy", prefs.getString(KEY_BINARY_STRATEGY, ""))
                }

                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20_000
                    // The backend budget is 70 s (GEMINI_TIMEOUT_MS). A client
                    // timeout of 75 s fired in the same instant as the answer and
                    // showed "timeout" on correct scans, so leave real headroom.
                    readTimeout = 110_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer $userToken")
                }
                connection = conn

                // Split the wait: connect + upload, then server + model, then the
                // response body. The app logs all three with the server numbers.
                val requestStart = System.currentTimeMillis()
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                    writer.flush()
                }
                val uploadedAt = System.currentTimeMillis()

                val status = conn.responseCode
                val answeredAt = System.currentTimeMillis()
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val responseText = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                val readAt = System.currentTimeMillis()

                val uploadMs = uploadedAt - requestStart
                val waitMs = answeredAt - uploadedAt
                val readMs = readAt - answeredAt
                val totalMs = readAt - scanStartedAt
                val captureMs = (requestStart - scanStartedAt).coerceAtLeast(0L)

                if (status !in 200..299) {
                    val payload = runCatching { JSONObject(responseText) }.getOrNull()
                    val message = payload?.optString("error").takeUnless { it.isNullOrBlank() }
                        ?: "Server returned HTTP $status"
                    val code = payload?.optString("code").orEmpty()
                    if (code == "NO_CHART" || code == "CAPTURE_UNREADABLE") {
                        reportNoChart(message)
                    } else {
                        reportFailure(message)
                    }
                    finishAnalysis(delivered = false)
                    return@execute
                }

                val analysis = JSONObject(responseText)
                // The server refuses to turn a screen without a chart into a
                // trade: it answers NO_CHART instead of a blind BUY or SELL.
                if (analysis.optBoolean("no_chart", false)) {
                    reportNoChart(
                        analysis.optString("message").ifBlank {
                            "No trading chart is on screen. Open a chart and scan again."
                        },
                    )
                    finishAnalysis(delivered = false)
                    return@execute
                }
                val decision = analysis.optString("signal").uppercase(Locale.US)
                if (decision !in DECISIONS) {
                    // A 200 without a decision is a failed scan, not a signal.
                    reportFailure("The server returned no signal. Tap to retry.", noChart = true)
                    finishAnalysis(delivered = false)
                    return@execute
                }

                // The model reports the candle clock with the signal, so the
                // entry becomes an absolute time before the answer is cached.
                stampEntryWindow(analysis)
                scheduleCandleAlignedScan(analysis)
                // Says which pair is on screen, once per chart, before the card.
                val chartLine = chartAnnouncement(analysis)

                val serverTimings = analysis.optJSONObject("timings")
                val geminiMs = serverTimings?.optLong("gemini_ms", 0L) ?: 0L
                val serverMs = serverTimings?.optLong("server_ms", 0L) ?: 0L
                Log.i(
                    TAG,
                    "Latency total=${totalMs}ms capture=${captureMs}ms upload=${uploadMs}ms " +
                        "wait=${waitMs}ms read=${readMs}ms gemini=${geminiMs}ms server=${serverMs}ms " +
                        "signal=${analysis.optString("signal")} " +
                        "clock=${analysis.optInt("next_candle_seconds", 0)}s",
                )

                // Every answer warms the cache, but only the scan the trader
                // asked for reaches the card and the voice. A call that already
                // missed its open is stale, not a live BUY.
                val speakNow = deliverWhenReady
                val showNow = speakNow || showWhenReady
                val late = showNow && entryIsLate(analysis)
                if (late) {
                    forgetCachedSignal()
                } else {
                    rememberAnalysis(analysis)
                }
                val display = if (late) markLateEntry(analysis) else analysis
                if (showNow) {
                    renderAnalysis(display, speak = speakNow, preface = chartLine)
                    broadcastAnalysis(display)
                    if (!late) noteDeliveredSignal(display)
                    if (totalMs > 0L) {
                        updateStatus(
                            "Delivered ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} · " +
                                "scan ${formatSeconds(totalMs)}s · model ${formatSeconds(geminiMs)}s",
                        )
                    }
                } else if (chartLine != null) {
                    // The widget runs behind the chart without a tap yet still
                    // reports the new pair as soon as the chart appears.
                    speak(chartLine)
                }
                finishAnalysis(delivered = showNow)
            } catch (error: Exception) {
                Log.e(TAG, "Analysis request failed", error)
                reportFailure("Network error: ${error.message ?: "request failed"}")
                finishAnalysis(delivered = false)
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun formatSeconds(ms: Long): String =
        String.format(Locale.US, "%.1f", ms / 1000.0)

    private fun finishAnalysis(delivered: Boolean = false) {
        analyzing = false
        deliverWhenReady = false
        showWhenReady = false
        stopScanEffect()
        setActionsEnabled(true)
        if (!delivered) updateStatus("Tap the widget for one live signal.")
    }

    // ---------------------------------------------------------- notification

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Trading overlay",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the floating trading widget running; tap Signal for one live signal"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingWidgetService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val deliverIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingWidgetService::class.java).apply { action = ACTION_DELIVER },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Liven")
            .setContentText("Auto analysis on · tap Signal for one live signal")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.liven_logo))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .addAction(0, "Signal", deliverIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun startForegroundNotification() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun refreshNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    // ------------------------------------------------------------- lifecycle

    private fun stopEverything() {
        handler.removeCallbacksAndMessages(null)
        isRunning = false
        broadcastState(false)
        hideOverlay()

        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.close()
        imageReader = null

        projectionCallback?.let { callback ->
            mediaProjection?.unregisterCallback(callback)
        }
        projectionCallback = null
        mediaProjection?.stop()
        mediaProjection = null

        tts?.stop()
        stopForeground(true)
        stopSelf()
    }

    private fun hideOverlay() {
        overlayView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (ignored: IllegalArgumentException) {
                // Not attached.
            }
        }
        overlayView = null
        bubbleView = null
        expandedView = null
        dragHandle = null
        bubbleMode = null
        bubbleSignal = null
        bubbleLogo = null
        bubbleTimerGroup = null
        bubblePhase = null
        bubbleTimer = null
        bubbleConfidence = null
        currentConfidence = null
        signalBadge = null
        modeBadge = null
        confidenceText = null
        confidenceBar = null
        assetText = null
        candleText = null
        timingText = null
        levelsText = null
        reasonText = null
        voiceText = null
        statusText = null
        deliverButton = null
        analyzeButton = null
        expandButton = null
        showLessButton = null
        stopScanEffect()
        scanLine = null
        expanded = false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        networkExecutor.shutdownNow()
        hideOverlay()
        virtualDisplay?.release()
        imageReader?.close()
        projectionCallback?.let { mediaProjection?.unregisterCallback(it) }
        mediaProjection?.stop()
        tts?.stop()
        tts?.shutdown()
        tts = null
        val wasRunning = isRunning
        isRunning = false
        if (wasRunning) broadcastState(false)
        super.onDestroy()
    }

    // -------------------------------------------------------------- helpers

    private fun loadServerUrl(): String {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SERVER_URL, "")
            .orEmpty()
    }

    private fun loadUserToken(): String {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_USER_TOKEN, "")
            .orEmpty()
    }

    private fun persistMode(value: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, value)
            .apply()
        if (isRunning) refreshNotification()
    }

    private fun broadcastAnalysis(analysis: JSONObject) {
        sendBroadcast(
            Intent(ACTION_ANALYSIS)
                .setPackage(packageName)
                .putExtra(EXTRA_ANALYSIS, analysis.toString()),
        )
    }

    private fun broadcastState(running: Boolean) {
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_RUNNING, running)
                .putExtra(EXTRA_MODE, mode),
        )
    }

    private fun broadcastError(message: String) {
        Log.w(TAG, message)
        sendBroadcast(
            Intent(ACTION_ERROR).setPackage(packageName).putExtra(EXTRA_MESSAGE, message),
        )
    }
}
