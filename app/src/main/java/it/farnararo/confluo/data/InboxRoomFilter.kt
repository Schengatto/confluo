package it.farnararo.confluo.data

import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesControllerInterface
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind

internal val inboxRoomFilter: RoomListEntriesDynamicFilterKind = RoomListEntriesDynamicFilterKind.NonLeft

internal fun RoomListDynamicEntriesControllerInterface.showInboxRooms(): Boolean = setFilter(inboxRoomFilter)
