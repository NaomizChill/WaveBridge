package com.ilya.tvstream.sender.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.shared.protocol.LanQrConnectTarget
import com.ilya.tvstream.shared.protocol.WaveBridgeConnectUri
import java.util.concurrent.atomic.AtomicBoolean

private val QR_DECODE_HINTS = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true,
    DecodeHintType.CHARACTER_SET to "UTF-8"
)

internal class QrScanScratch {
    var yPlane: ByteArray = ByteArray(640 * 480)
    var rowBuf: ByteArray = ByteArray(1024)
    val reader: QRCodeReader = QRCodeReader()
}

internal fun decodeQrTextFromLuminance(
    yData: ByteArray,
    width: Int,
    height: Int,
    reader: QRCodeReader = QRCodeReader()
): String? {
    if (width <= 0 || height <= 0 || yData.size < width * height) return null
    val source = PlanarYUVLuminanceSource(
        yData,
        width,
        height,
        0,
        0,
        width,
        height,
        false
    )
    return runCatching {
        try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), QR_DECODE_HINTS).text
        } finally {
            reader.reset()
        }
    }.getOrNull()
}

internal fun extractTightYPlane(
    buffer: java.nio.ByteBuffer,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
    scratch: QrScanScratch? = null
): ByteArray {
    val needed = width * height
    val out = if (scratch != null) {
        if (scratch.yPlane.size < needed) {
            scratch.yPlane = ByteArray(needed)
        }
        scratch.yPlane
    } else {
        ByteArray(needed)
    }
    val dup = buffer.duplicate()
    dup.clear()
    if (pixelStride == 1 && rowStride == width && dup.remaining() >= needed) {
        dup.get(out, 0, needed)
        return out
    }
    val neededRowBuf = maxOf(rowStride, width * maxOf(pixelStride, 1))
    val rowBuf = if (scratch != null) {
        if (scratch.rowBuf.size < neededRowBuf) {
            scratch.rowBuf = ByteArray(neededRowBuf)
        }
        scratch.rowBuf
    } else {
        ByteArray(neededRowBuf)
    }
    for (y in 0 until height) {
        val rowStart = y * rowStride
        if (rowStart >= dup.limit()) break
        dup.position(rowStart)
        val toRead = minOf(neededRowBuf, dup.remaining())
        dup.get(rowBuf, 0, toRead)
        val dstOffset = y * width
        if (pixelStride == 1) {
            System.arraycopy(rowBuf, 0, out, dstOffset, minOf(width, toRead))
        } else {
            for (x in 0 until width) {
                val srcIdx = x * pixelStride
                out[dstOffset + x] = if (srcIdx < toRead) rowBuf[srcIdx] else 0
            }
        }
    }
    return out
}

