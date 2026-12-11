package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentSwarmStatus
import com.example.data.model.TorrentSwarmUiState
import com.example.ui.theme.MonoFontFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveP2pSwarmCard(
    swarm: TorrentSwarmUiState,
    baseUrl: String,
    onSelectFile: (Int) -> Unit,
    onCopyTvUrl: (String) -> Unit,
    onRemoveSwarm: () -> Unit,
    onOpenFullTelemetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val statusLabel = swarm.status.localizedLabel()
    val (pillContainer, pillContent) = when (swarm.status) {
        TorrentSwarmStatus.RESOLVING_METADATA -> Pair(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.secondary
        )
        TorrentSwarmStatus.BUFFERING -> Pair(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary
        )
        TorrentSwarmStatus.STREAMING, TorrentSwarmStatus.SEEDING -> Pair(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.tertiary
        )
        TorrentSwarmStatus.ERROR -> Pair(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error
        )
    }

    val tvStreamUrl = "$baseUrl/${swarm.infoHash}/${swarm.selectedFileIndex}"
    val videoFiles = swarm.files.filter { it.isVideo }
    val pt = swarm.pieceTelemetry

    Card(
        modifier = modifier.testTag("p2p_swarm_card_${swarm.infoHash.take(8)}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Hub,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = swarm.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = tr(R.string.swarm_file_tag, swarm.infoHash.take(12), swarm.selectedFileIndex),
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = statusLabel,
                    containerColor = pillContainer,
                    contentColor = pillContent
                )
            }

            // Live speed, peer count & piece exchange summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "↓ ${formatThroughput(swarm.downloadRateBps)}   ↑ ${formatThroughput(swarm.uploadRateBps)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Text(
                    text = tr(
                        R.string.swarm_peers_summary,
                        swarm.connectedPeers,
                        swarm.connectedSeeders,
                        swarm.progressPercent
                    ),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Compact visual piece map on Server Hub
            if (swarm.status == TorrentSwarmStatus.RESOLVING_METADATA) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = MaterialTheme.colorScheme.secondary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerLowest
                )
            } else {
                PieceExchangeVisualMap(
                    bins = pt.pieceMapBins,
                    compact = true
                )
            }

            // Inline piece count + jump to full Diagnostics peer & piece telemetry
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (pt.totalPieces > 0) {
                        tr(R.string.swarm_pieces_inline, pt.piecesCompleted, pt.totalPieces)
                    } else {
                        tr(R.string.telemetry_peer_waiting)
                    },
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = onOpenFullTelemetry,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("open_full_telemetry_${swarm.infoHash.take(8)}")
                ) {
                    Text(
                        text = tr(R.string.action_view_peers_pieces),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            if (!swarm.errorMessage.isNullOrBlank()) {
                Text(
                    text = swarm.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Multi-file episode selector when torrent contains multiple video files
            if (videoFiles.size > 1) {
                Text(
                    text = tr(R.string.p2p_file_selector_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    videoFiles.take(8).forEach { file ->
                        FilterChip(
                            selected = swarm.selectedFileIndex == file.index,
                            onClick = { onSelectFile(file.index) },
                            label = {
                                Text(
                                    text = "${file.name.take(22)} (${formatBytes(file.sizeBytes)})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp
                                )
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onCopyTvUrl(tvStreamUrl) },
                    modifier = Modifier
                        .weight(1.25f)
                        .height(48.dp)
                        .testTag("copy_p2p_url_${swarm.infoHash.take(8)}"),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr(R.string.action_copy_tv_stream), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    onClick = onRemoveSwarm,
                    modifier = Modifier
                        .weight(0.95f)
                        .height(48.dp)
                        .testTag("stop_p2p_${swarm.infoHash.take(8)}"),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Icon(Icons.Filled.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(tr(R.string.action_stop_purge), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
fun P2pEngineStatusCard(
    engineStatus: TorrentEngineStatus,
    p2pEnabled: Boolean,
    onPurgeP2pCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeText = when {
        !p2pEnabled -> tr(R.string.p2p_badge_disabled)
        !engineStatus.nativeLibraryAvailable -> tr(R.string.p2p_badge_unavailable)
        engineStatus.isRunning -> tr(R.string.p2p_badge_dht_live, engineStatus.dhtNodes)
        else -> tr(R.string.p2p_badge_standby)
    }
    val badgeContainer = when {
        !p2pEnabled || !engineStatus.nativeLibraryAvailable -> MaterialTheme.colorScheme.errorContainer
        engineStatus.isRunning -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeContent = when {
        !p2pEnabled || !engineStatus.nativeLibraryAvailable -> MaterialTheme.colorScheme.error
        engineStatus.isRunning -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = modifier.testTag("p2p_engine_status_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Hub,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_p2p_status_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = tr(R.string.card_p2p_status_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = badgeText,
                    containerColor = badgeContainer,
                    contentColor = badgeContent
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = tr(R.string.label_swarms_speed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${engineStatus.activeSwarmCount} · ↓ ${formatThroughput(engineStatus.totalDownloadRateBps)} · ↑ ${formatThroughput(engineStatus.totalUploadRateBps)}",
                            fontFamily = MonoFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = tr(R.string.label_p2p_temp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = formatBytes(engineStatus.cacheBytes),
                            fontFamily = MonoFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            if (!engineStatus.lastError.isNullOrBlank()) {
                Text(
                    text = engineStatus.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (engineStatus.activeSwarmCount > 0 || engineStatus.cacheBytes > 0L) {
                OutlinedButton(
                    onClick = onPurgeP2pCache,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("diagnostics_purge_p2p_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr(R.string.action_purge_p2p_cache), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
