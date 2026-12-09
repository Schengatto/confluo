package it.farnararo.confluo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import it.farnararo.confluo.ui.components.AvatarWithNetworkBadge
import it.farnararo.confluo.ui.components.NetworkPill
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoDivider
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeChatsScreen(
    allRooms: List<ChatRoomSummary>,
    mergedRoomIds: Set<String> = emptySet(),
    suggestions: List<MergeSuggestion>,
    initialRoomId: String? = null,
    onBack: () -> Unit,
    onAcceptSuggestion: (MergeSuggestion) -> Unit,
    onDismissSuggestion: (String) -> Unit,
    /**
     * [existingGroupId] is set when one of the selected entries is already a merged chat: the
     * caller should extend that group (keeping its id and name) instead of creating a new one.
     */
    onMergeManual: (roomIds: List<String>, defaultRoomId: String?, existingGroupId: String?) -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray? = { null },
) {
    var selectedTabIndex by remember(initialRoomId) {
        mutableIntStateOf(if (initialRoomId != null) 1 else 0)
    }

    val candidateRooms = remember(allRooms) {
        allRooms.filter { !it.isBridgeBotRoom }
            .sortedByDescending { it.lastTimestampMs }
    }
    var search by remember { mutableStateOf("") }
    var selectedIds by remember(initialRoomId) {
        mutableStateOf(if (initialRoomId != null) setOf(initialRoomId) else emptySet())
    }
    var defaultRoomId by remember(initialRoomId) {
        mutableStateOf(initialRoomId)
    }

    val selectedRooms = remember(selectedIds, candidateRooms) {
        candidateRooms.filter { it.id in selectedIds }
    }
    val expandedSelectedRooms = remember(selectedRooms) {
        selectedRooms.flatMap { room ->
            if (room.isMerged && room.mergedRooms.isNotEmpty()) room.mergedRooms else listOf(room)
        }.distinctBy { it.id }
    }
    val effectiveDefaultId = remember(defaultRoomId, expandedSelectedRooms) {
        defaultRoomId?.takeIf { id -> expandedSelectedRooms.any { it.id == id } }
            ?: expandedSelectedRooms.firstOrNull()?.id
    }
    val filteredRooms = remember(candidateRooms, search) {
        val q = search.trim()
        if (q.isEmpty()) candidateRooms
        else candidateRooms.filter {
            it.displayName.contains(q, ignoreCase = true) ||
                it.network.displayName.contains(q, ignoreCase = true)
        }
    }

    Scaffold(
        containerColor = ConfluoBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = ConfluoTextPrimary,
                        )
                    }
                },
                title = {
                    Text(
                        text = "Unisci chat",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                },
            )
        },
        bottomBar = {
            if (selectedTabIndex == 1 && selectedIds.size >= 2) {
                Surface(
                    color = ConfluoSurface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "Rete predefinita per l'invio",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            expandedSelectedRooms.take(4).forEach { r ->
                                FilterChip(
                                    selected = r.id == effectiveDefaultId,
                                    onClick = { defaultRoomId = r.id },
                                    label = { Text(r.network.shortLabel, fontSize = 12.sp) },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                onMergeManual(
                                    expandedSelectedRooms.map { it.id },
                                    effectiveDefaultId,
                                    selectedRooms.firstNotNullOfOrNull { it.mergedGroupId },
                                )
                                selectedIds = emptySet()
                                defaultRoomId = null
                                onBack()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = "Unisci ${expandedSelectedRooms.size} chat",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TabRow(
                selectedTabIndex = selectedTabIndex,
                containerColor = ConfluoSurface,
                contentColor = ConfluoPrimary,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                        color = ConfluoPrimary,
                    )
                },
            ) {
                Tab(
                    selected = selectedTabIndex == 0,
                    onClick = { selectedTabIndex = 0 },
                    text = {
                        Text(
                            text = if (suggestions.isNotEmpty()) "Suggeriti (${suggestions.size})" else "Suggeriti",
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                )
                Tab(
                    selected = selectedTabIndex == 1,
                    onClick = { selectedTabIndex = 1 },
                    text = {
                        Text(
                            text = if (selectedIds.isNotEmpty()) "Manuale (${selectedIds.size})" else "Manuale",
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                )
            }

            if (selectedTabIndex == 0) {
                if (suggestions.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Text(
                                text = "Nessun nuovo suggerimento automatico",
                                color = ConfluoTextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Puoi comunque cercare e unire manualmente le chat nella scheda Manuale.",
                                color = ConfluoTextSecondary,
                                fontSize = 13.sp,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            TextButton(onClick = { selectedTabIndex = 1 }) {
                                Text("Vai a Manuale")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(suggestions, key = { it.key }) { suggestion ->
                            Surface(
                                color = ConfluoSurfaceElevated,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = suggestion.displayName,
                                                color = ConfluoTextPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "${suggestion.rooms.size} chat trovate",
                                                color = ConfluoTextSecondary,
                                                fontSize = 12.sp,
                                            )
                                        }
                                        Button(
                                            onClick = { onAcceptSuggestion(suggestion) },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        ) {
                                            Text("Unisci", fontSize = 13.sp)
                                        }
                                        IconButton(
                                            onClick = { onDismissSuggestion(suggestion.key) },
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Ignora suggerimento",
                                                tint = ConfluoTextSecondary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))
                                    HorizontalDivider(color = ConfluoDivider)
                                    Spacer(modifier = Modifier.height(8.dp))

                                    suggestion.rooms.forEach { member ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            AvatarWithNetworkBadge(
                                                name = member.displayName,
                                                network = member.network,
                                                avatarUrl = member.avatarUrl,
                                                size = 32.dp,
                                                onLoadAvatar = onLoadAvatar,
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = member.displayName,
                                                    color = ConfluoTextPrimary,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (member.lastMessage.isNotBlank()) {
                                                    Text(
                                                        text = member.lastMessage,
                                                        color = ConfluoTextSecondary,
                                                        fontSize = 11.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            NetworkPill(network = member.network)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("Cerca chat da unire...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(onClick = { search = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Pulisci")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        items(filteredRooms, key = { it.id }) { room ->
                            val isSelected = room.id in selectedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        selectedIds = if (isSelected) selectedIds - room.id else selectedIds + room.id
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + room.id else selectedIds - room.id
                                    },
                                )
                                AvatarWithNetworkBadge(
                                    name = room.displayName,
                                    network = room.network,
                                    avatarUrl = room.avatarUrl,
                                    size = 38.dp,
                                    onLoadAvatar = onLoadAvatar,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = room.displayName,
                                        color = ConfluoTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (room.isMerged && room.mergedRooms.isNotEmpty()) {
                                            room.mergedRooms.map { it.network }.distinct().take(3).forEach { net ->
                                                NetworkPill(network = net)
                                            }
                                        } else {
                                            NetworkPill(network = room.network)
                                        }
                                        if (room.lastMessage.isNotBlank()) {
                                            Spacer(modifier = Modifier.width(2.dp))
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
            }
        }
    }
}
