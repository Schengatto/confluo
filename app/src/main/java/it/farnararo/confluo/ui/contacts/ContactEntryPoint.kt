package it.farnararo.confluo.ui.contacts

import androidx.compose.runtime.Composable
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.ContactBook
import it.farnararo.confluo.model.UnifiedContact

@Composable
fun ContactEntryPoint(
    room: ChatRoomSummary,
    allRooms: List<ChatRoomSummary>,
    contacts: List<UnifiedContact>,
    callbacks: ContactCallbacks,
    onOpenLinkedRoom: (roomId: String) -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
    onDismiss: () -> Unit,
) {
    val isLinked = ContactBook(contacts).contactForRoom(room.id) != null
    if (isLinked) {
        ContactSheet(
            room = room,
            allRooms = allRooms,
            contacts = contacts,
            callbacks = callbacks,
            onOpenLinkedRoom = onOpenLinkedRoom,
            onLoadAvatar = onLoadAvatar,
            onDismiss = onDismiss,
        )
        return
    }
    LinkContactDialog(
        room = room,
        contacts = contacts,
        onCreateContact = { name ->
            callbacks.onLinkToNewContact(name, room.id)
            onDismiss()
        },
        onSelectContact = { contactId ->
            callbacks.onLinkToContact(contactId, room.id)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}
