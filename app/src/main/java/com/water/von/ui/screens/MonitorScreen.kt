package com.water.von.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.water.von.data.AppPreferences
import com.water.von.data.RelaySamplingParams
import com.water.von.ui.viewmodel.ChannelMonitorUiState
import com.water.von.ui.viewmodel.CountdownSpec
import com.water.von.ui.viewmodel.MonitorViewModel
import com.water.von.ui.viewmodel.SamplingCountdownCalculator
import com.water.von.utils.PhotoActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * 主监控页面 MonitorScreen
 * 三段式核心监控：
 * 1. 上部：3 路独立药液卡片（支持多路同时高亮与并发独立总进度条，点击临时插队查看 10 秒）
 * 2. 中部：11 步采样流程折线步骤条（多路活跃时 3 秒自动轮播）与当前聚焦通道的泵/延时倒计时
 * 3. 下部：污水图像快照
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MonitorScreen(viewModel: MonitorViewModel = viewModel()) {
    val channelsState by viewModel.channelsUiState.collectAsState()
    val focusDecision by viewModel.focusDecision.collectAsState()
    val hasReceivedData by viewModel.hasReceivedData.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val stationEnglishName by viewModel.stationEnglishName.collectAsState()
    val photoPath by viewModel.latestPhotoPath.collectAsState()
    val photoReloadVersion by viewModel.photoReloadVersion.collectAsState()
    val isTakingPhoto by viewModel.isTakingPhoto.collectAsState()

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var displayFile by remember { mutableStateOf<File?>(null) }

    fun triggerTakePhoto() {
        if (!viewModel.takePhoto() && !isConnected) {
            Toast.makeText(context, "网络未连接，无法拍照", Toast.LENGTH_SHORT).show()
        }
    }

    // 仅在前台 STARTED 阶段驱动 1 秒倒计时刷新，切后台/切页自动停止
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewModel.onResumeRefresh()
                delay(1000L)
            }
        }
    }

    LaunchedEffect(photoPath, stationEnglishName, photoReloadVersion) {
        displayFile = withContext(Dispatchers.IO) {
            val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
            val imagesDir = File(baseDir, "images")
            if (photoPath != null) {
                val imgFile = File(imagesDir, photoPath!!.substringAfter("images/"))
                if (imgFile.exists()) imgFile else null
            } else {
                val meta = AppPreferences.getInstance(context).getLastPhotoMeta()
                if (meta != null && meta.station == stationEnglishName) {
                    val imgFile = File(imagesDir, meta.relativePath.substringAfter("images/"))
                    if (imgFile.exists()) imgFile else null
                } else {
                    null
                }
            }
        }
    }

    val scrollState = rememberScrollState()
    var showImagePreview by remember { mutableStateOf(false) }
    var showPhotoActionMenu by remember { mutableStateOf(false) }
    var editingChannelId by remember { mutableStateOf<Int?>(null) }
    val focusedChannel = channelsState[focusDecision.focusedChannelId]
        ?: ChannelMonitorUiState(id = 1, name = "次氯酸钠")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. 上部分：3 路独立药液管道监视卡片与并发总进度条
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (channelId in 1..3) {
                val ch = channelsState[channelId]
                    ?: ChannelMonitorUiState(id = channelId, name = MonitorViewModel.CHANNEL_NAMES[channelId] ?: "通道$channelId")
                val isFocused = focusDecision.focusedChannelId == channelId && (ch.active || focusDecision.pinRemainingSec > 0)
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PipeCard(
                        channel = ch,
                        isFocused = isFocused,
                        onClick = { viewModel.onCardClicked(channelId) },
                        onLongClick = { editingChannelId = channelId },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (ch.active && ch.countdown.totalMax > 0) {
                        TotalSamplingProgressBar(ch.countdown)
                    }
                }
            }
        }

        // 2. 中部分：11步采样流程折线步骤条（支持多路 3 秒自动轮播 & 点击插队 10 秒）
        StepProgressBar(
            channel = focusedChannel,
            hasReceivedData = hasReceivedData
        )

        Spacer(modifier = Modifier.height(16.dp))

        // 3. 下部分：污水图像快照监视区
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .height(270.dp),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (displayFile != null) {
                    val imageRequest = remember(displayFile, photoReloadVersion) {
                        ImageRequest.Builder(context)
                            .data(displayFile)
                            .memoryCacheKey("${displayFile!!.absolutePath}_$photoReloadVersion")
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = "污水监测图像快照",
                        modifier = Modifier
                            .fillMaxSize()
                            .combinedClickable(
                                onClick = { showImagePreview = true },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showPhotoActionMenu = true
                                }
                            ),
                        contentScale = ContentScale.Crop
                    )
                    Button(
                        onClick = { triggerTakePhoto() },
                        enabled = !isTakingPhoto,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .height(32.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Black.copy(alpha = 0.55f),
                            disabledContainerColor = Color.Black.copy(alpha = 0.35f)
                        )
                    ) {
                        if (isTakingPhoto) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                color = Color.White,
                                strokeWidth = 1.5.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("拍摄中", fontSize = 11.sp, color = Color.White)
                        } else {
                            Text("📷 单次拍照", fontSize = 11.sp, color = Color.White)
                        }
                    }
                } else {
                    PhotoPlaceholder(
                        onTakePhoto = { triggerTakePhoto() },
                        isTakingPhoto = isTakingPhoto
                    )
                }
            }
        }
    }

    if (showImagePreview && displayFile != null) {
        val file = displayFile
        if (file != null) {
            Dialog(
                onDismissRequest = { showImagePreview = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    var scale by remember { mutableStateOf(1f) }
                    var offsetX by remember { mutableStateOf(0f) }
                    var offsetY by remember { mutableStateOf(0f) }

                    AsyncImage(
                        model = file,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    scale = (scale * zoom).coerceIn(1f, 5f)
                                    if (scale > 1f) {
                                        val maxOffset = (scale - 1) * 1000f
                                        offsetX = (offsetX + pan.x).coerceIn(-maxOffset, maxOffset)
                                        offsetY = (offsetY + pan.y).coerceIn(-maxOffset, maxOffset)
                                    } else {
                                        offsetX = 0f
                                        offsetY = 0f
                                    }
                                }
                            }
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            ),
                        contentScale = ContentScale.Fit
                    )

                    IconButton(
                        onClick = { showImagePreview = false },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(16.dp)
                    ) {
                        Text("✖", color = Color.White, fontSize = 24.sp)
                    }
                }
            }
        }
    }

    if (showPhotoActionMenu && displayFile != null) {
        val file = displayFile!!
        PhotoActionDialog(
            onDismiss = { showPhotoActionMenu = false },
            onShare = {
                showPhotoActionMenu = false
                if (!PhotoActions.sharePhoto(context, file)) {
                    Toast.makeText(context, "无法调起系统分享", Toast.LENGTH_SHORT).show()
                }
            },
            onCopy = {
                showPhotoActionMenu = false
                val ok = PhotoActions.copyPhotoToClipboard(context, file)
                Toast.makeText(
                    context,
                    if (ok) "已复制照片到剪贴板" else "复制照片失败",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onSave = {
                showPhotoActionMenu = false
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        PhotoActions.savePhotoToGallery(context, file)
                    }
                    Toast.makeText(
                        context,
                        if (ok) "已保存至系统相册" else "保存至相册失败",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    editingChannelId?.let { chId ->
        val idx = (chId - 1).coerceIn(0, 2)
        val localParams = remember(chId) { viewModel.getLocalSamplingParams() }
        val chState = channelsState[chId]
        ChannelParamsDialog(
            channelId = chId,
            isConnected = isConnected,
            initialDurationMin = localParams.durationMinutes[idx],
            initialPumpSec = localParams.pumpTimeSeconds[idx],
            hasSample = chState?.hasSample == true,
            isActive = chState?.active == true,
            sampleAgeText = chState?.sampleAgeText.orEmpty(),
            isSampleOverdue = chState?.isSampleOverdue == true,
            onClearBottle = {
                val sent = viewModel.clearBottleSample(chId)
                editingChannelId = null
                Toast.makeText(
                    context,
                    if (sent) "已下发已取瓶指令，等待设备确认同步" else "当前网络未连接，无法同步至设备",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { editingChannelId = null },
            onSave = { durMin, pumpSec ->
                val sent = viewModel.saveAndPublishChannelParams(chId, durMin, pumpSec)
                editingChannelId = null
                Toast.makeText(
                    context,
                    if (sent) "已保存并同步至现场设备" else "已保存至本地，当前网络未连接，暂未同步至设备",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }
}

@Composable
private fun PhotoActionDialog(
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "监测照片操作",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
                HorizontalDivider()
                FilledTonalButton(
                    onClick = onShare,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("📤 分享", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                FilledTonalButton(
                    onClick = onCopy,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("📋 复制", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                FilledTonalButton(
                    onClick = onSave,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("💾 保存", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("取消")
                }
            }
        }
    }
}

@Composable
private fun ChannelParamsDialog(
    channelId: Int,
    isConnected: Boolean,
    initialDurationMin: Int,
    initialPumpSec: Int,
    hasSample: Boolean,
    isActive: Boolean,
    sampleAgeText: String,
    isSampleOverdue: Boolean,
    onClearBottle: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (durationMin: Int, pumpSec: Int) -> Unit
) {
    val idx = (channelId - 1).coerceIn(0, 2)
    val durRange = RelaySamplingParams.durationRangeFor(idx)
    val (badge, name, badgeColor) = when (channelId) {
        1 -> Triple("C1", "次氯酸钠", Color(0xFF2196F3))
        2 -> Triple("C2", "碳源", Color(0xFF4CAF50))
        else -> Triple("C3", "铁盐", Color(0xFFFF9800))
    }

    var durationMin by remember(channelId) {
        mutableStateOf(RelaySamplingParams.clampDuration(idx, initialDurationMin))
    }
    var pumpSec by remember(channelId) {
        mutableStateOf(initialPumpSec.coerceIn(RelaySamplingParams.MIN_PUMP_SEC, RelaySamplingParams.MAX_PUMP_SEC))
    }
    var confirmClear by remember(channelId, hasSample) { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(badge, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    Column {
                        Text(name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(
                            text = "工作参数设置",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HorizontalDivider()

                if (hasSample) {
                    val bottleBg = if (isSampleOverdue) Color(0xFFFFF3E0) else Color(0xFFE0F2F1)
                    val bottleAccent = if (isSampleOverdue) Color(0xFFE65100) else Color(0xFF00796B)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = bottleBg,
                        border = BorderStroke(1.dp, bottleAccent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isSampleOverdue) "🧪 瓶内有样（已超 12 小时）" else "🧪 瓶内有样",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = bottleAccent
                                )
                                if (sampleAgeText.isNotEmpty()) {
                                    Text(
                                        text = sampleAgeText,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = bottleAccent
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    if (!confirmClear) {
                                        confirmClear = true
                                    } else {
                                        onClearBottle()
                                    }
                                },
                                enabled = !isActive && isConnected,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (confirmClear) Color(0xFFD32F2F) else bottleAccent
                                ),
                                modifier = Modifier.fillMaxWidth().height(38.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                val btnLabel = when {
                                    isActive -> "采样进行中，暂不可清空"
                                    !isConnected -> "网络未连接，无法同步清空"
                                    confirmClear -> "再次点击确认已取瓶"
                                    else -> "标记已取瓶（清空瓶态）"
                                }
                                Text(btnLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }

                DialogSliderSection(
                    title = "药液卸载时长",
                    value = durationMin,
                    unit = "分钟",
                    minVal = durRange.first,
                    maxVal = durRange.last,
                    onValueChange = { durationMin = RelaySamplingParams.clampDuration(idx, it) }
                )

                DialogSliderSection(
                    title = "水泵运行时长",
                    value = pumpSec,
                    unit = "秒",
                    minVal = RelaySamplingParams.MIN_PUMP_SEC,
                    maxVal = RelaySamplingParams.MAX_PUMP_SEC,
                    onValueChange = {
                        pumpSec = it.coerceIn(RelaySamplingParams.MIN_PUMP_SEC, RelaySamplingParams.MAX_PUMP_SEC)
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(durationMin, pumpSec) },
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (isConnected) "保存并同步" else "保存至本地",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogSliderSection(
    title: String,
    value: Int,
    unit: String,
    minVal: Int,
    maxVal: Int,
    onValueChange: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "$value $unit",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Slider(
            value = value.coerceIn(minVal, maxVal).toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = minVal.toFloat()..maxVal.toFloat(),
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("$minVal $unit", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$maxVal $unit", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun PhotoPlaceholder(onTakePhoto: () -> Unit, isTakingPhoto: Boolean) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Button(
            onClick = onTakePhoto,
            enabled = !isTakingPhoto,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            modifier = Modifier.height(36.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            )
        ) {
            if (isTakingPhoto) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("拍摄中", fontSize = 11.sp, color = Color.White)
            } else {
                Text("📷 单次拍照", fontSize = 11.sp, color = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PipeCard(
    channel: ChannelMonitorUiState,
    isFocused: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isActive = channel.active
    val hasIdleSample = !isActive && channel.hasSample
    val isOverdueSample = hasIdleSample && channel.isSampleOverdue
    val backgroundColor = when {
        isActive -> MaterialTheme.colorScheme.primaryContainer
        isOverdueSample -> Color(0xFFFFF3E0)
        hasIdleSample -> Color(0xFFE0F2F1)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    }
    val borderStroke = when {
        isFocused -> BorderStroke(2.dp, Color(0xFFFF9800))
        isActive -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        isOverdueSample -> BorderStroke(1.dp, Color(0xFFFB8C00))
        hasIdleSample -> BorderStroke(1.dp, Color(0xFF00897B))
        else -> null
    }
    val pipeColor = when {
        channel.pumpOn -> Color(0xFFFFB300)
        channel.detected -> Color(0xFF2196F3)
        isActive -> MaterialTheme.colorScheme.primary
        isOverdueSample -> Color(0xFFE65100)
        hasIdleSample -> Color(0xFF00796B)
        else -> Color.Gray
    }

    Card(
        modifier = modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(CardDefaults.shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                }
            ),
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        border = borderStroke,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isFocused) 4.dp else 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 6.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(50))
                    .background(pipeColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = when {
                        channel.pumpOn -> "⚡"
                        channel.detected -> "💧"
                        isActive -> "⏳"
                        hasIdleSample -> "🧪"
                        else -> "⚪"
                    },
                    fontSize = 17.sp
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = channel.name,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    isActive -> MaterialTheme.colorScheme.onPrimaryContainer
                    isOverdueSample -> Color(0xFFBF360C)
                    hasIdleSample -> Color(0xFF004D40)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1
            )
            Text(
                text = when {
                    channel.pumpOn -> when (channel.stage) {
                        3 -> "润管中"
                        10 -> "排空中"
                        else -> "抽样中"
                    }
                    channel.detected -> "有水"
                    isActive -> "无水·阶段${channel.stage}"
                    isOverdueSample -> if (channel.sampleAgeText.isNotEmpty()) "超时·${channel.sampleAgeText}" else "超时未取"
                    hasIdleSample -> if (channel.sampleAgeText.isNotEmpty()) "有样·${channel.sampleAgeText}" else "瓶内有样"
                    else -> "空闲"
                },
                fontSize = 9.sp,
                color = when {
                    channel.pumpOn -> Color(0xFFE65100)
                    channel.detected -> Color(0xFF1976D2)
                    isActive -> MaterialTheme.colorScheme.primary
                    isOverdueSample -> Color(0xFFE65100)
                    hasIdleSample -> Color(0xFF00796B)
                    else -> Color.Gray
                },
                maxLines = 1
            )
        }
    }
}

@Composable
fun StepProgressBar(
    channel: ChannelMonitorUiState,
    hasReceivedData: Boolean
) {
    val steps = listOf("空闲", "待稳", "润管", "取头样", "延时", "取中样", "延时", "取尾样", "待空", "排空", "结束")
    val yOffsets = listOf(150.dp, 125.dp, 75.dp, 50.dp, 100.dp, 50.dp, 100.dp, 50.dp, 150.dp, 75.dp, 150.dp)
    val pumpIndices = setOf(2, 3, 5, 7, 9)

    val currentIndex = if (hasReceivedData) channel.stageIndex else -1
    val density = LocalDensity.current
    val progressRowHeight = with(density) { 18.sp.toDp().coerceAtLeast(20.dp) }
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = Color.LightGray.copy(alpha = 0.5f)

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PumpProgressBar(
                stage = channel.stage,
                countdown = channel.countdown,
                isActive = hasReceivedData && channel.countdown.pumpMax > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(progressRowHeight)
            )

            Spacer(modifier = Modifier.height(8.dp))

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
            ) {
                val widthPx = constraints.maxWidth
                val widthDp = with(density) { widthPx.toDp() }

                val stepCount = steps.size
                val stepWidth = widthDp / stepCount
                val nodeRadius = 12.dp

                val points = steps.mapIndexed { index, _ ->
                    val x = stepWidth * index + stepWidth / 2
                    val y = yOffsets[index] + nodeRadius
                    Pair(x, y)
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val path = Path()
                    points.forEachIndexed { index, pair ->
                        val xPx = pair.first.toPx()
                        val yPx = pair.second.toPx()
                        if (index == 0) {
                            path.moveTo(xPx, yPx)
                        } else {
                            path.lineTo(xPx, yPx)
                        }
                    }

                    drawPath(
                        path = path,
                        color = inactiveColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    )

                    if (currentIndex >= 0) {
                        val activePath = Path()
                        val activePointsCount = (currentIndex + 1).coerceAtMost(stepCount)
                        for (i in 0 until activePointsCount) {
                            val xPx = points[i].first.toPx()
                            val yPx = points[i].second.toPx()
                            if (i == 0) {
                                activePath.moveTo(xPx, yPx)
                            } else {
                                activePath.lineTo(xPx, yPx)
                            }
                        }
                        drawPath(
                            path = activePath,
                            color = activeColor,
                            style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                steps.forEachIndexed { index, stepName ->
                    val isCompleted = index < currentIndex
                    val isActive = index == currentIndex

                    val nodeColor = when {
                        isActive -> activeColor
                        isCompleted -> MaterialTheme.colorScheme.secondary
                        else -> Color.Gray.copy(alpha = 0.5f)
                    }

                    val textColor = when {
                        isActive -> {
                            if (index in pumpIndices) {
                                Color(0xFFFFB300)
                            } else {
                                activeColor
                            }
                        }
                        isCompleted -> MaterialTheme.colorScheme.onSurface
                        else -> Color.Gray
                    }

                    val fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal

                    val xPos = stepWidth * index + stepWidth / 2 - nodeRadius
                    val yPos = yOffsets[index]

                    val bubbleTextStyle = TextStyle(
                        fontSize = 10.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.Bold,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both
                        )
                    )
                    val labelTextStyle = TextStyle(
                        fontSize = 9.sp,
                        lineHeight = 11.sp,
                        fontWeight = fontWeight,
                        color = textColor,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both
                        )
                    )

                    Box(
                        modifier = Modifier
                            .offset(x = xPos, y = yPos)
                            .size(24.dp)
                            .clip(RoundedCornerShape(50))
                            .background(nodeColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            color = Color.White,
                            style = bubbleTextStyle
                        )
                    }

                    val nodeDiameter = nodeRadius * 2
                    val sideGap = 3.dp
                    when (index) {
                        1 -> {
                            val rightBottomX = xPos + nodeDiameter - 1.dp
                            val rightBottomY = yPos + nodeDiameter - 2.dp
                            Box(
                                modifier = Modifier
                                    .offset(x = rightBottomX, y = rightBottomY)
                                    .width(32.dp)
                                    .height(14.dp),
                                contentAlignment = Alignment.TopStart
                            ) {
                                Text(
                                    text = stepName,
                                    style = labelTextStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        2 -> {
                            val sideWidth = (xPos - sideGap).coerceAtLeast(24.dp)
                            Box(
                                modifier = Modifier
                                    .offset(x = (xPos - sideGap - sideWidth).coerceAtLeast(0.dp), y = yPos)
                                    .width(sideWidth)
                                    .height(nodeDiameter),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                Text(
                                    text = stepName,
                                    style = labelTextStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        9 -> {
                            val rightStart = xPos + nodeDiameter + sideGap
                            val sideWidth = (widthDp - rightStart).coerceAtLeast(24.dp)
                            Box(
                                modifier = Modifier
                                    .offset(x = rightStart, y = yPos)
                                    .width(sideWidth)
                                    .height(nodeDiameter),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = stepName,
                                    style = labelTextStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        else -> {
                            val textWidth = 50.dp
                            val textXPos = stepWidth * index + stepWidth / 2 - textWidth / 2
                            if (index in setOf(3, 5, 7)) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = textXPos, y = yPos - 18.dp)
                                        .width(textWidth)
                                        .height(14.dp),
                                    contentAlignment = Alignment.BottomCenter
                                ) {
                                    Text(
                                        text = stepName,
                                        style = labelTextStyle,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .offset(x = textXPos, y = yPos + nodeDiameter + 4.dp)
                                        .width(textWidth)
                                        .height(14.dp),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    Text(
                                        text = stepName,
                                        style = labelTextStyle,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            RestProgressBar(
                channelName = channel.name,
                countdown = channel.countdown,
                isActive = hasReceivedData && channel.countdown.restMax > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(progressRowHeight)
            )
        }
    }
}

@Composable
fun TotalSamplingProgressBar(countdown: CountdownSpec) {
    val totalMax = countdown.totalMax
    val totalRemaining = countdown.totalRemaining
    if (totalMax > 0) {
        val progress = totalRemaining.toFloat() / totalMax
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.LightGray.copy(alpha = 0.3f)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${SamplingCountdownCalculator.formatMinutes(totalRemaining)}分 / ${SamplingCountdownCalculator.formatMinutes(totalMax)}分",
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun PumpProgressBar(
    stage: Int,
    countdown: CountdownSpec,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val pumpMax = countdown.pumpMax
    val pumpRemaining = countdown.pumpRemaining
    val active = isActive && pumpMax > 0
    val progress = if (active) (pumpRemaining.toFloat() / pumpMax).coerceIn(0f, 1f) else 0f
    val dimTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f)
    val dimTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val actionLabel = when (stage) {
        3 -> "正在润管"
        10 -> "正在排空"
        else -> "水泵正在取样"
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (active) "$actionLabel ⚡ ${pumpRemaining}/${pumpMax}秒" else "水泵正在取样 ⚡ --/--秒",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) Color(0xFFFFB300) else dimTextColor,
            maxLines = 1,
            softWrap = false
        )
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = if (active) Color(0xFFFFB300) else Color.Transparent,
            trackColor = if (active) Color.LightGray.copy(alpha = 0.3f) else dimTrackColor
        )
    }
}

@Composable
fun RestProgressBar(
    channelName: String,
    countdown: CountdownSpec,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val restMax = countdown.restMax
    val restRemaining = countdown.restRemaining
    val active = isActive && restMax > 0
    val progress = if (active) (restRemaining.toFloat() / restMax).coerceIn(0f, 1f) else 0f
    val dimTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f)
    val dimTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = channelName,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) MaterialTheme.colorScheme.onSurface else dimTextColor,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = if (active) {
                "正在延时 ${SamplingCountdownCalculator.formatMinutes(restRemaining)}/${SamplingCountdownCalculator.formatMinutes(restMax)}分"
            } else {
                "正在延时 --/--分"
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) MaterialTheme.colorScheme.primary else dimTextColor,
            maxLines = 1,
            softWrap = false
        )
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
            trackColor = if (active) Color.LightGray.copy(alpha = 0.3f) else dimTrackColor
        )
    }
}
