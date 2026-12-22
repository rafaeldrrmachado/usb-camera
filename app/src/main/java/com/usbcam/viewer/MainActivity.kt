package com.usbcam.viewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.hardware.usb.UsbDevice
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.herohan.uvcapp.IImageCapture
import com.herohan.uvcapp.VideoCapture
import com.serenegiant.usb.IButtonCallback
import com.usbcam.viewer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var cameraHelper: ICameraHelper? = null

    private var isSurfaceReady = false
    private var isCameraOpened = false
    private var isRecording = false
    private var isTakingPhoto = false
    private var isStretchToScreen = false
    private var previewWidth = 640
    private var previewHeight = 480
    private var lastHardwareButtonMs = 0L

    private var activeDevice: UsbDevice? = null
    private var pendingDevice: UsbDevice? = null
    private var currentVideoTempFile: File? = null
    private var lastSavedMedia: SavedMedia? = null

    private var recordingStartTimeMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recordingTimerRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsedSec = ((SystemClock.elapsedRealtime() - recordingStartTimeMs) / 1000L).coerceAtLeast(0L)
            val mins = elapsedSec / 60L
            val secs = elapsedSec % 60L
            binding.tvStatus.text = String.format(Locale.US, "REC %02d:%02d", mins, secs)
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (cameraGranted) {
            val target = pendingDevice ?: cameraHelper?.deviceList?.firstOrNull()
            pendingDevice = null
            if (target != null) {
                selectUsbCamera(target)
            }
        } else {
            Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
        }
    }

    private val hardwareButtonCallback = IButtonCallback { _, state ->
        // UVC status packet: state == 1 on button press, 0 on release
        if (state == 1) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHardwareButtonMs >= BUTTON_DEBOUNCE_MS) {
                lastHardwareButtonMs = now
                runOnUiThread { takePhoto() }
            }
        }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            isSurfaceReady = true
            cameraHelper?.addSurface(holder.surface, false)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            isSurfaceReady = false
            cameraHelper?.removeSurface(holder.surface)
        }
    }

    private val stateCallback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            runOnUiThread {
                updateStatus(getString(R.string.status_connecting), R.color.accent_amber)
                if (hasCameraPermission()) {
                    selectUsbCamera(device)
                } else {
                    pendingDevice = device
                    requestRequiredPermissions()
                }
            }
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            cameraHelper?.openCamera()
        }

        override fun onCameraOpen(device: UsbDevice) {
            activeDevice = device
            isCameraOpened = true

            val helper = cameraHelper ?: return
            helper.setButtonCallback(hardwareButtonCallback)
            helper.startPreview()

            val size = helper.previewSize
            runOnUiThread {
                if (size != null && size.width > 0 && size.height > 0) {
                    previewWidth = size.width
                    previewHeight = size.height
                }
                applyPreviewScaleMode()
                if (isSurfaceReady) {
                    helper.addSurface(binding.svCameraPreview.holder.surface, false)
                }
                binding.llEmptyState.visibility = View.GONE
                setCaptureControlsEnabled(true)
                updateLiveStatus(device, size?.width, size?.height)
            }
        }

        override fun onCameraClose(device: UsbDevice) {
            cameraHelper?.setButtonCallback(null)
            if (isRecording) {
                stopRecordingUiOnly()
            }
            if (isSurfaceReady) {
                cameraHelper?.removeSurface(binding.svCameraPreview.holder.surface)
            }
            isCameraOpened = false
            activeDevice = null

            runOnUiThread {
                setCaptureControlsEnabled(false)
                binding.llEmptyState.visibility = View.VISIBLE
                updateStatus(getString(R.string.status_waiting), R.color.accent_gray)
            }
        }

        override fun onDeviceClose(device: UsbDevice) = Unit

        override fun onDetach(device: UsbDevice) {
            if (device == activeDevice) {
                cameraHelper?.closeCamera()
            }
        }

        override fun onCancel(device: UsbDevice) {
            runOnUiThread {
                updateStatus(getString(R.string.status_waiting), R.color.accent_gray)
                Toast.makeText(this@MainActivity, "USB camera permission was cancelled.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        setupViews()
        requestRequiredPermissions()
    }

    override fun onStart() {
        super.onStart()
        initCameraHelper()
    }

    override fun onStop() {
        if (isRecording) {
            stopVideoRecording()
        }
        releaseCameraHelper()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAMERA && event?.repeatCount == 0 && isCameraOpened) {
            takePhoto()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(
                binding.topBar.paddingLeft,
                bars.top + dp(12),
                binding.topBar.paddingRight,
                dp(12)
            )
            binding.bottomBar.setPadding(
                binding.bottomBar.paddingLeft,
                dp(20),
                binding.bottomBar.paddingRight,
                bars.bottom + dp(20)
            )
            insets
        }
    }

    private fun setupViews() {
        isStretchToScreen = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getBoolean(KEY_STRETCH_TO_SCREEN, false)
        applyPreviewScaleMode()
        binding.svCameraPreview.holder.addCallback(surfaceCallback)

        binding.btnScaleMode.setOnClickListener { togglePreviewScaleMode() }
        binding.btnReconnect.setOnClickListener { showOrSelectUsbCamera() }
        binding.btnSelectCamera.setOnClickListener { showOrSelectUsbCamera() }
        binding.btnCapturePhoto.setOnClickListener { takePhoto() }
        binding.btnRecordVideo.setOnClickListener { toggleVideoRecording() }
        binding.btnGallery.setOnClickListener { openLastCapture() }
    }

    private fun togglePreviewScaleMode() {
        isStretchToScreen = !isStretchToScreen
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_STRETCH_TO_SCREEN, isStretchToScreen)
            .apply()
        applyPreviewScaleMode()
        val toastRes = if (isStretchToScreen) R.string.toast_mode_stretch else R.string.toast_mode_fit
        Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
    }

    private fun applyPreviewScaleMode() {
        if (isStretchToScreen) {
            binding.svCameraPreview.setAspectRatio(0.0)
            binding.tvScaleMode.setText(R.string.mode_stretch)
            binding.ivScaleMode.setImageResource(R.drawable.ic_stretch_screen)
        } else {
            binding.svCameraPreview.setAspectRatio(previewWidth, previewHeight)
            binding.tvScaleMode.setText(R.string.mode_fit)
            binding.ivScaleMode.setImageResource(R.drawable.ic_fit_screen)
        }
    }

    private fun initCameraHelper() {
        if (cameraHelper != null) return
        val helper = CameraHelper()
        helper.setStateCallback(stateCallback)
        cameraHelper = helper

        val devices = helper.deviceList
        if (!devices.isNullOrEmpty()) {
            if (hasCameraPermission()) {
                selectUsbCamera(devices.first())
            } else {
                pendingDevice = devices.first()
            }
        }
    }

    private fun releaseCameraHelper() {
        mainHandler.removeCallbacks(recordingTimerRunnable)
        isRecording = false
        isCameraOpened = false
        activeDevice = null

        cameraHelper?.let { helper ->
            helper.setButtonCallback(null)
            if (isSurfaceReady) {
                helper.removeSurface(binding.svCameraPreview.holder.surface)
            }
            helper.release()
        }
        cameraHelper = null
    }

    private fun selectUsbCamera(device: UsbDevice) {
        updateStatus(getString(R.string.status_connecting), R.color.accent_amber)
        cameraHelper?.selectDevice(device)
    }

    private fun showOrSelectUsbCamera() {
        if (!hasCameraPermission()) {
            requestRequiredPermissions()
            return
        }
        val devices = cameraHelper?.deviceList.orEmpty()
        if (devices.isEmpty()) {
            Toast.makeText(this, R.string.no_usb_camera_found, Toast.LENGTH_SHORT).show()
            return
        }
        if (devices.size == 1) {
            selectUsbCamera(devices.first())
            return
        }
        val labels = devices.map { dev ->
            val name = dev.productName?.takeIf { it.isNotBlank() } ?: dev.deviceName
            "$name (${String.format("%04X:%04X", dev.vendorId, dev.productId)})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Select USB-C Camera")
            .setItems(labels) { _, which ->
                selectUsbCamera(devices[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun takePhoto() {
        val helper = cameraHelper ?: return
        if (!isCameraOpened || isTakingPhoto) return
        isTakingPhoto = true

        triggerShutterFlash()

        val tempFile = File(cacheDir, MediaStoreHelper.createTimestampName("TMP_IMG", "jpg"))
        val options = IImageCapture.OutputFileOptions.Builder(tempFile).build()

        helper.takePicture(options, object : IImageCapture.OnImageCaptureCallback {
            override fun onImageSaved(outputFileResults: IImageCapture.OutputFileResults) {
                lifecycleScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        MediaStoreHelper.savePhotoToGallery(this@MainActivity, tempFile)
                    }
                    isTakingPhoto = false
                    if (saved != null) {
                        lastSavedMedia = saved
                        updateGalleryThumb(saved)
                        Toast.makeText(this@MainActivity, R.string.photo_saved, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Failed to save photo.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            override fun onError(imageCaptureError: Int, message: String, cause: Throwable?) {
                runOnUiThread {
                    isTakingPhoto = false
                    Toast.makeText(this@MainActivity, "Photo capture failed: $message", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun toggleVideoRecording() {
        if (!isCameraOpened) return
        if (isRecording) {
            stopVideoRecording()
        } else {
            startVideoRecording()
        }
    }

    private fun startVideoRecording() {
        val helper = cameraHelper ?: return
        if (isRecording) return

        val tempFile = File(cacheDir, MediaStoreHelper.createTimestampName("TMP_VID", "mp4"))
        currentVideoTempFile = tempFile

        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        helper.setVideoCaptureConfig(
            helper.videoCaptureConfig
                .setAudioCaptureEnable(hasAudio)
                .setBitRate(4 * 1024 * 1024)
                .setVideoFrameRate(30)
                .setIFrameInterval(1)
        )

        val options = VideoCapture.OutputFileOptions.Builder(tempFile).build()

        helper.startRecording(options, object : VideoCapture.OnVideoCaptureCallback {
            override fun onStart() {
                runOnUiThread {
                    isRecording = true
                    recordingStartTimeMs = SystemClock.elapsedRealtime()
                    binding.btnRecordVideo.setBackgroundResource(R.drawable.bg_video_btn_recording)
                    binding.tvRecordLabel.text = "STOP"
                    binding.tvRecordLabel.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_red))
                    setStatusDotColor(R.color.accent_red)
                    mainHandler.removeCallbacks(recordingTimerRunnable)
                    mainHandler.post(recordingTimerRunnable)
                }
            }

            override fun onVideoSaved(outputFileResults: VideoCapture.OutputFileResults) {
                val fileToSave = currentVideoTempFile ?: tempFile
                currentVideoTempFile = null

                lifecycleScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        MediaStoreHelper.saveVideoToGallery(this@MainActivity, fileToSave)
                    }
                    stopRecordingUiOnly()
                    if (saved != null) {
                        lastSavedMedia = saved
                        updateGalleryThumb(saved)
                        Toast.makeText(this@MainActivity, R.string.video_saved, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Failed to save video.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            override fun onError(videoCaptureError: Int, message: String, cause: Throwable?) {
                runOnUiThread {
                    currentVideoTempFile?.delete()
                    currentVideoTempFile = null
                    stopRecordingUiOnly()
                    Toast.makeText(this@MainActivity, "Video recording error: $message", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun stopVideoRecording() {
        if (!isRecording) return
        cameraHelper?.stopRecording()
    }

    private fun stopRecordingUiOnly() {
        isRecording = false
        mainHandler.removeCallbacks(recordingTimerRunnable)
        binding.btnRecordVideo.setBackgroundResource(R.drawable.bg_video_btn_idle)
        binding.tvRecordLabel.text = "REC"
        binding.tvRecordLabel.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        if (isCameraOpened) {
            val size = cameraHelper?.previewSize
            updateLiveStatus(activeDevice, size?.width, size?.height)
        }
    }

    private fun openLastCapture() {
        val media = lastSavedMedia
        if (media == null) {
            val galleryIntent = Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
            }
            try {
                startActivity(galleryIntent)
            } catch (_: Exception) {
                Toast.makeText(this, "Take a photo or record a video first.", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(media.uri, media.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No app available to open this capture.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateGalleryThumb(media: SavedMedia) {
        lifecycleScope.launch {
            val thumb = withContext(Dispatchers.IO) {
                MediaStoreHelper.loadThumbnail(this@MainActivity, media)
            }
            if (thumb != null) {
                binding.btnGallery.setPadding(0, 0, 0, 0)
                binding.btnGallery.setImageBitmap(thumb)
            }
        }
    }

    private fun triggerShutterFlash() {
        binding.vShutterFlash.visibility = View.VISIBLE
        binding.vShutterFlash.alpha = 0.7f
        binding.vShutterFlash.animate()
            .alpha(0f)
            .setDuration(160L)
            .withEndAction { binding.vShutterFlash.visibility = View.GONE }
            .start()
    }

    private fun setCaptureControlsEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1.0f else 0.4f
        binding.btnCapturePhoto.isEnabled = enabled
        binding.btnCapturePhoto.alpha = alpha
        binding.btnRecordVideo.isEnabled = enabled
        binding.btnRecordVideo.alpha = alpha
    }

    private fun updateLiveStatus(device: UsbDevice?, width: Int?, height: Int?) {
        val name = device?.productName?.takeIf { it.isNotBlank() } ?: getString(R.string.status_live)
        val res = if (width != null && height != null && width > 0 && height > 0) " · ${width}×${height}" else ""
        updateStatus("$name$res", R.color.accent_green)
    }

    private fun updateStatus(text: String, dotColorRes: Int) {
        binding.tvStatus.text = text
        setStatusDotColor(dotColorRes)
    }

    private fun setStatusDotColor(colorRes: Int) {
        binding.vStatusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestRequiredPermissions() {
        val needed = mutableListOf<String>()
        if (!hasCameraPermission()) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS_NAME = "usb_camera_prefs"
        private const val KEY_STRETCH_TO_SCREEN = "stretch_to_screen"
        private const val BUTTON_DEBOUNCE_MS = 600L
    }
}