@Composable
internal fun QrScannerDialog(
    hasCameraPermission: Boolean,
    showCameraSettingsAction: Boolean,
    onRequestCameraPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onTargetResolved: (LanQrConnectTarget) -> Unit,
    onDismiss: () -> Unit
) {
    var manualInput by rememberSaveable { mutableStateOf("") }
    var inlineError by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    val resolvedOnce = remember { AtomicBoolean(false) }
    val invalidErrorMsg = stringResource(R.string.phone_qr_invalid_error)
    val notWaveBridgeMsg = stringResource(R.string.phone_qr_not_wavebridge)

    fun handleScannedText(rawText: String) {
        val parsed = WaveBridgeConnectUri.parse(rawText)
        if (parsed != null) {
            if (resolvedOnce.compareAndSet(false, true)) {
                onTargetResolved(parsed)
                onDismiss()
            }
        } else {
            inlineError = notWaveBridgeMsg
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .testTag("phone_qr_scanner_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.phone_qr_scanner_title), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (hasCameraPermission && !cameraUnavailable) {
                    Camera2QrPreviewBox(
                        onQrTextDecoded = { rawText -> handleScannedText(rawText) },
                        onCameraError = { cameraUnavailable = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(4f / 3f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black)
                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    )
                    Text(
                        text = stringResource(R.string.phone_qr_camera_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (cameraUnavailable) {
                                stringResource(R.string.phone_qr_camera_unavailable)
                            } else {
                                stringResource(R.string.phone_qr_camera_rationale)
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (!cameraUnavailable) {
                            if (showCameraSettingsAction) {
                                OutlinedButton(
                                    onClick = onOpenAppSettings,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("phone_qr_open_settings")
                                ) {
                                    Text(stringResource(R.string.phone_ota_open_settings))
                                }
                            } else {
                                Button(
                                    onClick = onRequestCameraPermission,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("phone_qr_grant_camera")
                                ) {
                                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.phone_qr_allow_camera))
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = manualInput,
                    onValueChange = {
                        manualInput = it
                        inlineError = null
                    },
                    label = { Text(stringResource(R.string.phone_qr_manual_label)) },
                    placeholder = { Text(stringResource(R.string.phone_qr_manual_placeholder)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("phone_qr_manual_input")
                )

                inlineError?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }

                Button(
                    onClick = {
                        val parsed = WaveBridgeConnectUri.parseQrOrHostInput(manualInput)
                        if (parsed != null) {
                            if (resolvedOnce.compareAndSet(false, true)) {
                                onTargetResolved(parsed)
                                onDismiss()
                            }
                        } else {
                            inlineError = invalidErrorMsg
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("phone_qr_apply_button")
                ) {
                    Text(stringResource(R.string.phone_qr_apply_button))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_close))
            }
        }
    )
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreviewBox(
    onQrTextDecoded: (String) -> Unit,
    onCameraError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val textureView = remember { TextureView(context) }

    DisposableEffect(textureView, lifecycleOwner) {
        val mainHandler = Handler(Looper.getMainLooper())
        val bgThread = HandlerThread("WaveBridgeQrScan").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        val disposed = AtomicBoolean(false)
        val decoding = AtomicBoolean(false)
        val scanScratch = QrScanScratch()
        var cameraOpening = false
        var openedDevice: CameraDevice? = null
        var activeSession: CameraCaptureSession? = null
        var previewSurface: Surface? = null
        var imageReader: ImageReader? = null

        fun stopCameraResources() {
            cameraOpening = false
            runCatching { activeSession?.close() }
            runCatching { openedDevice?.close() }
            runCatching { previewSurface?.release() }
            runCatching { imageReader?.close() }
            activeSession = null
            openedDevice = null
            previewSurface = null
            imageReader = null
        }

        fun cleanup() {
            if (!disposed.compareAndSet(false, true)) return
            textureView.surfaceTextureListener = null
            stopCameraResources()
            bgThread.quitSafely()
        }

        fun startCamera(surfaceTexture: SurfaceTexture) {
            if (disposed.get() || cameraOpening || openedDevice != null) return
            cameraOpening = true
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            val cameraId = runCatching {
                manager?.cameraIdList?.firstOrNull { id ->
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                } ?: manager?.cameraIdList?.firstOrNull()
            }.getOrNull()
            if (manager == null || cameraId == null) {
                cameraOpening = false
                mainHandler.post { if (!disposed.get()) onCameraError() }
                return
            }

            surfaceTexture.setDefaultBufferSize(640, 480)
            val surface = Surface(surfaceTexture).also { previewSurface = it }
            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).also { imageReader = it }
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                var acquired = false
                try {
                    if (disposed.get() || !decoding.compareAndSet(false, true)) return@setOnImageAvailableListener
                    acquired = true
                    val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                    val yBytes = extractTightYPlane(
                        buffer = plane.buffer,
                        width = img.width,
                        height = img.height,
                        rowStride = plane.rowStride,
                        pixelStride = plane.pixelStride,
                        scratch = scanScratch
                    )
                    val text = decodeQrTextFromLuminance(yBytes, img.width, img.height, scanScratch.reader)
                    if (text != null && !disposed.get()) {
                        mainHandler.post { if (!disposed.get()) onQrTextDecoded(text) }
                    }
                } finally {
                    img.close()
                    if (acquired) {
                        decoding.set(false)
                    }
                }
            }, bgHandler)

            runCatching {
                manager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            if (disposed.get()) {
                                cameraOpening = false
                                camera.close()
                                return
                            }
                            openedDevice = camera
                            runCatching {
                                val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(surface)
                                    addTarget(reader.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                }
                                @Suppress("DEPRECATION")
                                camera.createCaptureSession(
                                    listOf(surface, reader.surface),
                                    object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            cameraOpening = false
                                            if (disposed.get()) {
                                                session.close()
                                                return
                                            }
                                            activeSession = session
                                            runCatching { session.setRepeatingRequest(builder.build(), null, bgHandler) }
                                        }

                                        override fun onConfigureFailed(session: CameraCaptureSession) {
                                            cameraOpening = false
                                            mainHandler.post { if (!disposed.get()) onCameraError() }
                                        }
                                    },
                                    bgHandler
                                )
                            }.onFailure {
                                cameraOpening = false
                                mainHandler.post { if (!disposed.get()) onCameraError() }
                            }
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            cameraOpening = false
                            camera.close()
                            if (openedDevice === camera) {
                                openedDevice = null
                            }
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            cameraOpening = false
                            camera.close()
                            if (openedDevice === camera) {
                                openedDevice = null
                            }
                            mainHandler.post { if (!disposed.get()) onCameraError() }
                        }
                    },
                    bgHandler
                )
            }.onFailure {
                cameraOpening = false
                mainHandler.post { if (!disposed.get()) onCameraError() }
            }
        }

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> stopCameraResources()
                Lifecycle.Event.ON_START -> {
                    if (!disposed.get() && textureView.isAvailable) {
                        textureView.surfaceTexture?.let { startCamera(it) }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                startCamera(surface)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stopCameraResources()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        if (textureView.isAvailable) {
            textureView.surfaceTexture?.let { startCamera(it) }
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            cleanup()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { textureView },
            modifier = Modifier.fillMaxSize()
        )
    }
}
