package com.example.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ConnectedTvClient
import com.example.data.model.PieceBinState
import com.example.data.model.TorrentEngineStatus
import com.example.data.model.TorrentPeerSnapshot
import com.example.data.model.TorrentSwarmUiState
import com.example.ui.theme.MonoFontFamily
import java.util.Locale

/**
 * Reusable expandable beginner-friendly tip bar tucked neatly onto technical cards.
 * Maintains a minimum 48.dp touch target and preserves its expanded state across 1-second telemetry ticks.
 */
@Composable
fun BeginnerLearnMoreTip(
    @StringRes bodyRes: Int,
    modifier: Modifier = Modifier,
    testTag: String? = null
) {
    var expanded by rememberSaveable(bodyRes) { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (expanded) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.52f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (expanded) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .let { if (testTag != null) it.testTag(testTag) else it }
                .clickable { expanded = !expanded }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (expanded) tr(R.string.action_hide_tip) else tr(R.string.action_learn_more),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.34f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.32f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = tr(bodyRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

/**
 * Custom Canvas visual piece exchange bar rendering up to 64 normalized bins for the active torrent file.
 * Green = ready to watch, Rose/Primary = prioritized next read-ahead window, Amber = partially loaded.
 */
@Composable
fun PieceExchangeVisualMap(
    bins: List<PieceBinState>,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val readyColor = MaterialTheme.colorScheme.tertiary
    val nextColor = MaterialTheme.colorScheme.primary
    val loadingColor = MaterialTheme.colorScheme.secondary
    val emptyColor = MaterialTheme.colorScheme.surfaceContainerHigh

    val safeBins = if (bins.isNotEmpty()) bins else List(32) { PieceBinState.EMPTY }
    val barHeight = if (compact) 8.dp else 14.dp

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 6.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .clip(RoundedCornerShape(6.dp))
        ) {
            val count = safeBins.size.coerceAtLeast(1)
            val gap = if (count > 48) 1.5f else 2.5f
            val totalGap = gap * (count - 1)
            val segWidth = ((size.width - totalGap) / count).coerceAtLeast(1.5f)
            val radius = CornerRadius(3f, 3f)

            safeBins.forEachIndexed { idx, state ->
                val color = when (state) {
                    PieceBinState.READY -> readyColor
                    PieceBinState.PRIORITIZED -> nextColor
                    PieceBinState.PARTIAL -> loadingColor
                    PieceBinState.EMPTY -> emptyColor
                }
                val x = idx * (segWidth + gap)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = radius
                )
            }
        }

        if (!compact) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PieceLegendDot(color = readyColor, label = tr(R.string.telemetry_legend_ready))
                PieceLegendDot(color = nextColor, label = tr(R.string.telemetry_legend_next))
                PieceLegendDot(color = loadingColor, label = tr(R.string.telemetry_legend_loading))
                PieceLegendDot(color = emptyColor, label = tr(R.string.telemetry_legend_empty))
            }
        }
    }
}

@Composable
private fun PieceLegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

