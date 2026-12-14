package com.example.autobot

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): ScreenCaptureService = this@ScreenCaptureService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ruleStorage by lazy { RuleStorage(applicationContext) }
    private val imageDetector by lazy { ImageDetector() }

    private var projectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var selectionOverlay: FloatingSelectionOverlay? = null
    private var stopButton: StopFloatingButton? = null
    private var ruleCreationJob: Job? = null
    private var detectionJob: Job? = null
    private var pendingTemplateBitmap: Bitmap? = null

    @Volatile
    var currentStatus: String = "Prêt"
        private set

    var screenWidth = 0
        private set
    var screenHeight = 0
        private set
    private var screenDensity = 0

    val isProjectionReady: Boolean
        get() = mediaProjection != null && virtualDisplay != null && imageReader != null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        selectionOverlay = FloatingSelectionOverlay(this, windowManager)
        stopButton = StopFloatingButton(this, windowManager)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            setupMediaProjection(resultCode, resultData)
        }

        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "autobot_capture_channel"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Capture d'écran AutoBot",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val notification: Notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("AutoBot actif")
                .setContentText("Capture et détection d'écran")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("AutoBot actif")
                .setContentText("Capture et détection d'écran")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(101, notification)
        }
    }

    private fun setupMediaProjection(resultCode: Int, resultData: Intent) {
        tearDownProjection()
        mediaProjection = projectionManager?.getMediaProjection(resultCode, resultData)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                releaseProjection(stopProjection = false)
                serviceScope.launch {
                    stopDetection()
                    cancelRuleCreation()
                    publishStatus("La capture d'écran a été arrêtée")
                }
            }
        }, null)

        imageReader = ImageReader.newInstance(
            screenWidth,
            screenHeight,
            PixelFormat.RGBA_8888,
            2
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "AutoBotVirtualDisplay",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    fun startRuleCreationFlow() {
        if (imageReader == null) {
            publishStatus("Capture d'écran indisponible. Relancez l'autorisation de capture.")
            return
        }

        stopDetection()
        cancelRuleCreation()
        publishStatus("Étape 1/2 : placez le cadre sur l'image puis appuyez sur Vrai")
        selectionOverlay?.show(actionLabel = "Vrai") { templateRect ->
            publishStatus("Capture de l'image modèle...")
            ruleCreationJob = serviceScope.launch {
                try {
                    captureTemplateAndShowZone(templateRect)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    publishStatus("Erreur de capture : ${error.localizedMessage}")
                }
            }
        }
    }

    private suspend fun captureTemplateAndShowZone(templateRect: RectZone) {
        delay(150L)
        var fullBitmap: Bitmap? = null
        for (attempt in 0 until 8) {
            fullBitmap = withContext(Dispatchers.Default) { captureScreenBitmap() }
            if (fullBitmap != null) break
            delay(120L)
        }

        val captured = fullBitmap
        if (captured == null) {
            publishStatus("Capture impossible. Recommencez l'étape Vrai.")
            return
        }

        val croppedTemplate = try {
            withContext(Dispatchers.Default) { cropSafe(captured, templateRect) }
        } finally {
            captured.recycle()
        }

        if (croppedTemplate == null) {
            publishStatus("Image modèle trop petite ou invalide. Recommencez l'étape Vrai.")
            return
        }

        pendingTemplateBitmap?.recycle()
        pendingTemplateBitmap = croppedTemplate
        publishStatus("Étape 2/2 : étirez le cadre sur la zone de recherche puis appuyez sur Zone")
        selectionOverlay?.show(actionLabel = "Zone", initialRect = templateRect) { searchZone ->
            saveRuleForZone(searchZone)
        }
    }

    private fun saveRuleForZone(searchZone: RectZone) {
        val template = pendingTemplateBitmap
        if (template == null) {
            publishStatus("Image modèle introuvable. Recommencez la création de la règle.")
            return
        }
        pendingTemplateBitmap = null

        ruleCreationJob = serviceScope.launch {
            try {
                val ruleId = UUID.randomUUID().toString()
                val savedPath = withContext(Dispatchers.IO) {
                    ruleStorage.saveTemplateBitmap(ruleId, template)
                }
                val rule = DetectionRule(
                    id = ruleId,
                    templatePath = savedPath,
                    zone = searchZone,
                    threshold = 0.70
                )
                withContext(Dispatchers.IO) {
                    ruleStorage.addRule(rule)
                }
                publishStatus("Règle enregistrée", rulesUpdated = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                publishStatus("Erreur lors de l'enregistrement de la règle : ${error.localizedMessage}")
            } finally {
                template.recycle()
            }
        }
    }

    fun startDetection() {
        if (imageReader == null) {
            publishStatus("Capture d'écran indisponible. Relancez l'autorisation de capture.")
            return
        }
        if (detectionJob?.isActive == true) {
            publishStatus("La détection est déjà active")
            return
        }

        cancelRuleCreation()
        val rules = try {
            ruleStorage.getAllRules()
        } catch (error: Exception) {
            publishStatus("Impossible de lire les règles : ${error.localizedMessage}")
            return
        }
        if (rules.isEmpty()) {
            publishStatus("Aucune image enregistrée. Appuyez d'abord sur +.")
            return
        }

        publishStatus("Détection active (${rules.size} image(s), seuil 70%)")
        stopButton?.show { stopDetection() }
        detectionJob = serviceScope.launch {
            var templates: List<Pair<DetectionRule, Bitmap>> = emptyList()
            try {
                templates = withContext(Dispatchers.IO) {
                    rules.mapNotNull { rule ->
                        ruleStorage.loadTemplateBitmap(rule)?.let { bitmap -> rule to bitmap }
                    }
                }

                if (templates.isEmpty()) {
                    publishStatus("Aucune image modèle lisible")
                    return@launch
                }

                while (isActive) {
                    val screenBitmap = withContext(Dispatchers.Default) {
                        captureScreenBitmap()
                    }

                    var clickedThisCycle = false
                    if (screenBitmap == null) {
                        delay(250L)
                        continue
                    }

                    try {
                        for ((rule, templateBitmap) in templates) {
                            if (!isActive) break
                            val hit = withContext(Dispatchers.Default) {
                                imageDetector.detectInZone(
                                    screenBitmap = screenBitmap,
                                    templateBitmap = templateBitmap,
                                    zone = rule.zone,
                                    threshold = rule.threshold
                                )
                            }

                            if (hit.found) {
                                AutoClickService.instance?.performClick(hit.clickX, hit.clickY)
                                publishStatus(
                                    "Clic (${hit.clickX.toInt()}, ${hit.clickY.toInt()}) " +
                                        "[score=${"%.2f".format(hit.confidence)}]"
                                )
                                clickedThisCycle = true
                                break
                            }
                        }
                    } finally {
                        screenBitmap.recycle()
                    }

                    delay(if (clickedThisCycle) 1000L else 250L)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                publishStatus("Erreur de détection : ${error.localizedMessage}")
            } finally {
                templates.forEach { (_, bitmap) -> bitmap.recycle() }
                if (detectionJob?.isActive != true) {
                    stopButton?.hide()
                }
            }
        }
    }

    fun stopDetection() {
        val wasRunning = detectionJob?.isActive == true
        detectionJob?.cancel()
        detectionJob = null
        stopButton?.hide()
        if (wasRunning) {
            publishStatus("Détection arrêtée")
        }
    }

    private fun cancelRuleCreation() {
        ruleCreationJob?.cancel()
        ruleCreationJob = null
        pendingTemplateBitmap?.recycle()
        pendingTemplateBitmap = null
        selectionOverlay?.dismiss()
    }

    private fun cropSafe(source: Bitmap, rect: RectZone): Bitmap? {
        val left = max(0, min(rect.left, source.width - 1))
        val top = max(0, min(rect.top, source.height - 1))
        val width = max(1, min(rect.width, source.width - left))
        val height = max(1, min(rect.height, source.height - top))
        if (width < 8 || height < 8) return null
        return Bitmap.createBitmap(source, left, top, width, height)
    }

    fun captureScreenBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: return null

        return image.use { img ->
            val plane = img.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val rawBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)

            if (rowPadding == 0) {
                rawBitmap
            } else {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, screenWidth, screenHeight)
                rawBitmap.recycle()
                cropped
            }
        }
    }

    private fun publishStatus(message: String, rulesUpdated: Boolean = false) {
        currentStatus = message
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, message)
                .putExtra(EXTRA_RULES_UPDATED, rulesUpdated)
        )
    }

    private fun tearDownProjection() {
        releaseProjection(stopProjection = true)
    }

    private fun releaseProjection(stopProjection: Boolean) {
        val projection = mediaProjection
        mediaProjection = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        if (stopProjection) {
            projection?.stop()
        }
    }

    override fun onDestroy() {
        stopDetection()
        cancelRuleCreation()
        serviceScope.cancel()
        tearDownProjection()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STATUS = "com.example.autobot.ACTION_STATUS"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_RULES_UPDATED = "extra_rules_updated"
    }
}
