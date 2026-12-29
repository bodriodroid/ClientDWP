package org.bodriodroid.clientdwp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.bodriodroid.clientdwp.engine.MidiTables
import org.bodriodroid.clientdwp.ui.theme.MonoFontFamily
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InspectorScreen(
    state: MainUiState,
    strings: UiStrings,
    onPickDwp: () -> Unit,
    onExtractWav: () -> Unit,
    onConvertSfz: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val inspection = state.dwpInspection
    val hasPcm = inspection?.zones?.any { it.pcm != null } == true

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioCard {
                SectionHeader(
                    icon = Icons.Outlined.Search,
                    title = strings.inspectorTitle
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = strings.inspectorHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickDwp,
                        enabled = !state.isBusy,
                        modifier = Modifier.testTag("pick_dwp_button")
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.inspectorPickBtn)
                    }
                    OutlinedButton(
                        onClick = onExtractWav,
                        enabled = hasPcm && !state.isBusy,
                        modifier = Modifier.testTag("dwp_extract_wav_button")
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.inspectorExtractWav)
                    }
                    OutlinedButton(
                        onClick = onConvertSfz,
                        enabled = hasPcm && !state.isBusy,
                        modifier = Modifier.testTag("dwp_to_sfz_button")
                    ) {
                        Icon(Icons.Outlined.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.inspectorToSfz)
                    }
                }
            }
        }

        if (inspection != null) {
            item {
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = inspection.instrumentName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${inspection.fileName} · ${inspection.zones.size} (${strings.inspectorHeaderCount}: ${inspection.headerCount})",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${inspection.instrumentName}/",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            item {
                StudioCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        inspection.zones.forEachIndexed { idx, z ->
                            val dur = if (z.rate > 0f) z.frames / z.rate else 0f
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "$idx: ${z.name}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${MidiTables.noteName(z.root)} [${z.root}]",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    text = "${strings.keysLabel} ${z.keyLow}–${z.keyHigh} · Vel ${z.velLow}–${z.velHigh} · " +
                                        "${z.channels}ch ${z.rate.toInt()} Hz · ${String.format(Locale.US, "%.2f", dur)}s" +
                                        if (z.loopMode != 0) " · loop ${z.loopStart}–${z.loopEnd}" else "",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (idx != inspection.zones.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            }
                        }
                    }
                }
            }
        }

        item {
            LogConsole(
                title = strings.logTitle,
                clearLabel = strings.clearLog,
                logs = state.logs,
                onClear = onClearLogs
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
