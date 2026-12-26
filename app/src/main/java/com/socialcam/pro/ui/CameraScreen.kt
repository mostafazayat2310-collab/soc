package com.socialcam.pro.ui

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.socialcam.pro.video.AudioMode
import com.socialcam.pro.video.RecordingResult
import com.socialcam.pro.video.SocialFilter
import com.socialcam.pro.video.SocialVideoRecorder
import com.socialcam.pro.video.VideoPreset
import java.io.File
import java.util.Locale

@Composable
fun CameraScreen(recorder: SocialVideoRecorder) {
    val context = LocalContext.current
    val isRecording by recorder.isRecording.collectAsState()
    val elapsedSec by recorder.elapsedSec.collectAsState()
    val telemetry by recorder.audioTelemetry.collectAsState()
    val lastResult by recorder.lastResult.collectAsState()
    val statusMsg by recorder.statusMessage.collectAsState()

    var selectedPreset by remember { mutableStateOf(VideoPreset.REELS_30) }
    var selectedAudioMode by remember { mutableStateOf(AudioMode.STREET_AUPHONIC) }
    var selectedFilter by remember { mutableStateOf(SocialFilter.IPHONE_ICE_CLEAN) }
    var smoothStrength by remember { mutableFloatStateOf(SocialFilter.IPHONE_ICE_CLEAN.defaultSmooth) }
    var showSkinSlider by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(true) }
    var torchOn by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0C))
    ) {
        // Live GPU-filtered Camera2 Preview
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                            recorder.updatePreviewSize(width, height)
                            recorder.openCamera(this@apply)
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                            recorder.updatePreviewSize(width, height)
                        }

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                    }
                }
            }
        )

        if (showGrid) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val lineColor = Color.White.copy(alpha = 0.22f)
                val stroke = 1.dp.toPx()
                drawLine(lineColor, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), stroke)
                drawLine(lineColor, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), stroke)
                drawLine(lineColor, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), stroke)
                drawLine(lineColor, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), stroke)
            }
        }

        // Top Scrim & Telemetry
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = Color(0xFF34D399).copy(alpha = 0.45f),
                        shape = RoundedCornerShape(10.dp)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isRecording) Color(0xFFEF4444) else Color(0xFF34D399))
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "H.264 · Rec.709 · ${selectedPreset.fps}fps · ${selectedPreset.bitrateMbps}M",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = { showSkinSlider = !showSkinSlider }) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Skin Smooth",
                            tint = if (showSkinSlider) Color(0xFFF472B6) else Color.White
                        )
                    }
                    IconButton(onClick = { showGrid = !showGrid }) {
                        Icon(
                            imageVector = if (showGrid) Icons.Default.GridOn else Icons.Default.GridOff,
                            contentDescription = "Grid",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { torchOn = recorder.toggleTorch() }) {
                        Icon(
                            imageVector = if (torchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                            contentDescription = "Flash",
                            tint = if (torchOn) Color(0xFFFBBF24) else Color.White
                        )
                    }
                }
            }

            if (isRecording) {
                Spacer(modifier = Modifier.height(6.dp))
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Surface(
                        color = Color(0xFFDC2626),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = String.format(
                                Locale.US,
                                "REC  %02d:%02d",
                                elapsedSec / 60,
                                elapsedSec % 60
                            ),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (statusMsg.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = statusMsg,
                    color = Color(0xFFFCA5A5),
                    fontSize = 11.sp
                )
            }
        }

        // Bottom Studio Control Panel
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f))
                    )
                )
                .padding(horizontal = 14.dp, vertical = 16.dp)
        ) {
            // Optional Live Skin Smoothing Slider
            if (showSkinSlider) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .border(1.dp, Color(0xFFF472B6).copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "تنعيم البشرة (Bilateral)",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${(smoothStrength * 100).toInt()}%",
                                color = Color(0xFFF9A8D4),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = smoothStrength,
                            onValueChange = {
                                smoothStrength = it
                                recorder.setSmoothStrength(it)
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFFF472B6),
                                activeTrackColor = Color(0xFFF472B6),
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                            ),
                            modifier = Modifier.height(26.dp)
                        )
                    }
                }
            }

            // Live Audio DSP / Auphonic Telemetry Bar
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = selectedAudioMode.labelAr,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "NR: -%.0fdB  |  %.1f LUFS",
                                telemetry.noiseReductionDb,
                                telemetry.estimatedLufs
                            ),
                            color = Color(0xFF7DD3FC),
                            fontSize = 11.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    val levelFraction = ((telemetry.outputDb + 60f) / 60f).coerceIn(0f, 1f)
                    val meterColor = when {
                        telemetry.limiterActive || telemetry.outputDb > -2f -> Color(0xFFEF4444)
                        telemetry.outputDb > -12f -> Color(0xFFFBBF24)
                        else -> Color(0xFF34D399)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.15f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(levelFraction)
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(meterColor)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // iPhone-Inspired TikTok Filter Selector Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SocialFilter.entries.forEach { filter ->
                    val selected = filter == selectedFilter
                    val accent = Color(filter.accentHex)
                    Surface(
                        color = if (selected) accent.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.11f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .border(
                                width = if (selected) 1.5.dp else 0.dp,
                                color = if (selected) Color.White else Color.Transparent,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                selectedFilter = filter
                                smoothStrength = filter.defaultSmooth
                                recorder.setFilter(filter)
                                recorder.setSmoothStrength(filter.defaultSmooth)
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) Color.White else accent)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = filter.labelAr,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(7.dp))

            // Audio Studio Mode Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AudioMode.entries.forEach { mode ->
                    val selected = mode == selectedAudioMode
                    Surface(
                        color = if (selected) Color(0xFF0284C7) else Color.White.copy(alpha = 0.11f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.clickable {
                            selectedAudioMode = mode
                            recorder.setAudioMode(mode)
                        }
                    ) {
                        Text(
                            text = mode.labelAr,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(7.dp))

            // Video Social Preset Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoPreset.entries.forEach { preset ->
                    val selected = preset == selectedPreset
                    Surface(
                        color = if (selected) Color(0xFF059669) else Color.White.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.clickable(enabled = !isRecording) {
                            selectedPreset = preset
                            recorder.setPreset(preset)
                        }
                    ) {
                        Text(
                            text = preset.labelAr,
                            color = if (isRecording && !selected) Color.Gray else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Shutter & Flip Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.size(48.dp))

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(74.dp)
                        .clip(CircleShape)
                        .border(4.dp, Color.White, CircleShape)
                        .clickable {
                            if (isRecording) recorder.stopRecording() else recorder.startRecording()
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (isRecording) 28.dp else 58.dp)
                            .clip(if (isRecording) RoundedCornerShape(7.dp) else CircleShape)
                            .background(Color(0xFFEF4444))
                    )
                }

                IconButton(
                    onClick = { recorder.switchCamera() },
                    enabled = !isRecording,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                ) {
                    Icon(
                        imageVector = Icons.Default.Cameraswitch,
                        contentDescription = "Switch Camera",
                        tint = if (isRecording) Color.Gray else Color.White
                    )
                }
            }
        }
    }

    lastResult?.let { result ->
        RecordingDoneDialog(
            result = result,
            filterName = selectedFilter.labelAr,
            onDismiss = { recorder.clearLastResult() },
            onShare = {
                shareVideoFile(context, result.filePath)
            }
        )
    }
}

