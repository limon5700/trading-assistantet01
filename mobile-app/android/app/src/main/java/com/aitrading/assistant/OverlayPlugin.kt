package com.aitrading.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.result.ActivityResult
import androidx.core.content.ContextCompat
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback

/**
 * JS bridge for the floating trading overlay.
 *
 * The plugin never talks to Gemini directly: it only hands a backend URL to
 * [FloatingWidgetService], which posts screenshots to `/api/analyze-chart`.
 */
@CapacitorPlugin(
    name = "TradingOverlay",
    permissions = [
        Permission(
            alias = "notifications",
            strings = [Manifest.permission.POST_NOTIFICATIONS],
        ),
    ],
)
class OverlayPlugin : Plugin() {

    companion object {
        private const val TAG = "OverlayPlugin"
        private const val REQ_OVERLAY_SETTINGS = 41021
    }

    private var receiverRegistered = false
    private var testTts: TextToSpeech? = null
    private var testTtsReady = false
    private var pendingTestText: String? = null

    private val analysisReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                FloatingWidgetService.ACTION_ANALYSIS -> {
                    val payload = intent.getStringExtra(FloatingWidgetService.EXTRA_ANALYSIS)
                    if (payload != null) {
                        notifyListeners("analysis", JSObject(payload))
                    }
                }

                FloatingWidgetService.ACTION_STATE -> {
                    notifyListeners(
                        "overlayState",
                        JSObject()
                            .put(
                                "running",
                                intent.getBooleanExtra(FloatingWidgetService.EXTRA_RUNNING, false),
                            )
                            .put(
                                "mode",
                                FloatingWidgetService.normalizeMode(
                                    intent.getStringExtra(FloatingWidgetService.EXTRA_MODE),
                                ),
                            ),
                    )
                }

