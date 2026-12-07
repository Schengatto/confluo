package it.farnararo.beeper.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.beeper.model.BridgeCategory
import it.farnararo.beeper.model.BridgeStatus
import it.farnararo.beeper.ui.theme.BeeperBackground
import it.farnararo.beeper.ui.theme.BeeperPrimary
import it.farnararo.beeper.ui.theme.BeeperSuccess
import it.farnararo.beeper.ui.theme.BeeperSurface
import it.farnararo.beeper.ui.theme.BeeperSurfaceElevated
import it.farnararo.beeper.ui.theme.BeeperTextPrimary
import it.farnararo.beeper.ui.theme.BeeperTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgesScreen(
    bridges: List<BridgeStatus>,
    onBack: () -> Unit,
    onOpenBotRoom: (String) -> Unit,
    onConnectBot: (botUserId: String, displayName: String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(bridges, query) {
        if (query.isBlank()) bridges
        else bridges.filter {
            it.network.displayName.contains(query, ignoreCase = true) ||
                it.botUserId.contains(query, ignoreCase = true)
        }
    }
    val grouped = remember(filtered) {
        val order = listOf(BridgeCategory.AI, BridgeCategory.MESSAGING, BridgeCategory.SOCIAL)
        order.mapNotNull { cat ->
            val list = filtered.filter { it.network.category == cat }
            if (list.isEmpty()) null else cat to list
        }
    }

    Scaffold(
        containerColor = BeeperBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BeeperSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = BeeperTextPrimary,
                        )
                    }
                },
                title = {
                    Text("Aggiungi Account & Bridge", color = BeeperTextPrimary, fontWeight = FontWeight.Bold)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Cerca rete o assistente AI...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                grouped.forEach { (category, itemsInCategory) ->
                    item(key = "header_${category.name}") {
                        Text(
                            text = category.label,
                            color = BeeperTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(itemsInCategory, key = { it.network.name }) { bridge ->
                        Surface(
                            color = BeeperSurfaceElevated,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(bridge.network.badgeColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = bridge.network.shortLabel,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = bridge.network.displayName,
                                            color = BeeperTextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.sp,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (bridge.isConnected) BeeperSuccess else BeeperTextSecondary),
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = bridge.summary,
                                        color = BeeperTextSecondary,
                                        fontSize = 12.sp,
                                    )
                                }

                                if (bridge.roomId != null) {
                                    TextButton(onClick = { onOpenBotRoom(bridge.roomId) }) {
                                        Text("Apri", color = BeeperPrimary, fontWeight = FontWeight.SemiBold)
                                    }
                                } else {
                                    TextButton(onClick = {
                                        onConnectBot(bridge.botUserId, bridge.network.displayName)
                                    }) {
                                        Text("Connetti", color = BeeperPrimary, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