@Composable
private fun RecordingDoneDialog(
    result: RecordingResult,
    filterName: String,
    onDismiss: () -> Unit,
    onShare: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Color(0xFF141418),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = Color(0xFF34D399)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "تم حفظ الفيديو بنقاء السوشيال",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "الملف: ${result.fileName}",
                    color = Color(0xFFD1D5DB),
                    fontSize = 12.sp
                )
                Text(
                    text = "الفلتر: $filterName",
                    color = Color(0xFFF9A8D4),
                    fontSize = 12.sp
                )
                Text(
                    text = "الإعدادات: H.264 · Rec.709 · ${result.preset.shortSpec}",
                    color = Color(0xFF7DD3FC),
                    fontSize = 12.sp
                )
                Text(
                    text = "الصوت: ${result.audioMode.labelAr} (48kHz / AAC 192kbps)",
                    color = Color(0xFF6EE7B7),
                    fontSize = 12.sp
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "المدة: %.1f ثانية  |  الحجم: %.1f MB",
                        result.durationSec,
                        result.fileSizeMb
                    ),
                    color = Color(0xFFD1D5DB),
                    fontSize = 12.sp
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("إغلاق", color = Color(0xFF9CA3AF))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onShare,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("مشاركة الآن")
                    }
                }
            }
        }
    }
}

private fun shareVideoFile(context: Context, filePath: String) {
    val file = File(filePath)
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "مشاركة الفيديو إلى السوشيال ميديا"))
}
