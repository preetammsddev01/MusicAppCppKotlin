package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.flow.StateFlow
import com.example.R
import com.example.audio.TempPrepStatus
import com.example.audio.TempTrackState
import com.example.data.model.BuiltInEqPresets
import com.example.data.model.EqualizerPreset
import com.example.data.model.EqualizerState
import com.example.data.model.TrackEntity
import com.example.ui.components.AlbumArtworkImage
import com.example.ui.components.HiResFormatBadge
import com.example.ui.components.formatDurationMs
import com.example.ui.theme.ElevatedRack
import com.example.ui.theme.ErrorCoral
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.GlassCardFill
import com.example.ui.theme.GlassHighlightBorder
import com.example.ui.theme.LosslessCyan
import com.example.ui.theme.TelemetryTextStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.viewmodel.PlaybackUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingOverlay(
    playbackState: PlaybackUiState,
    positionMsFlow: StateFlow<Long>,
    eqState: EqualizerState,
    onSelectEqPreset: (EqualizerPreset) -> Unit,
    onCollapse: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToPlaylist: (TrackEntity) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectQueueIndex: (Int) -> Unit,
    onOpenEqualizer: () -> Unit,
    onDismissError: () -> Unit
) {
    BackHandler { onCollapse() }

    val isDspEnabled = eqState.isDspEnabled
    val isNativeCppEngine = eqState.isNativeCppEngine
    val isBitExactBypass = eqState.isBitExactBypass
    val activePresetName = BuiltInEqPresets.findById(eqState.selectedPresetId, eqState.customPresets)?.name
        ?: if (eqState.selectedPresetId == "custom") "Custom" else BuiltInEqPresets.walkmanSilk.name

    val track = playbackState.currentTrack ?: return
    var showQueueSheet by remember { mutableStateOf(false) }
    var showPresetSheet by remember { mutableStateOf(false) }

    val backdropTop by animateColorAsState(
        targetValue = playbackState.backdropTopColor,
        animationSpec = tween(durationMillis = 600),
        label = "now_playing_backdrop_top"
    )
    val backdropMid by animateColorAsState(
        targetValue = playbackState.backdropMidColor,
        animationSpec = tween(durationMillis = 600),
        label = "now_playing_backdrop_mid"
    )
    val backdropBottom by animateColorAsState(
        targetValue = playbackState.backdropBottomColor,
        animationSpec = tween(durationMillis = 600),
        label = "now_playing_backdrop_bottom"
    )
    val artBloomColor by animateColorAsState(
        targetValue = playbackState.accentColor,
        animationSpec = tween(durationMillis = 650),
        label = "now_playing_art_bloom"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to backdropTop,
                        0.48f to backdropMid,
                        1.0f to backdropBottom
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.45f),
                            artBloomColor.copy(alpha = 0.10f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.28f),
                        radius = size.maxDimension * 0.62f
                    )
                )
            }
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 580.dp)
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_collapse_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Collapse player",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.now_playing_label),
                        style = TelemetryTextStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = track.album,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onOpenEqualizer,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_eq_shortcut")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Equalizer,
                        contentDescription = "Open Equalizer",
                        tint = if (isDspEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.weight(0.5f))

            // Expansive Album Cover
            Surface(
                shape = RoundedCornerShape(24.dp),
                shadowElevation = 12.dp,
                color = Color.Transparent,
                border = BorderStroke(1.dp, GlassHighlightBorder),
                modifier = Modifier
                    .fillMaxWidth(0.84f)
                    .widthIn(max = 350.dp)
                    .aspectRatio(1f)
            ) {
                AlbumArtworkImage(
                    artUrl = track.albumArtUrl,
                    contentDescription = "Album artwork for ${track.title}",
                    cornerRadius = 24.dp,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.weight(0.6f))

            // Track Metadata + Like/Playlist row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onToggleLike,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_like_button")
                ) {
                    Icon(
                        imageVector = if (track.isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = if (track.isLiked) "Unlike track" else "Like track",
                        tint = if (track.isLiked) VerifiedEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp)
                    )
                }
                IconButton(
                    onClick = { onAddToPlaylist(track) },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_add_playlist_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Add to playlist",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Hi-Res Signal Path Pill
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = GlassCardFill,
                border = BorderStroke(
                    1.dp,
                    if (playbackState.isHiResSignal) LosslessCyan.copy(alpha = 0.45f) else GlassBorder
                ),
                modifier = Modifier.testTag("signal_path_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.HighQuality,
                        contentDescription = null,
                        tint = if (playbackState.isHiResSignal) LosslessCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = playbackState.prepStatusMessage
                            ?: playbackState.signalDisplayLabel.ifBlank { track.detailedSignalLabel },
                        style = TelemetryTextStyle,
                        color = if (playbackState.isHiResSignal || playbackState.isPreparingAudio) {
                            LosslessCyan
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    val pathSuffix = when {
                        playbackState.isPreparingAudio -> "· TEMP CACHE"
                        playbackState.currentPrepState?.convertedToWav == true -> "· PCM WAV"
                        isBitExactBypass || !isDspEnabled -> "· BIT-EXACT"
                        isNativeCppEngine -> "· C++ DSP"
                        else -> "· DSP"
                    }
                    val isDirect = isBitExactBypass || !isDspEnabled
                    Text(
                        text = pathSuffix,
                        style = TelemetryTextStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (isDirect) VerifiedEmerald else MaterialTheme.colorScheme.primary
                    )
                }
            }

            playbackState.errorMessage?.let { err ->
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ErrorCoral.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, ErrorCoral.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onDismissError)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorCoral,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Precision Scrubber (isolated so 250ms ticks do not recompose the full overlay)
            NowPlayingScrubber(
                positionMsFlow = positionMsFlow,
                durationMs = playbackState.durationMs,
                onSeekTo = onSeekTo
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_shuffle")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (playbackState.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onSkipPrevious,
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("now_playing_previous")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = "Previous track",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .testTag("now_playing_play_pause")
                        .clickable(onClick = onTogglePlayPause)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playbackState.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("now_playing_next")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = "Next track",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(34.dp)
                    )
                }

                IconButton(
                    onClick = onCycleRepeat,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("now_playing_repeat")
                ) {
                    val repeatIcon = if (playbackState.repeatMode == Player.REPEAT_MODE_ONE) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Filled.Repeat
                    }
                    val repeatTint = if (playbackState.repeatMode != Player.REPEAT_MODE_OFF) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Icon(
                        imageVector = repeatIcon,
                        contentDescription = "Repeat mode",
                        tint = repeatTint
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Bottom Utility Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = GlassCardFill,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(
                        1.dp,
                        if (isDspEnabled && !isBitExactBypass) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                        } else {
                            GlassBorder
                        }
                    ),
                    modifier = Modifier
                        .testTag("open_quick_presets_button")
                        .clickable { showPresetSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Equalizer,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (isDspEnabled && !isBitExactBypass) MaterialTheme.colorScheme.primary else VerifiedEmerald
                        )
                        Text(
                            text = "EQ · $activePresetName",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = GlassCardFill,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier
                        .testTag("open_queue_sheet_button")
                        .clickable { showQueueSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Up Next (${playbackState.queue.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    if (showPresetSheet) {
        QuickDspPresetSheet(
            eqState = eqState,
            onSelectPreset = { preset ->
                onSelectEqPreset(preset)
                showPresetSheet = false
            },
            onOpenFullEqualizer = {
                showPresetSheet = false
                onOpenEqualizer()
            },
            onDismiss = { showPresetSheet = false }
        )
    }

    if (showQueueSheet) {
        UpNextQueueSheet(
            queue = playbackState.queue,
            currentIndex = playbackState.currentQueueIndex,
            queuePrepStates = playbackState.queuePrepStates,
            cachedQueueCount = playbackState.cachedQueueCount,
            onSelectIndex = { idx ->
                onSelectQueueIndex(idx)
                showQueueSheet = false
            },
            onDismiss = { showQueueSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpNextQueueSheet(
    queue: List<TrackEntity>,
    currentIndex: Int,
    queuePrepStates: Map<String, TempTrackState>,
    cachedQueueCount: Int,
    onSelectIndex: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ElevatedRack,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = { WindowInsets(0) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Playback Queue",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "$cachedQueueCount/${queue.size} TEMP READY",
                    style = TelemetryTextStyle,
                    color = if (cachedQueueCount == queue.size && queue.isNotEmpty()) VerifiedEmerald else LosslessCyan
                )
            }
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(360.dp)
            ) {
                itemsIndexed(queue) { index, item ->
                    val isCurrent = index == currentIndex
                    val prep = queuePrepStates[item.id]
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f) else GlassCardFill,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else GlassBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectIndex(index) }
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = TelemetryTextStyle,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(26.dp)
                            )
                            AlbumArtworkImage(
                                artUrl = item.albumArtUrl,
                                contentDescription = item.title,
                                cornerRadius = 6.dp,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when (prep?.status) {
                                        TempPrepStatus.DOWNLOADING -> "Downloading to temp cache..."
                                        TempPrepStatus.CONVERTING -> "Converting to PCM WAV..."
                                        TempPrepStatus.FAILED -> prep.errorMessage ?: "Download failed"
                                        else -> item.artist
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when (prep?.status) {
                                        TempPrepStatus.DOWNLOADING, TempPrepStatus.CONVERTING -> LosslessCyan
                                        TempPrepStatus.FAILED -> ErrorCoral
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (prep?.status == TempPrepStatus.DOWNLOADING || prep?.status == TempPrepStatus.CONVERTING) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = LosslessCyan
                                )
                            }
                            HiResFormatBadge(
                                label = if (prep?.convertedToWav == true) "PCM WAV" else item.shortFormatBadge,
                                isHiRes = item.isHiRes || prep?.convertedToWav == true
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickDspPresetSheet(
    eqState: EqualizerState,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onOpenFullEqualizer: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allPresets = BuiltInEqPresets.all + eqState.customPresets

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ElevatedRack,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = { WindowInsets(0) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "C++ DSP Presets",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (eqState.isNativeCppEngine) "64-Bit Native 10-Band Engine" else "10-Band Equalizer Profiles",
                        style = TelemetryTextStyle,
                        color = LosslessCyan
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .testTag("quick_sheet_open_studio")
                        .clickable(onClick = onOpenFullEqualizer)
                ) {
                    Text(
                        text = "10-Band Studio",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(360.dp)
            ) {
                itemsIndexed(allPresets) { _, preset ->
                    val isSelected = eqState.selectedPresetId == preset.id
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f) else GlassCardFill,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else GlassBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("quick_eq_preset_${preset.id}")
                            .clickable { onSelectPreset(preset) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (preset.isBuiltIn) preset.category.uppercase() else "CUSTOM",
                                        style = TelemetryTextStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (preset.description.isNotBlank()) {
                                    Text(
                                        text = preset.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            val bassPct = (preset.bassBoost / 10).coerceIn(0, 100)
                            val spacePct = (preset.virtualizer / 10).coerceIn(0, 100)
                            val clarityPct = (preset.hiResClarity / 10).coerceIn(0, 100)
                            val badgeLabel = when {
                                bassPct == 0 && spacePct == 0 && clarityPct == 0 && preset.id == "flat" -> "BIT-EXACT"
                                clarityPct > 0 -> "C $clarityPct% · S $spacePct%"
                                else -> "B $bassPct% · S $spacePct%"
                            }
                            HiResFormatBadge(
                                label = badgeLabel,
                                isHiRes = isSelected || clarityPct > 0
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NowPlayingScrubber(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    onSeekTo: (Long) -> Unit
) {
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    var isSeeking by remember { mutableStateOf(false) }
    var dragPositionMs by remember { mutableFloatStateOf(0f) }

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isActiveScrub = isSeeking || isPressed || isDragged

    val thumbDiameter by animateDpAsState(
        targetValue = if (isActiveScrub) 24.dp else 18.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "seek_thumb_diameter"
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (isActiveScrub) 0.14f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "seek_thumb_halo_alpha"
    )
    val thumbFillAlpha by animateFloatAsState(
        targetValue = if (isActiveScrub) 0.36f else 0.22f,
        animationSpec = tween(durationMillis = 180),
        label = "seek_thumb_fill_alpha"
    )
    val thumbBorderAlpha by animateFloatAsState(
        targetValue = if (isActiveScrub) 0.90f else 0.72f,
        animationSpec = tween(durationMillis = 180),
        label = "seek_thumb_border_alpha"
    )
    val activeTrackAlpha by animateFloatAsState(
        targetValue = if (isActiveScrub) 0.44f else 0.30f,
        animationSpec = tween(durationMillis = 180),
        label = "seek_active_track_alpha"
    )

    val slateInk = MaterialTheme.colorScheme.onSurface
    val displayPositionMs = if (isSeeking) dragPositionMs.toLong() else positionMs
    val totalMs = durationMs.coerceAtLeast(1L)

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = displayPositionMs.toFloat().coerceIn(0f, totalMs.toFloat()),
            onValueChange = {
                isSeeking = true
                dragPositionMs = it
            },
            onValueChangeFinished = {
                onSeekTo(dragPositionMs.toLong())
                isSeeking = false
            },
            valueRange = 0f..totalMs.toFloat(),
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor = Color.Transparent,
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent
            ),
            thumb = {
                Box(
                    modifier = Modifier.size(38.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(
                                color = slateInk.copy(alpha = haloAlpha),
                                shape = CircleShape
                            )
                    )
                    Box(
                        modifier = Modifier
                            .size(thumbDiameter)
                            .background(
                                color = slateInk.copy(alpha = thumbFillAlpha),
                                shape = CircleShape
                            )
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = thumbBorderAlpha),
                                shape = CircleShape
                            )
                    )
                }
            },
            track = { sliderState ->
                val range = (sliderState.valueRange.endInclusive - sliderState.valueRange.start)
                    .coerceAtLeast(1e-6f)
                val fraction = ((sliderState.value - sliderState.valueRange.start) / range)
                    .coerceIn(0f, 1f)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    ) {
                        val radius = CornerRadius(size.height / 2f, size.height / 2f)
                        val strokeWidth = 0.75.dp.toPx()
                        // Airy frosted translucent platinum-slate base rail
                        drawRoundRect(
                            color = slateInk.copy(alpha = 0.11f),
                            size = size,
                            cornerRadius = radius
                        )
                        // Subtle translucent slate glass fill for played progress
                        val activeWidth = size.width * fraction
                        if (activeWidth > 0f) {
                            drawRoundRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        slateInk.copy(alpha = activeTrackAlpha * 0.62f),
                                        slateInk.copy(alpha = activeTrackAlpha)
                                    ),
                                    startX = 0f,
                                    endX = activeWidth
                                ),
                                size = Size(activeWidth, size.height),
                                cornerRadius = radius
                            )
                        }
                        // Crisp white glass sheen rim so the capsule reads cleanly over light tints
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.70f),
                            size = size,
                            cornerRadius = radius,
                            style = Stroke(width = strokeWidth)
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("now_playing_seek_slider")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(displayPositionMs),
                style = TelemetryTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatDurationMs(durationMs),
                style = TelemetryTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

