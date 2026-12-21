package com.example.gametranslator

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.DisplayMetrics
import android.view.*
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class FloatingTranslatorService : Service() {

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "game_translator_channel"
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: TextView
    private lateinit var bubbleParams: WindowManager.LayoutParams

    private var translationOverlayView: TranslationOverlayView? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = 320

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var isProcessing = false

    data class TranslatedBlock(val rect: Rect, val text: String)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        updateScreenMetrics()
        setupFloatingBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (intent?.action == ACTION_START && mediaProjection == null) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                intent.getParcelableExtra(EXTRA_DATA)
            }

            if (resultCode == Activity.RESULT_OK && data != null) {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpm.getMediaProjection(resultCode, data)
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        super.onStop()
                        stopSelf()
                    }
                }, Handler(Looper.getMainLooper()))
                setupVirtualDisplay()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenMetrics()
        removeTranslationOverlay()
        imageReader?.close()
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay?.resize(screenWidth, screenHeight, screenDensity)
        virtualDisplay?.surface = imageReader?.surface
    }

    private fun updateScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            screenDensity = metrics.densityDpi
        }
    }

    private fun setupVirtualDisplay() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenTranslatorDisplay",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun setupFloatingBubble() {
        bubbleView = TextView(this).apply {
            text = "DỊCH"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(28, 20, 28, 20)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 50f
                setColor(Color.parseColor("#E6D81B60"))
                setStroke(3, Color.WHITE)
            }
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 200
        }

        bubbleView.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var isMoved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = bubbleParams.x
                        initY = bubbleParams.y
                        touchX = event.rawX
                        touchY = event.rawY
                        isMoved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) isMoved = true
                        bubbleParams.x = initX + dx
                        bubbleParams.y = initY + dy
                        windowManager.updateViewLayout(bubbleView, bubbleParams)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!isMoved) {
                            triggerCaptureAndTranslate()
                        }
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(bubbleView, bubbleParams)
    }

    private fun triggerCaptureAndTranslate() {
        if (isProcessing) return
        isProcessing = true

        serviceScope.launch {
            try {
                // Ẩn nút dịch & overlay cũ để chụp màn hình sạch
                removeTranslationOverlay()
                bubbleView.visibility = View.GONE
                delay(160)

                val bitmap = acquireScreenBitmap()

                bubbleView.visibility = View.VISIBLE
                bubbleView.text = "..."

                if (bitmap == null) {
                    Toast.makeText(this@FloatingTranslatorService, "Không chụp được màn hình, thử lại!", Toast.LENGTH_SHORT).show()
                    resetBubbleState()
                    return@launch
                }

                // Chạy OCR
                val visionText = suspendCancellableCoroutine { cont ->
                    val inputImage = InputImage.fromBitmap(bitmap, 0)
                    textRecognizer.process(inputImage)
                        .addOnSuccessListener { cont.resume(it) {} }
                        .addOnFailureListener { cont.resume(null) {} }
                }
                bitmap.recycle()

                val rawBlocks = visionText?.textBlocks?.filter {
                    val box = it.boundingBox
                    box != null && it.text.trim().length > 1
                } ?: emptyList()

                if (rawBlocks.isEmpty()) {
                    Toast.makeText(this@FloatingTranslatorService, "Không thấy chữ nào trên màn hình.", Toast.LENGTH_SHORT).show()
                    resetBubbleState()
                    return@launch
                }

                // Gửi sang Gemini AI dịch theo ngữ cảnh
                val textsToTranslate = rawBlocks.map { it.text.replace("\n", " ").trim() }
                val translatedTexts = withContext(Dispatchers.IO) {
                    translateWithGemini(textsToTranslate)
                }

                val resultBlocks = rawBlocks.mapIndexed { index, block ->
                    val trans = translatedTexts.getOrElse(index) { block.text }
                    TranslatedBlock(block.boundingBox!!, trans)
                }

                showTranslationOverlay(resultBlocks)
            } catch (e: Exception) {
                Toast.makeText(this@FloatingTranslatorService, "Lỗi: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                resetBubbleState()
            }
        }
    }

    private fun resetBubbleState() {
        bubbleView.text = "DỊCH"
        isProcessing = false
    }

    private suspend fun acquireScreenBitmap(): Bitmap? {
        var image: Image? = null
        for (i in 0 until 6) {
            image = imageReader?.acquireLatestImage()
            if (image != null) break
            delay(80)
        }
        if (image == null) return null

        val imgWidth = image.width
        val imgHeight = image.height
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * imgWidth

        val tempBitmap = Bitmap.createBitmap(
            imgWidth + rowPadding / pixelStride,
            imgHeight,
            Bitmap.Config.ARGB_8888
        )
        tempBitmap.copyPixelsFromBuffer(buffer)
        image.close()

        val finalBitmap = Bitmap.createBitmap(tempBitmap, 0, 0, imgWidth, imgHeight)
        if (finalBitmap != tempBitmap) tempBitmap.recycle()
        return finalBitmap
    }

    private fun translateWithGemini(texts: List<String>): List<String> {
        val prefs = getSharedPreferences("TranslatorPrefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("api_key", "") ?: ""
        val model = prefs.getString("model", "gemini-2.0-flash") ?: "gemini-2.0-flash"
        val systemPrompt = prefs.getString("prompt", "") ?: ""

        if (apiKey.isEmpty()) return texts

        val inputJson = JSONArray(texts).toString()
        val fullPrompt = """
            $systemPrompt
            
            Dưới đây là mảng JSON chứa ${texts.size} đoạn text tiếng Anh lấy từ màn hình game.
            Hãy dịch từng phần tử sang tiếng Việt và trả về CHÍNH XÁC một mảng JSON gồm ${texts.size} chuỗi tiếng Việt theo đúng thứ tự. Không thêm giải thích.
            Input: $inputJson
        """.trimIndent()

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", fullPrompt) })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.2)
                put("responseMimeType", "application/json")
            })
        }

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val resBody = response.body?.string() ?: throw Exception("Empty response")
            if (!response.isSuccessful) {
                throw Exception("API Error ${response.code}")
            }
            val json = JSONObject(resBody)
            val contentText = json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")

            val resultArray = JSONArray(contentText)
            val list = mutableListOf<String>()
            for (i in 0 until resultArray.length()) {
                list.add(resultArray.getString(i))
            }
            return list
        }
    }

    private fun showTranslationOverlay(blocks: List<TranslatedBlock>) {
        removeTranslationOverlay()
        val overlay = TranslationOverlayView(this, blocks) {
            removeTranslationOverlay()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        translationOverlayView = overlay
        windowManager.addView(overlay, params)
    }

    private fun removeTranslationOverlay() {
        translationOverlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
            translationOverlayView = null
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Dịch màn hình Game",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, FloatingTranslatorService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Dịch Game AI đang chạy")
            .setContentText("Chạm nút DỊCH trên màn hình để quét chữ.")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt", stopPending)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        removeTranslationOverlay()
        if (::bubbleView.isInitialized) {
            try { windowManager.removeView(bubbleView) } catch (_: Exception) {}
        }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }

    // Custom View tự động vẽ nền che chữ gốc & căn chỉnh cỡ chữ tiếng Việt
    private class TranslationOverlayView(
        context: Context,
        private val blocks: List<TranslatedBlock>,
        private val onDismiss: () -> Unit
    ) : View(context) {

        private val bgPaint = Paint().apply {
            color = Color.argb(215, 18, 18, 22)
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val borderPaint = Paint().apply {
            color = Color.argb(120, 216, 27, 96)
            style = Paint.Style.STROKE
            strokeWidth = 2f
            isAntiAlias = true
        }
        private val textPaint = TextPaint().apply {
            color = Color.WHITE
            isAntiAlias = true
            typeface = Typeface.DEFAULT_BOLD
        }
        private val hintPaint = TextPaint().apply {
            color = Color.argb(200, 255, 255, 255)
            textSize = 34f
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }

        init {
            setOnClickListener { onDismiss() }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // Viền tối nhẹ báo hiệu đang ở chế độ xem bản dịch
            canvas.drawColor(Color.argb(35, 0, 0, 0))

            for (block in blocks) {
                val rect = block.rect
                val pad = 10
                val boxWidth = (rect.width() + pad * 2).coerceAtLeast(120)

                // Tự động thu nhỏ cỡ chữ sao cho vừa khung thoại
                var fontSize = (rect.height() * 0.45f).coerceIn(26f, 44f)
                var layout: StaticLayout
                while (true) {
                    textPaint.textSize = fontSize
                    layout = StaticLayout.Builder
                        .obtain(block.text, 0, block.text.length, textPaint, boxWidth - pad * 2)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(0f, 1.05f)
                        .build()
                    if (layout.height <= rect.height() + 40 || fontSize <= 22f) break
                    fontSize -= 2f
                }

                val drawLeft = (rect.left - pad).toFloat().coerceAtLeast(8f)
                val drawTop = (rect.top - pad).toFloat().coerceAtLeast(8f)
                val drawRight = (drawLeft + boxWidth).coerceAtMost(width - 8f)
                val drawBottom = (drawTop + layout.height + pad * 2).coerceAtMost(height - 8f)

                val bgRect = RectF(drawLeft, drawTop, drawRight, drawBottom)
                canvas.drawRoundRect(bgRect, 14f, 14f, bgPaint)
                canvas.drawRoundRect(bgRect, 14f, 14f, borderPaint)

                canvas.save()
                canvas.translate(drawLeft + pad, drawTop + pad)
                layout.draw(canvas)
                canvas.restore()
            }

            canvas.drawText("Chạm vào màn hình để đóng bản dịch", width / 2f, height - 40f, hintPaint)
        }
    }
}
