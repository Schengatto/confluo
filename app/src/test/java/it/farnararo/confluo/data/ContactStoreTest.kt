package it.farnararo.confluo.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import it.farnararo.confluo.model.UnifiedContact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContactStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val openJobs = mutableListOf<Job>()

    private val contactsFile: File by lazy { File(temporaryFolder.root, "contacts.preferences_pb") }

    private fun openDataStore(): DataStore<Preferences> {
        val job = Job()
        openJobs += job
        return PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { contactsFile },
        )
    }

    private fun closeOpenDataStores() = runBlocking {
        openJobs.forEach { it.cancel() }
        openJobs.forEach { it.join() }
        openJobs.clear()
    }

    @After
    fun tearDown() = closeOpenDataStores()

    private val anna = UnifiedContact("anna", "Anna", "likes tea", listOf("!wa", "!tg"))
    private val bruno = UnifiedContact("bruno", "Bruno", "", listOf("!sig"))

    @Test
    fun contactsFlowIsEmptyWhenNothingWasStored() = runTest {
        val store = ContactStore(openDataStore())

        assertTrue(store.contactsFlow.first().isEmpty())
    }

    @Test
    fun updatedContactsRoundTripThroughTheFlow() = runTest {
        val store = ContactStore(openDataStore())

        store.update { listOf(anna, bruno) }

        assertEquals(listOf(anna, bruno), store.contactsFlow.first())
    }

    @Test
    fun updateReceivesTheCurrentContactsAndReplacesThem() = runTest {
        val store = ContactStore(InMemoryPreferencesDataStore())
        store.update { listOf(anna) }

        store.update { current -> current.map { it.copy(notes = "new") } + bruno }

        assertEquals(listOf(anna.copy(notes = "new"), bruno), store.contactsFlow.first())
    }

    @Test
    fun notesSurviveRecreatingTheStoreOnTheSameFile() = runTest {
        ContactStore(openDataStore()).update { listOf(anna) }
        closeOpenDataStores()

        val reopened = ContactStore(openDataStore())

        assertEquals(listOf(anna), reopened.contactsFlow.first())
        assertEquals("likes tea", reopened.contactsFlow.first().single().notes)
    }

    @Test
    fun corruptJsonYieldsAnEmptyList() = runTest {
        val dataStore = openDataStore()
        dataStore.edit { it[ContactStore.CONTACTS_KEY] = "{not valid json" }

        assertTrue(ContactStore(dataStore).contactsFlow.first().isEmpty())
    }

    @Test
    fun updateRecoversFromCorruptJsonUsingAnEmptyList() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        dataStore.edit { it[ContactStore.CONTACTS_KEY] = "[[[" }
        val store = ContactStore(dataStore)

        store.update { current -> current + bruno }

        assertEquals(listOf(bruno), store.contactsFlow.first())
    }
}

private class InMemoryPreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())

    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}
