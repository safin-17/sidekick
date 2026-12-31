package com.safin.sidekick.ui.qr

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.safin.sidekick.data.PairingQrPayload
import com.safin.sidekick.ui.theme.LiquidTokens
import com.safin.sidekick.ui.theme.liquidGlassCard
import java.util.concurrent.Executors

@Composable
fun QrScannerDialog(
    hasCameraPermission: Boolean,
    onRequestCamera: () -> Unit,
    onDismiss: () -> Unit,
    onPaired: (PairingQrPayload) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf("18420") }
    var manualToken by remember { mutableStateOf("") }
    var showManual by remember { mutableStateOf(!hasCameraPermission) }
    var handled by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(28.dp), elevated = true)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Scan PC QR Code",
                color = LiquidTokens.OnSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )

            if (!showManual && hasCameraPermission) {
                val executor = remember { Executors.newSingleThreadExecutor() }
                val scanner = remember { BarcodeScanning.getClient() }
                DisposableEffect(Unit) {
                    onDispose {
                        scanner.close()
                        executor.shutdown()
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx)
                            val future = ProcessCameraProvider.getInstance(ctx)
                            future.addListener({
                                val provider = future.get()
                                val preview = Preview.Builder().build().also {
                                    it.setSurfaceProvider(previewView.surfaceProvider)
                                }
                                val analysis = ImageAnalysis.Builder()
                                    .setTargetResolution(Size(1280, 720))
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                analysis.setAnalyzer(executor) { imageProxy ->
                                    val mediaImage = imageProxy.image
                                    if (mediaImage != null && !handled) {
                                        val input = InputImage.fromMediaImage(
                                            mediaImage,
                                            imageProxy.imageInfo.rotationDegrees
                                        )
                                        scanner.process(input)
                                            .addOnSuccessListener { codes ->
                                                val raw = codes.firstOrNull {
                                                    it.valueType == Barcode.TYPE_TEXT || it.rawValue != null
                                                }?.rawValue
                                                val parsed = raw?.let { PairingQrPayload.parse(it) }
                                                if (parsed != null && !handled) {
                                                    handled = true
                                                    onPaired(parsed)
                                                }
                                            }
                                            .addOnCompleteListener { imageProxy.close() }
                                    } else {
                                        imageProxy.close()
                                    }
                                }
                                runCatching {
                                    provider.unbindAll()
                                    provider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis
                                    )
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        }
                    )
                }
                Text(
                    text = "Point your camera at the QR code on SideKick Companion for Windows.",
                    color = LiquidTokens.OnSurfaceVariant,
                    fontSize = 12.sp
                )
            } else if (!showManual) {
                Button(
                    onClick = onRequestCamera,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LiquidTokens.Primary,
                        contentColor = LiquidTokens.OnPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Allow Camera Permission")
                }
            } else {
                OutlinedTextField(
                    value = manualHost,
                    onValueChange = { manualHost = it },
                    label = { Text("PC LAN IP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = manualPort,
                    onValueChange = { manualPort = it },
                    label = { Text("Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = manualToken,
                    onValueChange = { manualToken = it },
                    label = { Text("Pairing Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val port = manualPort.toIntOrNull() ?: 18420
                        if (manualHost.isNotBlank() && manualToken.length >= 16) {
                            onPaired(PairingQrPayload(host = manualHost.trim(), port = port, token = manualToken.trim()))
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LiquidTokens.Primary,
                        contentColor = LiquidTokens.OnPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Connect Manually")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = { showManual = !showManual }) {
                    Text(if (showManual) "Use Camera" else "Enter Manually", color = LiquidTokens.Primary)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = LiquidTokens.OnSurfaceVariant)
                }
            }
        }
    }
}
