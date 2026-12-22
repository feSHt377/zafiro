package com.fesht3.zafiro.app.ui.model.home

import com.fesht3.zafiro.app.conversation.ConversationRecord
import com.fesht3.zafiro.app.conversation.ConversationRepo
import com.fesht3.zafiro.app.conversation.ConversationSummary
import com.fesht3.zafiro.app.conversation.ForkKind
import com.fesht3.zafiro.app.conversation.ForkResult
import com.fesht3.zafiro.repo.XRepo

object DefaultHomeConversationStore : HomeConversationStore {
    override suspend fun listConversations(): List<ConversationSummary> =
        ConversationRepo.listConversations()

    override suspend fun lastOpenedConversationId(): String = XRepo.lastOpenedConversationId()
    override suspend fun setLastOpenedConversationId(value: String) =
        XRepo.setLastOpenedConversationId(value)

    override suspend fun loadLastConversationOnStartup(): Boolean =
        XRepo.loadLastConversationOnStartup()

    override suspend fun getConversation(
        id: String,
    ): ConversationRecord? {
        return ConversationRepo.getConversation(id)
    }

    override suspend fun updateDraft(conversationId: String, draftText: String) {
        ConversationRepo.updateDraft(conversationId = conversationId, draftText = draftText)
    }

    override suspend fun deleteConversation(id: String) {
        ConversationRepo.deleteConversation(id)
    }

    override suspend fun forkAtTurn(
        sourceId: String,
        turnIndex: Int,
        kind: ForkKind,
    ): ForkResult? {
        return ConversationRepo.forkAtTurn(
            sourceId = sourceId,
            turnIndex = turnIndex,
            kind = kind,
        )
    }
}
