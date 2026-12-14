package com.example.autobot

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var ruleStorage: RuleStorage
    private lateinit var windowManager: WindowManager
    private lateinit var selectionOverlay: FloatingSelectionOverlay
    private lateinit var stopButton: StopFloatingButton
    private val imageDetector = ImageDetector()

    private lateinit var tvStatus: TextView
    private lateinit var lvRules: ListView

    private var captureService: ScreenCaptureService? = null
    private var isServiceBound = false
    private var detectionJob: Job? = null

    private enum class PendingAction {
        NONE,
        CREATE_RULE,
        START_DETECTION
    }

    private var pendingAction = PendingAction.NONE

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as ScreenCaptureService.LocalBinder
            captureService = binder.getService()
            isServiceBound = true
            onCaptureServiceReady()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            captureService = null
            isServiceBound = false
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            continuePendingAction()
        } else {
            Toast.makeText(this, "Permission d'affichage flottant requise", Toast.LENGTH_SHORT).show()
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } else {
            Toast.makeText(this, "Capture d'écran refusée", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        ruleStorage = RuleStorage(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        selectionOverlay = FloatingSelectionOverlay(this, windowManager)
        stopButton = StopFloatingButton(this, windowManager)

        tvStatus = findViewById(R.id.tvStatus)
        lvRules = findViewById(R.id.lvRules)
        val btnAddRule: Button = findViewById(R.id.btnAddRule)
        val btnStartDetection: Button = findViewById(R.id.btnStartDetection)

        val openCvReady = OpenCVLoader.initDebug()
        Log.d("AutoBot", "OpenCV ready: $openCvReady")

        refreshRulesList()

        btnAddRule.setOnClickListener {
            pendingAction = PendingAction.CREATE_RULE
            continuePendingAction()
        }

        btnStartDetection.setOnClickListener {
            if (!AutoClickService.isEnabled()) {
                Toast.makeText(this, "Active d'abord le service d'accessibilité AutoBot", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            pendingAction = PendingAction.START_DETECTION
            continuePendingAction()
        }
    }

    private fun continuePendingAction() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }

        if (!isServiceBound || captureService == null) {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            return
        }

        onCaptureServiceReady()
    }

    private fun onCaptureServiceReady() {
        val action = pendingAction
        pendingAction = PendingAction.NONE

        when (action) {
            PendingAction.CREATE_RULE -> startRuleCreationFlow()
            PendingAction.START_DETECTION -> startAllRulesDetectionLoop()
            PendingAction.NONE -> Unit
        }
    }

    private fun startRuleCreationFlow() {
        tvStatus.text = "Étape 1/2 : Place le cadre sur l'image puis appuie sur Vrai"
        selectionOverlay.show(actionLabel = "Vrai") { templateRect ->
            lifecycleScope.launch {
                delay(150L)
                val fullBitmap = withContext(Dispatchers.Default) {
                    captureService?.captureScreenBitmap()
                }
                if (fullBitmap == null) {
                    Toast.makeText(this@MainActivity, "Impossible de capturer l'écran", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val croppedTemplate = cropSafe(fullBitmap, templateRect)
                fullBitmap.recycle()

                if (croppedTemplate == null) {
                    Toast.makeText(this@MainActivity, "Zone image invalide", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                tvStatus.text = "Étape 2/2 : Étire le cadre sur la zone de détection puis appuie sur Zone"
                selectionOverlay.show(actionLabel = "Zone", initialRect = templateRect) { searchZone ->
                    val ruleId = UUID.randomUUID().toString()
                    val savedPath = ruleStorage.saveTemplateBitmap(ruleId, croppedTemplate)
                    croppedTemplate.recycle()

                    val rule = DetectionRule(
                        id = ruleId,
                        templatePath = savedPath,
                        zone = searchZone,
                        threshold = 0.70
                    )
                    ruleStorage.addRule(rule)
                    refreshRulesList()
                    tvStatus.text = "Règle enregistrée (${ruleStorage.getAllRules().size} au total)"
                }
            }
        }
    }

    private fun startAllRulesDetectionLoop() {
        val rules = ruleStorage.getAllRules()
        if (rules.isEmpty()) {
            Toast.makeText(this, "Aucune image enregistrée. Appuie sur + d'abord.", Toast.LENGTH_SHORT).show()
            return
        }

        detectionJob?.cancel()
        tvStatus.text = "Détection active (${rules.size} image(s), seuil 70%)..."
        stopButton.show {
            stopDetectionLoop()
        }

        detectionJob = lifecycleScope.launch {
            val templates = withContext(Dispatchers.IO) {
                rules.mapNotNull { rule ->
                    val bmp = ruleStorage.loadTemplateBitmap(rule)
                    if (bmp != null) rule to bmp else null
                }
            }

            try {
                while (isActive) {
                    val screenBitmap = withContext(Dispatchers.Default) {
                        captureService?.captureScreenBitmap()
                    }

                    var clickedThisCycle = false

                    if (screenBitmap != null) {
                        try {
                            for ((rule, templateBitmap) in templates) {
                                if (!isActive) break

                                val hit = withContext(Dispatchers.Default) {
                                    imageDetector.detectInZone(
                                        screenBitmap = screenBitmap,
                                        templateBitmap = templateBitmap,
                                        zone = rule.zone,
                                        threshold = 0.70
                                    )
                                }

                                if (hit.found) {
                                    AutoClickService.instance?.performClick(hit.clickX, hit.clickY)
                                    withContext(Dispatchers.Main) {
                                        tvStatus.text = "Clic (${hit.clickX.toInt()}, ${hit.clickY.toInt()}) [score=${"%.2f".format(hit.confidence)}]"
                                    }
                                    clickedThisCycle = true
                                    break
                                }
                            }
                        } finally {
                            screenBitmap.recycle()
                        }
                    }

                    if (clickedThisCycle) {
                        delay(1000L)
                    } else {
                        delay(250L)
                    }
                }
            } finally {
                templates.forEach { (_, bmp) -> bmp.recycle() }
            }
        }
    }

    private fun stopDetectionLoop() {
        detectionJob?.cancel()
        detectionJob = null
        stopButton.hide()
        tvStatus.text = "Détection arrêtée"
    }

    private fun cropSafe(source: Bitmap, rect: RectZone): Bitmap? {
        val left = max(0, min(rect.left, source.width - 1))
        val top = max(0, min(rect.top, source.height - 1))
        val width = max(1, min(rect.width, source.width - left))
        val height = max(1, min(rect.height, source.height - top))
        if (width < 8 || height < 8) return null
        return Bitmap.createBitmap(source, left, top, width, height)
    }

    private fun refreshRulesList() {
        val rules = ruleStorage.getAllRules()
        val items = rules.mapIndexed { index, rule ->
            "#${index + 1} | Zone (${rule.zone.left}, ${rule.zone.top}, ${rule.zone.width}x${rule.zone.height}) | Seuil 70%"
        }
        lvRules.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items)
    }

    override fun onDestroy() {
        stopDetectionLoop()
        selectionOverlay.dismiss()
        if (isServiceBound) {
            unbindService(serviceConnection)
            isServiceBound = false
        }
        super.onDestroy()
    }
}
