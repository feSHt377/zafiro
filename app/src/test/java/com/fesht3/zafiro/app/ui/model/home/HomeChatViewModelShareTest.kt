package com.fesht3.zafiro.app.ui.model.home

import com.niki914.okia.message.AssistantMessage
import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.Message
import com.fesht3.zafiro.app.ui.model.MainDispatcherRule
import com.fesht3.zafiro.app.util.SilentLoggerRule
import com.fesht3.zafiro.service.ServiceRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class HomeChatViewModelShareTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    @get:Rule
    val silentLoggerRule = SilentLoggerRule()

    @After
    fun tearDown() {
        ServiceRegistry.clearForTest()
    }

    @Test
    fun receiveShareWithoutOpenConversationLoadsMostRecentAndAppendsTextAndImage() = runTest {
        val store = FakeHomeConversationStore()
        store.createRecord("older", "older", updatedAt = 10)
        store.createRecord("latest", "latest", updatedAt = 30)
        store.createRecord("middle", "middle", updatedAt = 20)
        store.setSnapshot("latest", snapshotOf(
            Message.User(listOf(ContentBlock.Text("latest question"))),
            Message.Assistant(AssistantMessage(listOf(ContentBlock.Text("latest answer")))),
        ))
        store.updateDraft("latest", "saved draft")
        val fixture = fixture(store = store)

        fixture.vm.sendIntent(HomeChatIntent.ReceiveShare(
            imageUris = listOf("content://share/image-1"),
            text = "shared caption",
        ))
        advanceUntilIdle()

        val state = fixture.vm.uiStateFlow.value
        assertEquals(listOf("latest"), fixture.agent.loadedIds.map { it.value })
        assertEquals("latest", state.currentConversationId)
        assertEquals("latest question", state.turns.single().userText)
        assertEquals("saved draft\nshared caption", state.input)
        assertEquals("saved draft\nshared caption", fixture.agent.draft.value.text)
        assertTrue(state.pendingImages.single().path.endsWith("image-1.jpg"))
        assertEquals("saved draft\nshared caption", store.getConversation("latest")!!.draftText)
    }

    @Test
    fun receiveShareKeepsOpenConversationEvenWhenAnotherIsMoreRecent() = runTest {
        val store = FakeHomeConversationStore()
        store.createRecord("open", "open", updatedAt = 10)
        store.createRecord("newer", "newer", updatedAt = 50)
        store.setSnapshot("open", snapshotOf(Message.User(listOf(ContentBlock.Text("open question")))))
        store.setSnapshot("newer", snapshotOf(Message.User(listOf(ContentBlock.Text("newer question")))))
        val fixture = fixture(store = store)
        fixture.vm.sendIntent(HomeChatIntent.LoadConversation("open"))
        advanceUntilIdle()
        fixture.vm.sendIntent(HomeChatIntent.InputChanged("unsaved typing"))
        runCurrent()

        fixture.vm.sendIntent(HomeChatIntent.ReceiveShare(
            imageUris = listOf("content://share/image-2"),
            text = "https://example.com/link",
        ))
        advanceUntilIdle()

        val state = fixture.vm.uiStateFlow.value
        assertEquals(listOf("open"), fixture.agent.loadedIds.map { it.value })
        assertEquals("open", state.currentConversationId)
        assertEquals("open question", state.turns.single().userText)
        assertEquals("unsaved typing\nhttps://example.com/link", state.input)
        assertEquals("unsaved typing\nhttps://example.com/link", fixture.agent.draft.value.text)
        assertTrue(state.pendingImages.single().path.endsWith("image-2.jpg"))
    }

    @Test
    fun receiveShareWithoutAnySavedConversationStaysInNewUnsavedConversation() = runTest {
        val fixture = fixture()

        fixture.vm.sendIntent(HomeChatIntent.ReceiveShare(
            imageUris = listOf("content://share/image-3"),
            text = "hello from share",
        ))
        advanceUntilIdle()

        val state = fixture.vm.uiStateFlow.value
        assertTrue(fixture.agent.loadedIds.isEmpty())
        assertNull(state.currentConversationId)
        assertEquals("hello from share", state.input)
        assertEquals("hello from share", fixture.agent.draft.value.text)
        assertTrue(state.pendingImages.single().path.endsWith("image-3.jpg"))
    }

    @Test
    fun receiveShareWaitsForStartupRestoreBeforeChoosingTarget() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeHomeConversationStore(restoreOnStartup = true, startupGate = gate)
        store.createRecord("restored", "restored", updatedAt = 10)
        store.setSnapshot("restored", snapshotOf(Message.User(listOf(ContentBlock.Text("restored question")))))
        store.setLastOpenedConversationId("restored")
        store.createRecord("newer", "newer", updatedAt = 50)
        val fixture = fixture(store = store)

        fixture.vm.sendIntent(HomeChatIntent.ReceiveShare(
            imageUris = listOf("content://share/image-4"),
            text = "caption",
        ))
        runCurrent()

        assertNull(fixture.vm.uiStateFlow.value.currentConversationId)
        assertTrue(fixture.agent.loadedIds.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        val state = fixture.vm.uiStateFlow.value
        assertEquals(listOf("restored"), fixture.agent.loadedIds.map { it.value })
        assertEquals("restored", state.currentConversationId)
        assertEquals("caption", state.input)
        assertTrue(state.pendingImages.single().path.endsWith("image-4.jpg"))
    }
}