                FloatingWidgetService.ACTION_ERROR -> {
                    notifyListeners(
                        "overlayError",
                        JSObject().put(
                            "message",
                            intent.getStringExtra(FloatingWidgetService.EXTRA_MESSAGE)
                                ?: "Unexpected overlay error",
                        ),
                    )
                }
            }
        }
    }

    override fun load() {
        val filter = IntentFilter().apply {
            addAction(FloatingWidgetService.ACTION_ANALYSIS)
            addAction(FloatingWidgetService.ACTION_STATE)
            addAction(FloatingWidgetService.ACTION_ERROR)
        }
        ContextCompat.registerReceiver(
            context,
            analysisReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    override fun handleOnDestroy() {
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(analysisReceiver)
            } catch (ignored: IllegalArgumentException) {
                // Already unregistered.
            }
            receiverRegistered = false
        }
        testTts?.stop()
        testTts?.shutdown()
        testTts = null
        testTtsReady = false
        super.handleOnDestroy()
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @PluginMethod
    override fun checkPermissions(call: PluginCall) {
        call.resolve(
            JSObject()
                .put("overlay", canDrawOverlays())
                .put("notifications", hasNotificationPermission())
                .put("running", FloatingWidgetService.isRunning),
        )
    }

    @PluginMethod
    fun requestOverlayPermission(call: PluginCall) {
        if (canDrawOverlays()) {
            call.resolve(JSObject().put("overlay", true))
            return
        }

        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                startActivityForResult(call, intent, "overlaySettingsResult")
            } else {
                call.resolve(JSObject().put("overlay", true))
            }
        } catch (error: Exception) {
            call.reject("Could not open the overlay permission settings", error)
        }
    }

    @ActivityCallback
    private fun overlaySettingsResult(call: PluginCall, result: ActivityResult) {
        call.resolve(JSObject().put("overlay", canDrawOverlays()))
    }

    @PluginMethod
    fun requestNotificationPermission(call: PluginCall) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission()) {
            call.resolve(JSObject().put("notifications", true))
            return
        }
        requestPermissionForAlias("notifications", call, "notificationPermissionResult")
    }

    @PermissionCallback
    private fun notificationPermissionResult(call: PluginCall) {
        call.resolve(JSObject().put("notifications", hasNotificationPermission()))
    }

    @PluginMethod
    fun startOverlay(call: PluginCall) {
        val serverUrl = call.getString("serverUrl")?.trim()?.trimEnd('/')
        if (serverUrl.isNullOrEmpty()) {
            call.reject("A backend serverUrl is required")
            return
        }
        if (!serverUrl.startsWith("http://") && !serverUrl.startsWith("https://")) {
            call.reject("serverUrl must start with http:// or https://")
            return
        }
        if (!canDrawOverlays()) {
            call.reject("OVERLAY_PERMISSION_REQUIRED")
            return
        }
        if (FloatingWidgetService.isRunning) {
            call.resolve(JSObject().put("started", true))
            return
        }

        val mode = FloatingWidgetService.normalizeMode(call.getString("mode"))
        persistServerUrl(serverUrl)
        persistMode(mode)
        call.getString("token")?.takeIf { it.isNotBlank() }?.let { persistUserToken(it) }

        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? android.media.projection.MediaProjectionManager
        if (manager == null) {
            call.reject("Screen capture is not supported on this device")
            return
        }

        try {
            // The consent dialog result comes back to captureConsentResult below.
            startActivityForResult(
                call,
                manager.createScreenCaptureIntent(),
                "captureConsentResult",
            )
        } catch (error: Exception) {
            call.reject("Could not request screen capture", error)
        }
    }

    @ActivityCallback
    private fun captureConsentResult(call: PluginCall, result: ActivityResult) {
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) {
            call.resolve(JSObject().put("started", false))
            return
        }

        val serverUrl = call.getString("serverUrl")?.trim()?.trimEnd('/').orEmpty()
        val userToken = call.getString("token").orEmpty()
        val mode = FloatingWidgetService.normalizeMode(call.getString("mode"))
        val voiceEnabled = context.getSharedPreferences(
            FloatingWidgetService.PREFS_NAME,
            Context.MODE_PRIVATE,
        ).getBoolean(FloatingWidgetService.KEY_VOICE, true)
        val intent = Intent(context, FloatingWidgetService::class.java).apply {
            action = FloatingWidgetService.ACTION_START
            putExtra(FloatingWidgetService.EXTRA_RESULT_CODE, result.resultCode)
            putExtra(FloatingWidgetService.EXTRA_RESULT_DATA, data)
            putExtra(FloatingWidgetService.EXTRA_SERVER_URL, serverUrl)
            putExtra(FloatingWidgetService.EXTRA_USER_TOKEN, userToken)
            putExtra(FloatingWidgetService.EXTRA_MODE, mode)
            putExtra(FloatingWidgetService.EXTRA_VOICE_ENABLED, voiceEnabled)
        }

        try {
            ContextCompat.startForegroundService(context, intent)
            call.resolve(JSObject().put("started", true))
        } catch (error: Exception) {
            call.reject("Could not start the overlay service", error)
        }
    }

    @PluginMethod
    fun stopOverlay(call: PluginCall) {
        val intent = Intent(context, FloatingWidgetService::class.java).apply {
            action = FloatingWidgetService.ACTION_STOP
        }
        try {
            context.startService(intent)
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Service was not running", error)
        }
        call.resolve()
    }

    @PluginMethod
    fun updateServerUrl(call: PluginCall) {
        val serverUrl = call.getString("serverUrl")?.trim()?.trimEnd('/')
        if (serverUrl.isNullOrEmpty()) {
            call.reject("serverUrl is required")
            return
        }
        persistServerUrl(serverUrl)
        val userToken = call.getString("token")
        if (!userToken.isNullOrBlank()) persistUserToken(userToken)
        if (FloatingWidgetService.isRunning) {
            val intent = Intent(context, FloatingWidgetService::class.java).apply {
                action = FloatingWidgetService.ACTION_UPDATE_SERVER
                putExtra(FloatingWidgetService.EXTRA_SERVER_URL, serverUrl)
                if (!userToken.isNullOrBlank()) {
                    putExtra(FloatingWidgetService.EXTRA_USER_TOKEN, userToken)
                }
            }
            context.startService(intent)
        }
        call.resolve()
    }

    /** Switches the running widget between BINARY and FOREX without restarting capture. */
    @PluginMethod
    fun setMode(call: PluginCall) {
        val mode = FloatingWidgetService.normalizeMode(call.getString("mode"))
        persistMode(mode)
        if (FloatingWidgetService.isRunning) {
            val intent = Intent(context, FloatingWidgetService::class.java).apply {
                action = FloatingWidgetService.ACTION_SET_MODE
                putExtra(FloatingWidgetService.EXTRA_MODE, mode)
            }
            context.startService(intent)
        }
        call.resolve(JSObject().put("mode", mode))
    }

    /** Toggles spoken signals for the running widget and future sessions. */
    @PluginMethod
    fun setVoiceEnabled(call: PluginCall) {
        val enabled = call.getBoolean("enabled", true) ?: true
        context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(FloatingWidgetService.KEY_VOICE, enabled)
            .apply()
        if (FloatingWidgetService.isRunning) {
            val intent = Intent(context, FloatingWidgetService::class.java).apply {
                action = FloatingWidgetService.ACTION_SET_VOICE
                putExtra(FloatingWidgetService.EXTRA_VOICE_ENABLED, enabled)
            }
            context.startService(intent)
        }
        call.resolve(JSObject().put("enabled", enabled))
    }

    /** Changes the language the widget speaks, without restarting it. */
    @PluginMethod
    fun setVoiceLanguage(call: PluginCall) {
        val language = FloatingWidgetService.normalizeVoiceLanguage(call.getString("language"))
        context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FloatingWidgetService.KEY_VOICE_LANGUAGE, language)
            .apply()
        if (FloatingWidgetService.isRunning) {
            val intent = Intent(context, FloatingWidgetService::class.java).apply {
                action = FloatingWidgetService.ACTION_SET_VOICE_LANGUAGE
                putExtra(FloatingWidgetService.EXTRA_VOICE_LANGUAGE, language)
            }
            context.startService(intent)
        }
        call.resolve(JSObject().put("language", language))
    }

    /**
     * Mirrors the trader's saved per-mode preferences into shared storage.
     * FloatingWidgetService reads them on every scan, so the background loop
     * sends the same min_confidence, duration/timeframe and custom strategy as
     * the in-app request.
     */
    @PluginMethod
    fun setTradeSettings(call: PluginCall) {
        val prefs = context.getSharedPreferences(
            FloatingWidgetService.PREFS_NAME,
            Context.MODE_PRIVATE,
        ).edit()

        call.getInt("binaryMinConfidence")?.let {
            prefs.putInt(FloatingWidgetService.KEY_BINARY_MIN_CONFIDENCE, it.coerceIn(1, 100))
        }
        call.getInt("binaryDurationSeconds")?.let {
            prefs.putInt(FloatingWidgetService.KEY_BINARY_DURATION, it.coerceIn(5, 300))
        }
        call.getString("binaryStrategy")?.let {
            prefs.putString(FloatingWidgetService.KEY_BINARY_STRATEGY, it.take(4000))
        }
        call.getInt("forexMinConfidence")?.let {
            prefs.putInt(FloatingWidgetService.KEY_FOREX_MIN_CONFIDENCE, it.coerceIn(1, 100))
        }
        call.getString("forexTimeframe")?.let {
            prefs.putString(FloatingWidgetService.KEY_FOREX_TIMEFRAME, it.take(8))
        }
        call.getInt("forexExpirySeconds")?.let {
            prefs.putInt(FloatingWidgetService.KEY_FOREX_EXPIRY, it.coerceIn(300, 14_400))
        }
        call.getString("forexStrategy")?.let {
            prefs.putString(FloatingWidgetService.KEY_FOREX_STRATEGY, it.take(4000))
        }
        prefs.apply()

        if (FloatingWidgetService.isRunning) {
            val intent = Intent(context, FloatingWidgetService::class.java).apply {
                action = FloatingWidgetService.ACTION_SET_TRADE_SETTINGS
            }
            context.startService(intent)
        }
        call.resolve(JSObject().put("applied", true))
    }

    /**
     * Speaks a fixed sentence with the same locale and audio attributes the
     * widget uses, so the user can verify text-to-speech without starting a scan.
     */
    @PluginMethod
    fun testVoice(call: PluginCall) {
        val language = FloatingWidgetService.normalizeVoiceLanguage(
            context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(FloatingWidgetService.KEY_VOICE_LANGUAGE, FloatingWidgetService.VOICE_LANGUAGE_EN),
        )
        val text = call.getString("text")?.takeIf { it.isNotBlank() }
            ?: FloatingWidgetService.voiceTestLine(language)

        if (testTts == null) {
            pendingTestText = text
            testTts = TextToSpeech(context.applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    testTtsReady = false
                    pendingTestText = null
                    android.util.Log.w(TAG, "Test text-to-speech init failed with status $status")
                    return@TextToSpeech
                }
                testTtsReady = true
                val queued = pendingTestText
                pendingTestText = null
                if (queued != null) playTestVoice(queued)
            }
            call.resolve()
            return
        }

        if (!testTtsReady) {
            pendingTestText = text
            call.resolve()
            return
        }

        playTestVoice(text)
        call.resolve()
    }

    /**
     * Speaks the test sentence in the language the user just picked, not the one
     * the engine was created with, so changing the language is heard at once.
     */
    private fun playTestVoice(text: String) {
        val engine = testTts ?: return
        val language = FloatingWidgetService.normalizeVoiceLanguage(
            context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(FloatingWidgetService.KEY_VOICE_LANGUAGE, FloatingWidgetService.VOICE_LANGUAGE_EN),
        )
        if (!FloatingWidgetService.applySpokenLanguage(engine, language)) {
            android.util.Log.w(TAG, "No installed $language voice; install its text-to-speech data")
        }
        try {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        } catch (ignored: Exception) {
            // Some engines ignore audio attributes.
        }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "VOICE_TEST")
    }

    @PluginMethod
    fun analyzeNow(call: PluginCall) {
        if (!FloatingWidgetService.isRunning) {
            call.reject("The overlay is not running")
            return
        }
        val intent = Intent(context, FloatingWidgetService::class.java).apply {
            action = FloatingWidgetService.ACTION_ANALYZE
        }
        context.startService(intent)
        call.resolve()
    }

    private fun persistServerUrl(serverUrl: String) {
        context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FloatingWidgetService.KEY_SERVER_URL, serverUrl)
            .apply()
    }

    private fun persistMode(mode: String) {
        context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FloatingWidgetService.KEY_MODE, mode)
            .apply()
    }

    private fun persistUserToken(token: String) {
        context.getSharedPreferences(FloatingWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FloatingWidgetService.KEY_USER_TOKEN, token)
            .apply()
    }
}
