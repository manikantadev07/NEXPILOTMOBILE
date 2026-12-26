package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.CommandOutcomeStatus
import com.example.data.VoiceCommandRecord
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.AccentDeepViolet
import com.example.ui.theme.AccentViolet
import com.example.ui.theme.CoolSilver
import com.example.ui.theme.CrispWhite
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.DarkGlassElevated
import com.example.ui.theme.DarkGlassSurface
import com.example.ui.theme.EmeraldGranted
import com.example.ui.theme.InterFont
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.OledBlack
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.PureWhite
import com.example.ui.theme.SubtleBorder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HistoryFilter(val label: String) {
    ALL("All"),
    MULTI_STEP("Multi-Step"),
    INSTANT("Instant"),
    CANCELLED("Cancelled"),
}

@Composable
fun VoiceHistoryScreen(
    records: List<VoiceCommandRecord>,
    isServiceActive: Boolean,
    onBackClick: () -> Unit,
    onClearHistory: () -> Unit,
    onRerunCommand: (String) -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(HistoryFilter.ALL) }
    var showClearDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val copiedMessage = stringResource(R.string.history_copied)

    val filteredRecords = remember(records, searchQuery, selectedFilter) {
        val query = searchQuery.trim().lowercase(Locale.ROOT)
        records.filter { rec ->
            val matchesFilter = when (selectedFilter) {
                HistoryFilter.ALL -> true
                HistoryFilter.MULTI_STEP -> !rec.isFastPath
                HistoryFilter.INSTANT -> rec.isFastPath
                HistoryFilter.CANCELLED -> rec.status == CommandOutcomeStatus.CANCELLED ||
                    rec.status == CommandOutcomeStatus.FAILED
            }
            val matchesSearch = if (query.isEmpty()) {
                true
            } else {
                rec.commandText.lowercase(Locale.ROOT).contains(query) ||
                    rec.outcomeSummary.lowercase(Locale.ROOT).contains(query) ||
                    rec.steps.any { it.lowercase(Locale.ROOT).contains(query) }
            }
            matchesFilter && matchesSearch
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        // Subtle ambient OLED violet-to-cyan glow behind header
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        AccentDeepViolet.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.25f, size.height * 0.18f),
                    radius = size.width * 0.6f,
                ),
                radius = size.width * 0.6f,
                center = Offset(size.width * 0.25f, size.height * 0.18f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        AccentCyan.copy(alpha = 0.12f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.78f, size.height * 0.15f),
                    radius = size.width * 0.55f,
                ),
                radius = size.width * 0.55f,
                center = Offset(size.width * 0.78f, size.height * 0.15f),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.testTag("history_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back_button),
                        tint = CrispWhite,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.history_title),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        color = PureWhite,
                    )
                    Text(
                        text = if (records.size == 1) "1 recent command" else "${records.size} recent commands",
                        fontFamily = InterFont,
                        fontSize = 12.5.sp,
                        color = CoolSilver,
                    )
                }

                if (records.isNotEmpty()) {
                    IconButton(
                        onClick = { showClearDialog = true },
                        modifier = Modifier.testTag("history_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_history),
                            tint = Color(0xFFFCA5A5),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            // Search input pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(48.dp)
                    .background(DarkGlassSurface, RoundedCornerShape(16.dp))
                    .border(1.dp, SubtleBorder, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MutedSlate,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.history_search_placeholder),
                            fontFamily = InterFont,
                            fontSize = 14.sp,
                            color = MutedSlate,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = InterFont,
                            fontSize = 14.sp,
                            color = CrispWhite,
                        ),
                        cursorBrush = SolidColor(AccentCyan),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_search_input"),
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.testTag("history_clear_search_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.btn_cancel),
                            tint = CoolSilver,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Filter pills row
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(HistoryFilter.entries) { filter ->
                    val selected = filter == selectedFilter
                    Surface(
                        onClick = { selectedFilter = filter },
                        shape = RoundedCornerShape(22.dp),
                        color = if (selected) PureWhite else DarkGlassElevated,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) PureWhite else SubtleBorder,
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_filter_${filter.name.lowercase(Locale.ROOT)}"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = filter.label,
                                fontFamily = PlusJakartaSans,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = if (selected) OledBlack else CrispWhite,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Scrollable command & action log
            if (filteredRecords.isEmpty()) {
                HistoryEmptyState(
                    hasAnyRecords = records.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("voice_history_list"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = 28.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = filteredRecords,
                        key = { it.id },
                    ) { record ->
                        HistoryRecordCard(
                            record = record,
                            isServiceActive = isServiceActive,
                            onCopy = {
                                clipboardManager.setText(AnnotatedString(record.commandText))
                                scope.launch {
                                    snackbarHostState.showSnackbar(copiedMessage)
                                }
                            },
                            onRerun = {
                                onRerunCommand(record.commandText)
                            },
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = Color(0xFF141822),
            titleContentColor = PureWhite,
            textContentColor = CoolSilver,
            title = {
                Text(
                    text = stringResource(R.string.history_clear_title),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.history_clear_body),
                    fontFamily = InterFont,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = DangerCoral),
                    modifier = Modifier.testTag("confirm_clear_history_button"),
                ) {
                    Text(
                        text = stringResource(R.string.history_clear_confirm),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearDialog = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = CrispWhite),
                ) {
                    Text(
                        text = stringResource(R.string.btn_cancel),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
        )
    }
}

@Composable
private fun HistoryRecordCard(
    record: VoiceCommandRecord,
    isServiceActive: Boolean,
    onCopy: () -> Unit,
    onRerun: () -> Unit,
) {
    var expanded by remember(record.id) { mutableStateOf(record.steps.size <= 3) }

    val statusColor = when (record.status) {
        CommandOutcomeStatus.COMPLETED -> EmeraldGranted
        CommandOutcomeStatus.RUNNING -> AccentCyan
        CommandOutcomeStatus.CANCELLED -> DangerCoral
        CommandOutcomeStatus.FAILED -> Color(0xFFFBBF24)
    }
    val statusLabel = when (record.status) {
        CommandOutcomeStatus.COMPLETED -> "Done"
        CommandOutcomeStatus.RUNNING -> "Running"
        CommandOutcomeStatus.CANCELLED -> "Cancelled"
        CommandOutcomeStatus.FAILED -> "Paused"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DarkGlassSurface)
            .border(1.dp, SubtleBorder, RoundedCornerShape(20.dp))
            .clickable(enabled = record.steps.size > 3) { expanded = !expanded }
            .padding(16.dp)
            .testTag("history_card_${record.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = if (record.isFastPath) AccentCyan.copy(alpha = 0.14f) else AccentViolet.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(12.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (record.isFastPath) Icons.Rounded.Bolt else Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = if (record.isFastPath) AccentCyan else AccentViolet,
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.commandText,
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                    color = PureWhite,
                )
                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = formatRelativeTimestamp(record.timestampMs),
                        fontFamily = InterFont,
                        fontSize = 12.sp,
                        color = MutedSlate,
                    )
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .background(MutedSlate, CircleShape),
                    )
                    Text(
                        text = if (record.isFastPath) "Instant" else "Multi-Step",
                        fontFamily = InterFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        color = if (record.isFastPath) AccentCyan else AccentViolet,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(statusColor, CircleShape),
                        )
                        Text(
                            text = statusLabel,
                            fontFamily = InterFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            color = statusColor,
                        )
                    }
                }
            }

            IconButton(
                onClick = onCopy,
                modifier = Modifier.testTag("history_copy_${record.id}"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_command),
                    tint = CoolSilver,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (isServiceActive) {
                IconButton(
                    onClick = onRerun,
                    modifier = Modifier.testTag("history_rerun_${record.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.cd_rerun_command),
                        tint = AccentCyan,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        if (record.outcomeSummary.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = record.outcomeSummary,
                fontFamily = InterFont,
                fontSize = 13.5.sp,
                color = CoolSilver,
            )
        }

        if (record.steps.isNotEmpty()) {
            val visibleSteps = if (expanded) record.steps else record.steps.take(2)
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0B0E16), RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF1E2534), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                visibleSteps.forEachIndexed { idx, step ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .background(Color(0xFF1B2330), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontFamily = InterFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp,
                                color = AccentCyan,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = step,
                            fontFamily = InterFont,
                            fontSize = 12.5.sp,
                            color = CrispWhite.copy(alpha = 0.9f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                AnimatedVisibility(visible = record.steps.size > 3) {
                    Text(
                        text = if (expanded) "Show fewer steps" else "Show all ${record.steps.size} steps",
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        color = AccentCyan,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryEmptyState(
    hasAnyRecords: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(DarkGlassElevated, CircleShape)
                .border(1.dp, SubtleBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = AccentCyan,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = stringResource(
                if (hasAnyRecords) R.string.history_empty_filter else R.string.history_empty_title
            ),
            fontFamily = PlusJakartaSans,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = PureWhite,
        )
        if (!hasAnyRecords) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.history_empty_subtitle),
                fontFamily = InterFont,
                fontSize = 14.sp,
                color = CoolSilver,
                lineHeight = 20.sp,
            )
        }
    }
}

internal fun formatRelativeTimestamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return "Recent"
    val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = diffMs / 3_600_000L
    return when {
        mins < 1L -> "Just now"
        mins < 60L -> "${mins}m ago"
        hours < 24L -> "${hours}h ago"
        else -> SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(timestampMs))
    }
}
