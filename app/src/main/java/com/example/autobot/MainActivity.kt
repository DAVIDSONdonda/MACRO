package com.example.autobot

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.opencv.android.OpenCVLoader

class MainActivity : AppCompatActivity() {

    private lateinit var ruleStorage: RuleStorage
    private lateinit var rulesAdapter: RuleListAdapter
    private lateinit var tvStatus: TextView
    private lateinit var lvRules: ListView

    private var captureService: ScreenCaptureService? = null
    private var isServiceBound = false
    private var isStatusReceiverRegistered = false

    private enum class PendingAction {
        NONE,
        CREATE_RULE,
        START_DETECTION
    }

    private var pendingAction = PendingAction.NONE

    private val serviceStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra(ScreenCaptureService.EXTRA_STATUS)
            if (message != null && ::tvStatus.isInitialized) {
                tvStatus.text = message
            }
            if (intent?.getBooleanExtra(ScreenCaptureService.EXTRA_RULES_UPDATED, false) == true &&
                ::ruleStorage.isInitialized
            ) {
                refreshRulesList()
            }
        }
    }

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
            if (isServiceBound) {
                unbindService(serviceConnection)
                isServiceBound = false
                captureService = null
            }
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } else {
            pendingAction = PendingAction.NONE
            Toast.makeText(this, "Capture d'écran refusée", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        ruleStorage = RuleStorage(applicationContext)
        tvStatus = findViewById(R.id.tvStatus)
        lvRules = findViewById(R.id.lvRules)
        rulesAdapter = RuleListAdapter(this)
        lvRules.adapter = rulesAdapter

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

    override fun onStart() {
        super.onStart()
        if (!isStatusReceiverRegistered) {
            val filter = IntentFilter(ScreenCaptureService.ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(serviceStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(serviceStatusReceiver, filter)
            }
            isStatusReceiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (::ruleStorage.isInitialized && ::rulesAdapter.isInitialized) {
            refreshRulesList()
        }
        captureService?.let { tvStatus.text = it.currentStatus }
    }

    override fun onStop() {
        if (isStatusReceiverRegistered) {
            unregisterReceiver(serviceStatusReceiver)
            isStatusReceiverRegistered = false
        }
        super.onStop()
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

        if (!isServiceBound) {
            bindService(
                Intent(this, ScreenCaptureService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE
            )
            return
        }

        onCaptureServiceReady()
    }

    private fun onCaptureServiceReady() {
        if (captureService?.isProjectionReady != true) {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            return
        }

        val action = pendingAction
        pendingAction = PendingAction.NONE

        when (action) {
            PendingAction.CREATE_RULE -> startRuleCreationFlow()
            PendingAction.START_DETECTION -> startDetection()
            PendingAction.NONE -> Unit
        }
    }

    private fun startRuleCreationFlow() {
        tvStatus.text = "Étape 1/2 : placez le cadre sur l'image puis appuyez sur Vrai"
        captureService?.startRuleCreationFlow()
    }

    private fun startDetection() {
        tvStatus.text = "Démarrage de la détection..."
        captureService?.startDetection()
    }

    private fun refreshRulesList() {
        val rules = ruleStorage.getAllRules()
        rulesAdapter.replaceRules(rules)
    }

    override fun onDestroy() {
        if (::rulesAdapter.isInitialized) {
            rulesAdapter.dispose()
        }
        if (isServiceBound) {
            unbindService(serviceConnection)
            isServiceBound = false
        }
        super.onDestroy()
    }
}
