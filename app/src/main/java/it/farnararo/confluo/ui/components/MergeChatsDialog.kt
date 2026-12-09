package it.farnararo.confluo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.MergeSuggestion
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.ui.theme.ConfluoDivider
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@Composable
fun MergeChatsDialog(
    allRooms: List<ChatRoomSummary>,
    suggestions: List<MergeSuggestion>,
    initialSelectedRoomIds: Set<String> = emptySet(),
    editingGroup: MergedChatGroup? = null,
    /** All existing merged groups, used to flag rooms that already belong to another group. */
    mergedGroups: List<MergedChatGroup> = emptyList(),
    onDismiss: () -> Unit,
    onDismissSuggestion: (String) -> Unit,
    onConfirm: (roomIds: List<String>, customName: String, defaultRoomId: String?) -> Unit,
    onAcceptSuggestion: (MergeSuggestion) -> Unit = { s ->
        val ids = s.rooms.map { it.id }
        onConfirm(ids, "", ids.firstOrNull())
    },
) {
    val candidateRooms = remember(allRooms) {
        allRooms.filter { !it.isBridgeBotRoom && !it.isMerged }
            .sortedByDescending { it.lastTimestampMs }
    }
    // roomId -> display name of the *other* merged group it currently belongs to.
    val otherGroupNameByRoomId = remember(mergedGroups, editingGroup, allRooms) {
        val roomsById = allRooms.associateBy { it.id }
        buildMap {
            mergedGroups.filter { it.id != editingGroup?.id }.forEach { group ->
                val name = group.customName.trim().ifEmpty {
                    group.defaultRoomId?.let { roomsById[it]?.displayName }
                        ?: group.roomIds.firstNotNullOfOrNull { roomsById[it]?.displayName }
                        ?: "un'altra chat unita"
                }
                group.roomIds.forEach { put(it, name) }
            }
        }
    }
    var search by remember { mutableStateOf("") }
    var selectedIds by remember(editingGroup, initialSelectedRoomIds) {
        mutableStateOf(
            editingGroup?.roomIds?.toSet() ?: initialSelectedRoomIds,
        )
    }
    var defaultRoomId by remember(editingGroup, initialSelectedRoomIds) {
        mutableStateOf(
            editingGroup?.defaultRoomId ?: initialSelectedRoomIds.firstOrNull(),
        )
    }

    val selectedRooms = remember(selectedIds, candidateRooms) {
        candidateRooms.filter { it.id in selectedIds }
    }

    val effectiveDefaultId = remember(defaultRoomId, selectedRooms) {
        defaultRoomId?.takeIf { id -> selectedRooms.any { it.id == id } }
            ?: selectedRooms.firstOrNull()?.id
    }

    val filteredRooms = remember(candidateRooms, search) {
        val q = search.trim()
        if (q.isEmpty()) candidateRooms
        else candidateRooms.filter {
            it.displayName.contains(q, ignoreCase = true) ||
                it.network.displayName.contains(q, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        title = {
            Text(
                text = if (editingGroup != null) "Gestisci chat unita" else "Unisci chat",
                color = ConfluoTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (editingGroup == null && suggestions.isNotEmpty()) {
                    Text(
                        text = "Suggeriti (${suggestions.size})",
                        color = ConfluoPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                    ) {
                        items(suggestions, key = { it.key }) { suggestion ->
                            Surface(
                                color = ConfluoSurfaceElevated,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = suggestion.displayName,
                                            color = ConfluoTextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${suggestion.rooms.size} chat (${suggestion.rooms.joinToString(", ") { it.network.shortLabel }})",
                                            color = ConfluoTextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    TextButton(
                                        onClick = { onAcceptSuggestion(suggestion) },
                                    ) {
                                        Text("Unisci", fontSize = 12.sp)
                                    }
                                    IconButton(
                                        onClick = { onDismissSuggestion(suggestion.key) },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Ignora suggerimento",
                                            tint = ConfluoTextSecondary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (selectedRooms.size >= 2) {
                    Text(
                        text = "Rete predefinita",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        selectedRooms.take(4).forEach { r ->
                            FilterChip(
                                selected = r.id == effectiveDefaultId,
                                onClick = { defaultRoomId = r.id },
                                label = { Text(r.network.shortLabel, fontSize = 11.sp) },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Cerca chat da unire...") },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                ) {
                    items(filteredRooms, key = { it.id }) { room ->
                        val isSelected = room.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    selectedIds = if (isSelected) {
                                        selectedIds - room.id
                                    } else {
                                        selectedIds + room.id
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { checked ->
                                    selectedIds = if (checked) {
                                        selectedIds + room.id
                                    } else {
                                        selectedIds - room.id
                                    }
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = room.displayName,
                                    color = ConfluoTextPrimary,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val otherGroupName = otherGroupNameByRoomId[room.id]
                                if (otherGroupName != null) {
                                    Text(
                                        text = if (isSelected) {
                                            "Verrà spostata da \"$otherGroupName\""
                                        } else {
                                            "Già in \"$otherGroupName\""
                                        },
                                        color = ConfluoPrimary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    NetworkPill(network = room.network)
                                    if (room.lastMessage.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = room.lastMessage,
                                            color = ConfluoTextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = ConfluoDivider)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedIds.size >= 2,
                onClick = {
                    onConfirm(selectedIds.toList(), editingGroup?.customName.orEmpty(), effectiveDefaultId)
                },
            ) {
                Text(
                    text = if (editingGroup != null) "Salva (${selectedIds.size})" else "Unisci ${selectedIds.size}",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla")
            }
        },
    )
}

@Composable
fun UnmergeConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        title = {
            Text(
                text = "Dividere la chat?",
                color = ConfluoTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = "Le conversazioni torneranno separate per ciascuna rete nella tua Inbox.",
                color = ConfluoTextSecondary,
                fontSize = 14.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Dividi", color = ConfluoError, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Mantieni unite")
            }
        },
    )
}