/**
 * Full Diagnostics telemetry breakdown showing:
 * 1. Connected Stremio / Nuvio / Smart TV LAN peers with live LAN transfer speed & bytes sent
 * 2. Active P2P swarm piece exchange stats & Canvas visual piece map
 * 3. Live BitTorrent swarm peer rows with client names, completion %, and ↓/↑ speeds
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LivePeerPieceTelemetryCard(
    connectedClients: List<ConnectedTvClient>,
    activeSwarms: List<TorrentSwarmUiState>,
    engineStatus: TorrentEngineStatus,
    modifier: Modifier = Modifier
) {
    var selectedSwarmHash by rememberSaveable { mutableStateOf<String?>(null) }
    val focusedSwarm = activeSwarms.firstOrNull { it.infoHash == selectedSwarmHash }
        ?: activeSwarms.firstOrNull()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_peer_piece_telemetry_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Radar,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                    Column {
                        Text(
                            text = tr(R.string.card_live_telemetry_title),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = tr(R.string.card_live_telemetry_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (connectedClients.isNotEmpty() || activeSwarms.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = tr(R.string.client_badge_live),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            // Expandable Beginner Explanation
            BeginnerLearnMoreTip(
                bodyRes = R.string.tip_peer_telemetry_body,
                testTag = "tip_peer_telemetry"
            )

            // SECTION A: Connected Stremio / Nuvio & Smart TV LAN Clients
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tv,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = tr(R.string.telemetry_lan_peers_header, connectedClients.size),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }

                if (connectedClients.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = tr(R.string.telemetry_lan_peers_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp)
                        )
                    }
                } else {
                    connectedClients.forEach { client ->
                        LanClientTelemetryRow(client = client)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // SECTION B: Piece Exchange Stats & Visual Piece Map
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Hub,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = tr(R.string.telemetry_piece_exchange_header),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    if (focusedSwarm != null) {
                        StatusPill(
                            text = focusedSwarm.status.localizedLabel(),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }

                if (focusedSwarm == null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = tr(R.string.telemetry_p2p_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            PieceExchangeVisualMap(bins = emptyList(), compact = false)
                        }
                    }
                } else {
                    if (activeSwarms.size > 1) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            activeSwarms.forEach { swarm ->
                                FilterChip(
                                    selected = swarm.infoHash == focusedSwarm.infoHash,
                                    onClick = { selectedSwarmHash = swarm.infoHash },
                                    label = {
                                        Text(
                                            text = swarm.displayName.take(20),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }

                    val pt = focusedSwarm.pieceTelemetry
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = focusedSwarm.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = tr(
                                        R.string.telemetry_pieces_ratio,
                                        pt.piecesCompleted,
                                        pt.totalPieces
                                    ),
                                    fontFamily = MonoFontFamily,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }

                            // Live ↓ / ↑ Rates
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "↓ ${formatThroughput(focusedSwarm.downloadRateBps)}   ↑ ${formatThroughput(focusedSwarm.uploadRateBps)}",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                                Text(
                                    text = "${focusedSwarm.progressPercent}%",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            // 64-Bin Visual Piece Map + Legend
                            PieceExchangeVisualMap(
                                bins = pt.pieceMapBins,
                                compact = false
                            )

                            if (pt.totalPieces > 0) {
                                Text(
                                    text = tr(
                                        R.string.telemetry_read_ahead_cursor,
                                        pt.readAheadStartPiece,
                                        pt.readAheadEndPiece
                                    ),
                                    fontFamily = MonoFontFamily,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            // 4-Column Piece Exchange Totals
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                PieceStatColumn(
                                    label = tr(R.string.telemetry_total_down_label),
                                    value = formatBytes(focusedSwarm.totalDownloadedBytes),
                                    accent = MaterialTheme.colorScheme.tertiary
                                )
                                PieceStatColumn(
                                    label = tr(R.string.telemetry_total_up_label),
                                    value = formatBytes(focusedSwarm.totalUploadedBytes),
                                    accent = MaterialTheme.colorScheme.secondary
                                )
                                PieceStatColumn(
                                    label = tr(R.string.telemetry_piece_size_label),
                                    value = if (pt.pieceLengthBytes > 0) formatBytes(pt.pieceLengthBytes.toLong()) else "—",
                                    accent = MaterialTheme.colorScheme.onSurface
                                )
                                PieceStatColumn(
                                    label = tr(R.string.telemetry_share_ratio_label),
                                    value = String.format(Locale.US, "%.2fx", pt.shareRatio),
                                    accent = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    // SECTION C: Connected BitTorrent Swarm Peers
                    Text(
                        text = tr(
                            R.string.telemetry_p2p_peers_header,
                            focusedSwarm.connectedPeers,
                            focusedSwarm.connectedSeeders
                        ),
                        style = MaterialTheme.typography.titleSmall
                    )

                    if (focusedSwarm.peers.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest
                        ) {
                            Text(
                                text = tr(R.string.telemetry_peer_waiting),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            focusedSwarm.peers.take(10).forEach { peer ->
                                SwarmPeerRow(peer = peer)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanClientTelemetryRow(client: ConnectedTvClient) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (client.isStreamingNow) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.primary
                            )
                    )
                    Text(
                        text = client.deviceLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    StatusPill(
                        text = client.clientAppTag,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                StatusPill(
                    text = localizeClientActivity(client.lastActivity),
                    containerColor = if (client.isStreamingNow) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (client.isStreamingNow) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.secondary
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${client.ip} · ${tr(R.string.telemetry_lan_sent_summary, formatBytes(client.totalBytesSent), client.requestCount)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "↑ ${formatThroughput(client.currentThroughputBps)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}

@Composable
private fun SwarmPeerRow(peer: TorrentPeerSnapshot) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = peer.clientName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    StatusPill(
                        text = if (peer.isSeeder) tr(R.string.telemetry_peer_seeder) else tr(R.string.telemetry_peer_leecher),
                        containerColor = if (peer.isSeeder) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        },
                        contentColor = if (peer.isSeeder) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Text(
                    text = "${peer.endpoint} · ${peer.progressPercent}%",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "↓ ${formatThroughput(peer.downloadRateBps)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Text(
                    text = "↑ ${formatThroughput(peer.uploadRateBps)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun PieceStatColumn(
    label: String,
    value: String,
    accent: Color
) {
    Column {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1
        )
    }
}
