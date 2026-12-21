package com.example.gametranslator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etPrompt: EditText

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            saveSettings()
            val serviceIntent = Intent(this, FloatingTranslatorService::class.java).apply {
                action = FloatingTranslatorService.ACTION_START
                putExtra(FloatingTranslatorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(FloatingTranslatorService.EXTRA_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Đã bật! Nhấn nút DỊCH khi vào game.", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Cần cấp quyền quay màn hình để quét chữ!", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { startMediaProjectionRequest() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("TranslatorPrefs", Context.MODE_PRIVATE)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val title = TextView(this).apply {
            text = "DỊCH MÀN HÌNH GAME AI"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 32)
        }

        val lblApi = TextView(this).apply {
            text = "1. Gemini API Key (Lấy miễn phí tại aistudio.google.com):"
            setTextColor(Color.LTGRAY)
        }
        etApiKey = EditText(this).apply {
            hint = "Dán AIzaSy... vào đây"
            setText(prefs.getString("api_key", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        val lblModel = TextView(this).apply {
            text = "2. Model Gemini:"
            setTextColor(Color.LTGRAY)
            setPadding(0, 24, 0, 0)
        }
        etModel = EditText(this).apply {
            setText(prefs.getString("model", "gemini-2.0-flash"))
            setTextColor(Color.WHITE)
        }

        val lblPrompt = TextView(this).apply {
            text = "3. Ngữ cảnh / Từ điển Game (Có thể sửa):"
            setTextColor(Color.LTGRAY)
            setPadding(0, 24, 0, 0)
        }
        val defaultPrompt = "Bạn là dịch giả chuyên nghiệp cho game Limbus Company. Dịch từ tiếng Anh sang tiếng Việt với văn phong u tối, nghiêm túc, tự nhiên. Giữ nguyên các thuật ngữ: E.G.O, Identity, Sinner, Abnormality, Distortion, Limbus Company, Dante, Vergilius, Faust, Sin, Sanity, Clash, Coin. Dịch súc tích để vừa khung thoại."
        etPrompt = EditText(this).apply {
            setText(prefs.getString("prompt", defaultPrompt))
            setTextColor(Color.WHITE)
            minLines = 4
        }

        val btnStart = Button(this).apply {
            text = "BẬT BONG BÓNG DỊCH GAME"
            setBackgroundColor(Color.parseColor("#D81B60"))
            setTextColor(Color.WHITE)
            setPadding(0, 32, 0, 32)
            setOnClickListener {
                if (etApiKey.text.toString().trim().isEmpty()) {
                    Toast.makeText(this@MainActivity, "Vui lòng nhập Gemini API Key!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                checkPermissionsAndStart()
            }
        }

        val btnStop = Button(this).apply {
            text = "TẮT DỊCH VỤ"
            setBackgroundColor(Color.parseColor("#333333"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                stopService(Intent(this@MainActivity, FloatingTranslatorService::class.java))
                Toast.makeText(this@MainActivity, "Đã tắt dịch vụ!", Toast.LENGTH_SHORT).show()
            }
        }

        val guide = TextView(this).apply {
            text = "\nHƯỚNG DẪN NHANH:\n• Chạm nút DỊCH: Quét và dịch đè lên chữ trên màn hình.\n• Chạm vào bất kỳ đâu trên màn hình sau khi dịch: Ẩn chữ dịch để chơi tiếp.\n• Kéo nút DỊCH: Di chuyển vị trí."
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 13f
            setPadding(0, 24, 0, 0)
        }

        layout.addView(title)
        layout.addView(lblApi)
        layout.addView(etApiKey)
        layout.addView(lblModel)
        layout.addView(etModel)
        layout.addView(lblPrompt)
        layout.addView(etPrompt)
        layout.addView(btnStart)
        layout.addView(btnStop)
        layout.addView(guide)

        scrollView.addView(layout)
        setContentView(scrollView)
    }

    private fun saveSettings() {
        getSharedPreferences("TranslatorPrefs", Context.MODE_PRIVATE).edit()
            .putString("api_key", etApiKey.text.toString().trim())
            .putString("model", etModel.text.toString().trim())
            .putString("prompt", etPrompt.text.toString().trim())
            .apply()
    }

    private fun checkPermissionsAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hãy cấp quyền 'Hiển thị trên ứng dụng khác'", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startMediaProjectionRequest()
        }
    }

    private fun startMediaProjectionRequest() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
