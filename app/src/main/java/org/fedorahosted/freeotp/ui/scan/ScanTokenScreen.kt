package org.fedorahosted.freeotp.ui.scan

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.ui.components.UiTestTags
import org.fedorahosted.freeotp.ui.theme.ScanScrimColor
import org.fedorahosted.freeotp.util.TokenQRCodeDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

private const val TAG = "ScanTokenScreen"
private val ANY_CAMERA_SELECTOR: CameraSelector = CameraSelector.Builder().build()

object ScanTokenConfig {
    @VisibleForTesting
    @Volatile
    var simulatedQrTextForTest: String? = null
}

internal enum class CameraChoice {
    BACK,
    FRONT,
    ANY,
    NONE,
}

internal fun chooseCameraChoice(
    hasBackCamera: Boolean,
    hasFrontCamera: Boolean,
    hasAnyCamera: Boolean,
): CameraChoice {
    return when {
        hasBackCamera -> CameraChoice.BACK
        hasFrontCamera -> CameraChoice.FRONT
        hasAnyCamera -> CameraChoice.ANY
        else -> CameraChoice.NONE
    }
}

@Composable
fun ScanTokenScreen(
    tokenQRCodeDecoder: TokenQRCodeDecoder,
    executorService: ExecutorService,
    onNavigateBack: () -> Unit,
    onQrScanned: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    isDecodingPickedImage: Boolean = false,
    onPickQrImage: () -> Unit = {},
    onShowSnackbar: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val currentOnNavigateBack by rememberUpdatedState(onNavigateBack)
    val currentOnQrScanned by rememberUpdatedState(onQrScanned)
    val currentOnShowSnackbar by rememberUpdatedState(onShowSnackbar)
    val currentIsDecodingPickedImage by rememberUpdatedState(isDecodingPickedImage)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraUnavailableMessageRes by remember { mutableStateOf<Int?>(null) }

    val foundTokenFlag = remember { AtomicBoolean(false) }
    val lastInvalidFeedbackMs = remember { AtomicLong(0L) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    BackHandler(enabled = isDecodingPickedImage) {
        snackbarHostState.currentSnackbarData?.dismiss()
        onNavigateBack()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            cameraUnavailableMessageRes = null
            hasCameraPermission = true
        } else {
            cameraUnavailableMessageRes = R.string.camera_permission_denied_text
            currentOnShowSnackbar(R.string.camera_permission_denied_text)
        }
    }

    fun processScannedQrText(qrText: String) {
        try {
            val uri = qrText.trim().toUri()
            OtpTokenFactory.createFromUri(uri)
            snackbarHostState.currentSnackbarData?.dismiss()
            currentOnNavigateBack()
            currentOnQrScanned(uri)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid token URI scanned", e)
            val now = SystemClock.elapsedRealtime()
            if (now - lastInvalidFeedbackMs.get() > 2_500L) {
                lastInvalidFeedbackMs.set(now)
                currentOnShowSnackbar(R.string.invalid_token_uri_received)
            }
            foundTokenFlag.set(false)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        val simulated = ScanTokenConfig.simulatedQrTextForTest
        if (simulated != null && foundTokenFlag.compareAndSet(false, true)) {
            ScanTokenConfig.simulatedQrTextForTest = null
            processScannedQrText(simulated)
        }
    }

    DisposableEffect(hasCameraPermission, previewViewRef, lifecycleOwner) {
        val activePreviewView = previewViewRef
        var boundProvider: ProcessCameraProvider? = null
        val displayManager = context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as? android.hardware.display.DisplayManager
        var displayListener: android.hardware.display.DisplayManager.DisplayListener? = null

        if (
            hasCameraPermission &&
            activePreviewView != null &&
            ScanTokenConfig.simulatedQrTextForTest == null &&
            !foundTokenFlag.get()
        ) {
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            cameraProviderFuture.addListener(
                {
                    if (foundTokenFlag.get() || ScanTokenConfig.simulatedQrTextForTest != null) {
                        return@addListener
                    }
                    try {
                        val cameraProvider = cameraProviderFuture.get()
                        boundProvider = cameraProvider
                        val choice = chooseCameraChoice(
                            hasBackCamera = runCatching {
                                cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                            }.getOrDefault(false),
                            hasFrontCamera = runCatching {
                                cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                            }.getOrDefault(false),
                            hasAnyCamera = cameraProvider.availableCameraInfos.isNotEmpty(),
                        )
                        val selector = when (choice) {
                            CameraChoice.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
                            CameraChoice.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
                            CameraChoice.ANY -> ANY_CAMERA_SELECTOR
                            CameraChoice.NONE -> null
                        }
                        if (selector == null) {
                            if (!foundTokenFlag.get()) {
                                cameraUnavailableMessageRes = R.string.error_camera_open
                                currentOnShowSnackbar(R.string.error_camera_open)
                            }
                            return@addListener
                        }

                        val initialRotation = activePreviewView.display?.rotation ?: Surface.ROTATION_0
                        val resolutionSelector = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .build()

                        val preview = Preview.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .setTargetRotation(initialRotation)
                            .build()
                        preview.setSurfaceProvider(activePreviewView.surfaceProvider)

                        val imageAnalysis = ImageAnalysis.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .setTargetRotation(initialRotation)
                            .build()

                        if (displayManager != null) {
                            val listener = object : android.hardware.display.DisplayManager.DisplayListener {
                                override fun onDisplayAdded(displayId: Int) = Unit
                                override fun onDisplayRemoved(displayId: Int) = Unit
                                override fun onDisplayChanged(displayId: Int) {
                                    val viewDisplay = activePreviewView.display ?: return
                                    if (viewDisplay.displayId == displayId) {
                                        val nextRotation = viewDisplay.rotation
                                        preview.targetRotation = nextRotation
                                        imageAnalysis.targetRotation = nextRotation
                                    }
                                }
                            }
                            displayListener = listener
                            displayManager.registerDisplayListener(
                                listener,
                                android.os.Handler(android.os.Looper.getMainLooper()),
                            )
                        }

                        imageAnalysis.setAnalyzer(executorService) { imageProxy: ImageProxy ->
                            if (foundTokenFlag.get() || currentIsDecodingPickedImage) {
                                imageProxy.close()
                                return@setAnalyzer
                            }
                            val qrText = try {
                                tokenQRCodeDecoder.parseQRCode(imageProxy)
                            } finally {
                                imageProxy.close()
                            } ?: return@setAnalyzer

                            if (!foundTokenFlag.compareAndSet(false, true)) {
                                return@setAnalyzer
                            }

                            coroutineScope.launch(Dispatchers.Main.immediate) {
                                processScannedQrText(qrText)
                            }
                        }

                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start and bind camera", e)
                        if (!foundTokenFlag.get()) {
                            cameraUnavailableMessageRes = R.string.error_camera_open
                            currentOnShowSnackbar(R.string.error_camera_open)
                        }
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }

        onDispose {
            displayListener?.let { listener ->
                runCatching { displayManager?.unregisterDisplayListener(listener) }
            }
            runCatching { boundProvider?.unbindAll() }
        }
    }

    val accentColor = MaterialTheme.colorScheme.primaryContainer
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCameraPermission && cameraUnavailableMessageRes == null) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(UiTestTags.SCAN_PREVIEW),
            )
        }

        val fallbackMessageRes = cameraUnavailableMessageRes
        if (fallbackMessageRes != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_qr_code_24px),
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(56.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(fallbackMessageRes),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.88f),
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            // Translucent scrim + centered square rounded scan reticle
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .testTag(UiTestTags.SCAN_RETICLE),
            ) {
                drawRect(color = ScanScrimColor)

                val minDim = min(size.width, size.height)
                val windowSide = (minDim - 112.dp.toPx()).coerceAtLeast(180.dp.toPx())
                val left = (size.width - windowSide) / 2f
                val top = (size.height - windowSide) / 2f
                val cornerRadiusPx = 24.dp.toPx()

                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = Offset(left, top),
                    size = Size(windowSide, windowSide),
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    blendMode = BlendMode.Clear,
                )

                drawRoundRect(
                    color = Color.White.copy(alpha = 0.72f),
                    topLeft = Offset(left, top),
                    size = Size(windowSide, windowSide),
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    style = Stroke(width = 2.dp.toPx()),
                )

                // Crisp corner bracket highlights
                val bracketLength = 28.dp.toPx()
                val bracketStroke = 4.dp.toPx()
                val right = left + windowSide
                val bottom = top + windowSide

                // Top-left
                drawLine(accentColor, Offset(left, top + cornerRadiusPx), Offset(left, top + cornerRadiusPx + bracketLength), bracketStroke, StrokeCap.Round)
                drawLine(accentColor, Offset(left + cornerRadiusPx, top), Offset(left + cornerRadiusPx + bracketLength, top), bracketStroke, StrokeCap.Round)
                // Top-right
                drawLine(accentColor, Offset(right, top + cornerRadiusPx), Offset(right, top + cornerRadiusPx + bracketLength), bracketStroke, StrokeCap.Round)
                drawLine(accentColor, Offset(right - cornerRadiusPx, top), Offset(right - cornerRadiusPx - bracketLength, top), bracketStroke, StrokeCap.Round)
                // Bottom-left
                drawLine(accentColor, Offset(left, bottom - cornerRadiusPx), Offset(left, bottom - cornerRadiusPx - bracketLength), bracketStroke, StrokeCap.Round)
                drawLine(accentColor, Offset(left + cornerRadiusPx, bottom), Offset(left + cornerRadiusPx + bracketLength, bottom), bracketStroke, StrokeCap.Round)
                // Bottom-right
                drawLine(accentColor, Offset(right, bottom - cornerRadiusPx), Offset(right, bottom - cornerRadiusPx - bracketLength), bracketStroke, StrokeCap.Round)
                drawLine(accentColor, Offset(right - cornerRadiusPx, bottom), Offset(right - cornerRadiusPx - bracketLength, bottom), bracketStroke, StrokeCap.Round)
            }
        }

        Box(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(16.dp)
                .align(Alignment.TopStart),
        ) {
            FilledTonalIconButton(
                onClick = {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    onNavigateBack()
                },
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .size(44.dp)
                    .testTag(UiTestTags.SCAN_BACK_BUTTON),
            ) {
                Icon(
                    painter = painterResource(R.drawable.arrow_back_24px),
                    contentDescription = stringResource(R.string.cancel_text),
                )
            }
        }

        if (isLandscape) {
            PickQrImageButton(
                isDecoding = isDecodingPickedImage,
                onClick = onPickQrImage,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(16.dp),
            )

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.systemBars),
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SnackbarHost(hostState = snackbarHostState)
                Spacer(modifier = Modifier.height(12.dp))
                PickQrImageButton(
                    isDecoding = isDecodingPickedImage,
                    onClick = onPickQrImage,
                )
            }
        }
    }
}

@Composable
private fun PickQrImageButton(
    isDecoding: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = !isDecoding,
        shape = RoundedCornerShape(22.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.60f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.60f),
        ),
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .testTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON),
    ) {
        if (isDecoding) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_image_24px),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.pick_image_file),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
