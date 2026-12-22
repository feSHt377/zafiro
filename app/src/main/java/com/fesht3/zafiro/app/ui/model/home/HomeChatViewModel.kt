package com.fesht3.zafiro.app.ui.model.home

import androidx.lifecycle.viewModelScope
import com.niki914.logging.Logger
import com.niki914.uikit.base.ComposeMVIViewModel
import com.fesht3.zafiro.api.Agent
import com.fesht3.zafiro.api.Approver
import com.fesht3.zafiro.api.TurnStart
import com.fesht3.zafiro.api.model.ApprovalDecision
import com.fesht3.zafiro.api.model.ApprovalRequest
import com.fesht3.zafiro.api.model.Conversation
import com.fesht3.zafiro.api.model.ConversationId
import com.fesht3.zafiro.api.model.DraftImage
import com.fesht3.zafiro.api.model.FileRef
import com.fesht3.zafiro.api.model.isRunning
import com.fesht3.zafiro.app.conversation.ConversationFormatter
import com.fesht3.zafiro.app.conversation.ForkKind
import com.fesht3.zafiro.app.share.SharedFileInbox
import com.fesht3.zafiro.app.ui.model.TextPacer
import com.fesht3.zafiro.app.ui.model.configSummaries
import com.fesht3.zafiro.business.application.ApplicationService
import com.fesht3.zafiro.business.files.FileAttachResult
import com.fesht3.zafiro.business.files.FilesService
import com.fesht3.zafiro.repo.LlmConfigsDocument
import com.fesht3.zafiro.repo.XRepo
import com.fesht3.zafiro.service.requireService
import java.io.File
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 对话页的 UI 状态持有者。
 *
 * 内容与执行归 [Agent]：回合列表从 `conversation` 映射，生成中从 `status.phase` 派生，
 * 命令全部转发。本类只持有 UI 本地状态（输入框文本、展开态、操作行、标题、加载中）
 * 与打字机节流。
 *
 * 输入框文本以本类为准、单向推给 `Agent.draft`：再加一跳异步读回会加重已知的输入法
 * 乱序问题（见 `Draft` 的契约注释）。待发送图片是例外——落盘是异步的，只能从
 * `draft` 读回。
 *
 * 草稿文本的落盘按按键节流写 Room，契约明确把这一步留在 app 侧。
 */
class HomeChatViewModel internal constructor(
    private val conversations: HomeConversationStore = DefaultHomeConversationStore,
    // 节流器可注入：单测传 delayFn = {} 把放出节奏与状态机解耦（同 TextPacerTest 的用法）
    private val textPacer: TextPacer = TextPacer(),
    // thinking 与正文在流中交织（thinking → tool → text），坐标系独立，单独实例
    private val thinkingPacer: TextPacer = TextPacer(),
    // 配置读写可注入：单测不碰 XRepo（与 ConfigureViewModelDependencies 同法）
    private val loadLlmConfigs: suspend () -> LlmConfigsDocument = { XRepo.llmConfigs.document() },
    private val setActiveLlmConfig: suspend (String) -> Unit = { XRepo.llmConfigs.setActive(it) },
) : ComposeMVIViewModel<HomeChatIntent, HomeChatUiState, HomeChatEffect>() {
    private val agent: Agent get() = requireService()
    private val files: FilesService get() = requireService()
    private var draftSaveJob: Job? = null
    private var startupRestoreAttempted = false
    private var startupRestoreJob: Job? = null

    /**
     * 前台审批来源：请求落到 [HomeChatUiState.pendingApproval]，
     * UI 裁决后经 [HomeChatIntent.ResolveApproval] 回灌。
     * 在途请求被取消（别处先结算 / 回合被停 / 本 ViewModel 销毁）时收起对话框。
     */
    private val approvalApprover = ForegroundDialogApprover { pending ->
        updateState { copy(pendingApproval = pending) }
    }

    /** 正在节流的文本块；块 id 变化 = 新段开始，节流器归零。 */
    private var pacedTextBlockId: String? = null

    /** 正在节流的思考块。 */
    private var pacedThinkingBlockId: String? = null
    private var conversationBeingLoaded: String? = null
    private val seenThinkingKeys = mutableSetOf<String>()

    init {
        agent.addApprover(approvalApprover)
        observeAgent()
        restoreLastConversationOnStartup()
        viewModelScope.launch { refreshConfigs() }
    }

    override fun initUiState(): HomeChatUiState = HomeChatUiState()

    override suspend fun handleIntent(intent: HomeChatIntent) {
        when (intent) {
            is HomeChatIntent.InputChanged -> onInputChanged(intent.value)
            HomeChatIntent.Send -> sendCurrentInput()
            is HomeChatIntent.ImageAttached -> attachImage(intent.uri)
            is HomeChatIntent.ImageRemoved -> removeImage(intent.id)
            is HomeChatIntent.FileAttached -> attachFile(intent.uri)
            is HomeChatIntent.FileRemoved -> removeFile(intent.id)
            is HomeChatIntent.CameraCaptured -> attachCameraImage(intent.uri, intent.path)
            is HomeChatIntent.ReceiveShare -> receiveShare(intent)
            HomeChatIntent.StopGenerating -> stopGenerating()
            HomeChatIntent.NewConversation -> startNewConversation()
            is HomeChatIntent.LoadConversation -> loadConversation(intent.id)
            is HomeChatIntent.DeleteConversation -> deleteConversationNow(intent.id)
            is HomeChatIntent.ToggleToolRun -> toggleToolRun(intent.turnId, intent.runStartIndex)
            is HomeChatIntent.ToggleToolResult -> toggleToolResult(
                intent.turnId, intent.runStartIndex, intent.toolIndex,
            )

            is HomeChatIntent.ToggleThinking -> toggleThinking(intent.turnId, intent.blockIndex)
            is HomeChatIntent.ToggleActionRow -> toggleActionRow(intent.turnId, intent.source)
            is HomeChatIntent.ReGenerateAt -> reGenerateAt(intent.turnId)
            is HomeChatIntent.ForkAt -> forkAt(intent.turnId)
            is HomeChatIntent.RewindAt -> rewindAt(intent.turnId)
            is HomeChatIntent.ResolveApproval -> approvalApprover.settle(intent.decision)
            HomeChatIntent.RefreshConfigs -> refreshConfigs()
            HomeChatIntent.ShowConfigSheet -> {
                refreshConfigs()
                updateState { copy(showConfigSheet = true) }
            }

            HomeChatIntent.HideConfigSheet -> updateState { copy(showConfigSheet = false) }
            is HomeChatIntent.SelectConfig -> selectConfig(intent.configId)
        }
    }

    // ── LLM 配置切换 ────────────────────────────────────────────────────────

    /** 重读配置列表。失败保留旧快照：胶囊短暂显示旧模型，好过整块消失。 */
    private suspend fun refreshConfigs() {
        runCatching { loadLlmConfigs() }
            .onSuccess { document ->
                updateState {
                    copy(
                        llmConfigs = document.configSummaries(),
                        activeConfigId = document.activeId,
                    )
                }
            }
            .onFailure { Logger.w(LOG_TAG, "load llm configs failed ${it.message}") }
    }

    /**
     * 切换到另一份配置。运行时每回合开头重读生效配置
     * （`LLMController.stream` → `refresh`），故下一条消息即用新模型，
     * 无需重建会话；协议变化时会话树也会经 export/restore 延续。
     */
    private suspend fun selectConfig(configId: String) {
        updateState { copy(showConfigSheet = false) }
        if (configId == currentState.activeConfigId) return
        runCatching { setActiveLlmConfig(configId) }
            .onSuccess {
                Logger.i(LOG_TAG, "switch llm config id=$configId")
                refreshConfigs()
            }
            .onFailure { Logger.w(LOG_TAG, "switch llm config failed ${it.message}") }
    }

    // ── Agent 观察 ──────────────────────────────────────────────────────────

    private fun observeAgent() {
        viewModelScope.launch {
            agent.status.collect { status ->
                updateState { copy(isGenerating = status.isRunning) }
            }
        }
        viewModelScope.launch {
            agent.conversation.collectLatest { conversation ->
                if (!currentState.isLoadingConversation) {
                    applyConversation(conversation, animateTail = true)
                }
            }
        }
        viewModelScope.launch {
            agent.draft.collect { draft ->
                if (!currentState.isLoadingConversation) {
                    val pendingImages = draft.images.mapNotNull { it.toHomeImage() }
                    val pendingFiles = draft.files.map { it.toHomeFile() }
                    updateState {
                        copy(pendingImages = pendingImages, pendingFiles = pendingFiles)
                    }
                }
            }
        }
    }

    /**
     * 契约回合 → UI 回合，尾部文本块与思考块按 [TextPacer] 节奏放出。
     *
     * 节流只作用于展示：`Agent.conversation` 始终是全文，这里按块 id 记住已放出的
     * 长度，新发射到来时从已放出处继续追。`StateFlow` 合并中间发射不影响结果，
     * 追赶的终点是最新全文。
     */
    private suspend fun applyConversation(conversation: Conversation, animateTail: Boolean = true) {
        if (conversationBeingLoaded != null && conversation.id?.value != conversationBeingLoaded) return
        val isLoadedConversation = conversation.id?.value == conversationBeingLoaded
        val target = conversation.toHomeTurns().toMutableList()
        val loaded = !animateTail || isLoadedConversation
        if (isLoadedConversation) conversationBeingLoaded = null

        val last = target.lastOrNull()
        var paceBlockIndex = -1
        var paceKind: String? = null
        if (last != null && !loaded) {
            val index = last.blocks.lastIndex
            when (val block = last.blocks.lastOrNull()) {
                is HomeChatBlock.Text -> {
                    val id = "${last.id}:$index"
                    if (id != pacedTextBlockId) {
                        textPacer.reset()
                        pacedTextBlockId = id
                    }
                    paceBlockIndex = index
                    paceKind = "text"
                    target[target.lastIndex] = last.copy(blocks = last.blocks.toMutableList().also {
                        it[index] = block.copy(text = block.text.take(textPacer.released))
                    })
                }

                is HomeChatBlock.Thinking -> {
                    val id = "${last.id}:$index"
                    if (id != pacedThinkingBlockId) {
                        thinkingPacer.reset()
                        pacedThinkingBlockId = id
                    }
                    paceBlockIndex = index
                    paceKind = "thinking"
                    target[target.lastIndex] = last.copy(blocks = last.blocks.toMutableList().also {
                        it[index] = block.copy(text = block.text.take(thinkingPacer.released))
                    })
                }

                else -> Unit
            }
        } else if (loaded) {
            last?.blocks?.lastIndex?.let { index ->
                when (last.blocks.getOrNull(index)) {
                    is HomeChatBlock.Text -> {
                        textPacer.syncReleased((last.blocks[index] as HomeChatBlock.Text).text.length)
                        pacedTextBlockId = "${last.id}:$index"
                    }
                    is HomeChatBlock.Thinking -> {
                        thinkingPacer.syncReleased((last.blocks[index] as HomeChatBlock.Thinking).text.length)
                        pacedThinkingBlockId = "${last.id}:$index"
                    }
                    else -> Unit
                }
            }
        }

        val id = conversation.id?.value
        val title = when {
            id == null -> null
            isLoadedConversation -> currentState.currentConversationTitle
            id != currentState.currentConversationId -> conversation.turns.firstOrNull()?.userText
                ?.let(ConversationFormatter::titleFromFirstInput)?.takeIf { it.isNotBlank() }
            else -> currentState.currentConversationTitle
        }
        updateState {
            copy(
                turns = target,
                currentConversationId = id,
                currentConversationTitle = title,
                conversationVersion = conversationVersion + 1,
            )
        }
        refreshAutoExpandedThinking()

        if (last != null && paceBlockIndex >= 0) {
            val fullText = when (paceKind) {
                "text" -> (last.blocks[paceBlockIndex] as HomeChatBlock.Text).text
                else -> (last.blocks[paceBlockIndex] as HomeChatBlock.Thinking).text
            }
            val pacer = if (paceKind == "text") textPacer else thinkingPacer
            pacer.pace(fullText.length) { _, to ->
                updateTailBlock(last.id, paceBlockIndex, paceKind == "text") { block ->
                    when (block) {
                        is HomeChatBlock.Text -> block.copy(text = fullText.take(to))
                        is HomeChatBlock.Thinking -> block.copy(text = fullText.take(to))
                        else -> block
                    }
                }
            }
        }
    }

    private fun updateTailBlock(
        turnId: Long,
        blockIndex: Int,
        isText: Boolean,
        transform: (HomeChatBlock) -> HomeChatBlock,
    ) {
        updateState {
            val turnIndex = turns.indexOfLast { it.id == turnId }
            if (turnIndex < 0) return@updateState this
            val turn = turns[turnIndex]
            if (turn.blocks.getOrNull(blockIndex)?.let { (it is HomeChatBlock.Text) == isText } != true) {
                return@updateState this
            }
            copy(
                turns = turns.toMutableList().also { list ->
                    list[turnIndex] = turn.copy(blocks = turn.blocks.toMutableList().also {
                        it[blockIndex] = transform(it[blockIndex])
                    })
                },
                conversationVersion = conversationVersion + 1,
            )
        }
    }

    private fun refreshAutoExpandedThinking() {
        val newActiveKey = currentState.turns.flatMap { turn ->
            turn.blocks.mapIndexedNotNull { index, block ->
                if (block is HomeChatBlock.Thinking && seenThinkingKeys.add("${turn.id}_$index") && !block.isComplete) {
                    "${turn.id}_$index"
                } else null
            }
        }.lastOrNull()
        // TODO: Move the auto-scroll decision from Compose's activeThinkingKey check into ViewModel state.
        val activeKeys = currentState.turns.flatMap { turn ->
            turn.blocks.mapIndexedNotNull { index, block ->
                if (block is HomeChatBlock.Thinking && !block.isComplete) "${turn.id}_$index" else null
            }
        }
        updateState {
            copy(
                expandedThinking = if (newActiveKey == null) expandedThinking
                else (expandedThinking - autoExpandedThinking) + newActiveKey,
                autoExpandedThinking = if (newActiveKey == null) autoExpandedThinking else setOf(newActiveKey),
                activeThinkingKey = activeKeys.lastOrNull(),
            )
        }
    }

    // ── 输入 ────────────────────────────────────────────────────────────────

    private fun onInputChanged(value: String) {
        updateState { copy(input = value) }
        agent.updateDraft { it.copy(text = value) }
        val conversationId = agent.conversation.value.id ?: return
        draftSaveJob?.cancel()
        draftSaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(DRAFT_SAVE_DEBOUNCE_MS)
            conversations.updateDraft(conversationId = conversationId.value, draftText = value)
        }
    }

    /** 选图：追加一个待落盘项，实现侧完成后归约成 Ready，图片条从 `draft` 读回。 */
    private fun attachImage(uri: String) {
        agent.updateDraft { draft ->
            if (draft.images.any { it is DraftImage.Pending && it.uri == uri }) draft
            else draft.copy(images = draft.images + DraftImage.Pending(uri))
        }
    }

    private fun removeImage(id: String) {
        agent.updateDraft { draft ->
            draft.copy(images = draft.images.filterNot { image ->
                when (image) {
                    is DraftImage.Pending -> image.uri == id
                    is DraftImage.Ready -> image.attachment.path.hashCode().toString() == id
                }
            })
        }
    }

    /**
     * 附件：解析路径 → 缺全局文件访问权就跳设置页申请 → 拿到才加卡片。
     *
     * 挂起可能长达 60s（等用户从设置页回来），所以放在本协程里而不是 Compose 回调里。
     * 失败经 effect 回吐一句 toast，不占状态。
     */
    private suspend fun attachFile(uri: String) {
        val startedAt = System.currentTimeMillis()
        val result = try {
            files.attach(uri)
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            Logger.w(LOG_TAG, "attach file failed uri=$uri reason=${throwable.message}")
            FileAttachResult.Unreadable
        }
        // uri 带着 authority + docId，ms 是用户实际感受到的耗时（权限链最长可达分钟级）
        Logger.i(
            LOG_TAG,
            "attach file result=${result::class.simpleName} ms=${System.currentTimeMillis() - startedAt} uri=$uri",
        )
        when (result) {
            is FileAttachResult.Ok -> addFile(result.file)
            FileAttachResult.Unresolvable ->
                sendEffect(HomeChatEffect.FileAttachFailed(FileAttachReason.Unresolvable))
            FileAttachResult.NoPermission ->
                sendEffect(HomeChatEffect.FileAttachFailed(FileAttachReason.NoPermission))
            FileAttachResult.Unreadable ->
                sendEffect(HomeChatEffect.FileAttachFailed(FileAttachReason.Unreadable))
        }
    }

    /** 按 path 去重（同图片按 uri/path 去重）。 */
    private fun addFile(file: FileRef) {
        agent.updateDraft { draft ->
            if (draft.files.any { it.path == file.path }) draft
            else draft.copy(files = draft.files + file)
        }
    }

    private fun removeFile(id: String) {
        agent.updateDraft { draft ->
            draft.copy(files = draft.files.filterNot { it.path.hashCode().toString() == id })
        }
    }

    /**
     * 相机拍完：先把原图存进相册，再走既有图片链路，等 ingest 把字节拷进沙箱之后再删
     * cache 里那份原图。
     *
     * 不能像入口层那样当场删：那时字节还没被拷走，删了就没源可读了。
     * 相册保存成功时，ingest 失败也删（照片已在相册，cache 只是重复占盘）；
     * 两边都没成功时保留 cache 原图，避免照片彻底丢失。
     */
    private suspend fun attachCameraImage(uri: String, path: String) {
        val appContext = requireService<ApplicationService>().getApplication()
        val source = File(path)
        val savedToGallery = saveCameraCaptureToGallery(appContext, source)
        val before = agent.draft.value.images.count { it is DraftImage.Ready }
        attachImage(uri)
        val settled = agent.draft.first { draft ->
            draft.images.none { it is DraftImage.Pending && it.uri == uri }
        }
        val attached = settled.images.count { it is DraftImage.Ready } > before
        if (!attached) {
            Logger.w(LOG_TAG, "camera ingest failed uri=$uri savedToGallery=$savedToGallery")
        }
        if (attached || savedToGallery) {
            runCatching { source.delete() }
                .onFailure { Logger.w(LOG_TAG, "camera temp file delete failed path=$path") }
        } else {
            Logger.w(LOG_TAG, "camera capture kept in cache path=$path")
        }
    }

    private suspend fun sendCurrentInput() {
        val hasContent = currentState.input.isNotBlank() ||
                currentState.pendingImages.isNotEmpty() ||
                currentState.pendingFiles.isNotEmpty()
        // 生成中再次发送：先打断当前回合（已产出内容保留），等取消清理完成后再
        // 把新问题作为下一轮插入，否则 stream() 会撞上活跃回合返回 Busy。
        if (hasContent && (currentState.isGenerating || agent.status.value.isRunning)) {
            val stopped = withTimeoutOrNull(SEND_AFTER_STOP_TIMEOUT_MS) { agent.stopAndAwait() }
            if (stopped == null) {
                Logger.w(LOG_TAG, "send while generating: stop timed out, draft kept")
                return
            }
        }
        agent.updateDraft { it.copy(text = currentState.input.trim()) }
        // stream() is synchronous; don't let it consume Pending images before AgentImpl finishes ingest.
        agent.draft.first { draft -> draft.images.none { it is DraftImage.Pending } }
        updateState { copy(isGenerating = true) }
        val result = agent.stream()
        Logger.i(LOG_TAG, "send result=$result")
        if (result != TurnStart.Started) {
            updateState {
                copy(isGenerating = agent.status.value.isRunning)
            }
            return
        }
        draftSaveJob?.cancel()
        draftSaveJob = null
        // 输入框以本类为准：发起即清空，不从 draft 读回
        updateState {
            copy(
                input = "",
                pendingImages = emptyList(),
                pendingFiles = emptyList(),
                activeThinkingKey = null,
                autoExpandedThinking = emptySet(),
                // 旧回合的操作行随新回合消失：旧 turn 失去 isLastTurn 后
                // canToggleUserAction 变 false，不清则操作行永远挂着无法收回
                expandedActionTurnId = null,
                expandedActionSource = null,
            )
        }
    }

    private suspend fun stopGenerating() {
        if (!currentState.isGenerating) return
        agent.stop()
        updateState { copy(activeThinkingKey = null) }
        applyConversation(agent.conversation.value, animateTail = false)
    }

    // ── 分享接收 ────────────────────────────────────────────────────────────

    /**
     * 系统分享的内容挂到当前对话：
     * 已打开的会话（id 非空）永远是目标，不因库里别的会话更新而切走；
     * 只有当前没有打开任何会话时，才回落到最近更新的已保存会话（带草稿恢复），
     * 没有存档则留在当前新会话。文本、图片、文件都追加进该会话的草稿。
     */
    private suspend fun receiveShare(share: HomeChatIntent.ReceiveShare) {
        if (share.imageUris.isEmpty() && share.fileUris.isEmpty() && share.text.isNullOrBlank()) return
        awaitInFlightConversationLoad()
        val openConversationId = agent.conversation.value.id?.value ?: currentState.currentConversationId
        if (openConversationId == null) {
            val latestId = latestSavedConversationId()
            if (latestId != null) {
                try {
                    loadConversation(latestId, restoreDraft = true)
                } catch (throwable: Throwable) {
                    if (throwable is CancellationException) throw throwable
                    Logger.w(LOG_TAG, "receive share: load latest failed id=$latestId reason=${throwable.message}")
                }
            }
        }
        appendSharedText(share.text)
        share.imageUris.forEach(::attachImage)
        importSharedFiles(share.fileUris)
        Logger.i(
            LOG_TAG,
            "receive share conversationId=${agent.conversation.value.id?.value} " +
                "images=${share.imageUris.size} files=${share.fileUris.size} text=${!share.text.isNullOrBlank()}",
        )
    }

    /** 等启动恢复等在途加载落定再选目标；有界等待，超时按当前状态继续，不阻塞 Intent 消费协程。 */
    private suspend fun awaitInFlightConversationLoad() {
        val restore = startupRestoreJob
        if ((restore == null || !restore.isActive) && !currentState.isLoadingConversation) return
        val settled = withTimeoutOrNull(SHARE_LOAD_WAIT_TIMEOUT_MS) {
            restore?.join()
            uiStateFlow.first { !it.isLoadingConversation }
        }
        if (settled == null) {
            Logger.w(LOG_TAG, "receive share: wait in-flight conversation load timed out")
        }
    }

    private suspend fun latestSavedConversationId(): String? {
        val summaries = try {
            conversations.listConversations()
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            Logger.w(LOG_TAG, "receive share: list conversations failed reason=${throwable.message}")
            return null
        }
        return summaries.maxByOrNull { it.updatedAt }?.id
    }

    /** 追加到输入框：已有非空文本时另起一行；走既有 InputChanged 草稿链路（含落盘节流）。 */
    private fun appendSharedText(text: String?) {
        val shared = text?.takeIf { it.isNotBlank() } ?: return
        val existing = currentState.input
        val merged = if (existing.isBlank()) shared else existing.trimEnd('\n') + "\n" + shared
        onInputChanged(merged)
    }

    /**
     * 非图片内容流：逐个复制进 filesDir/shared_inbox（IO 线程），成功即挂成文件引用；
     * 单个失败回吐 Unreadable 提示并继续其余文件。
     */
    private suspend fun importSharedFiles(fileUris: List<String>) {
        if (fileUris.isEmpty()) return
        val appContext = requireService<ApplicationService>().getApplication()
        for (uri in fileUris) {
            val startedAt = System.currentTimeMillis()
            try {
                val file = SharedFileInbox.import(appContext, uri)
                addFile(FileRef(file.path))
                Logger.i(
                    LOG_TAG,
                    "receive share: file imported name=${file.name} ms=${System.currentTimeMillis() - startedAt}",
                )
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                Logger.w(LOG_TAG, "receive share: file import failed uri=$uri reason=${throwable.message}")
                sendEffect(HomeChatEffect.FileAttachFailed(FileAttachReason.Unreadable))
            }
        }
    }

    // ── 会话切换 ────────────────────────────────────────────────────────────

    private fun startNewConversation() {
        Logger.d(LOG_TAG, "start new conversation")
        draftSaveJob?.cancel()
        draftSaveJob = null
        resetPacers()
        conversationBeingLoaded = null
        seenThinkingKeys.clear()
        updateState { HomeChatUiState() }
        viewModelScope.launch {
            val startedAtMs = System.currentTimeMillis()
            try {
                agent.discard()
                conversations.setLastOpenedConversationId("")
                Logger.i(
                    LOG_TAG,
                    "new conversation done elapsedMs=${System.currentTimeMillis() - startedAtMs}",
                )
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
            }
        }
    }

    private fun restoreLastConversationOnStartup() {
        if (startupRestoreAttempted) return
        startupRestoreAttempted = true
        startupRestoreJob = viewModelScope.launch {
            val shouldRestore = runCatching { conversations.loadLastConversationOnStartup() }
                .getOrDefault(false)
            if (!shouldRestore) {
                Logger.d(LOG_TAG, "restore skipped loadLastConversationOff")
                return@launch
            }
            val conversationId = conversations.lastOpenedConversationId()
            if (conversationId.isBlank()) {
                Logger.d(LOG_TAG, "restore skipped lastOpenedConversationBlank")
                return@launch
            }
            loadConversation(conversationId, restoreDraft = true)
        }
    }

    private suspend fun loadConversation(id: String, restoreDraft: Boolean = false) {
        val startedAtMs = System.currentTimeMillis()
        Logger.i(LOG_TAG, "load conversation id=$id started")
        draftSaveJob?.cancel()
        draftSaveJob = null
        resetPacers()
        conversationBeingLoaded = id
        updateState { copy(isLoadingConversation = true) }
        try {
            val record = conversations.getConversation(id)
            if (record == null) {
                conversationBeingLoaded = null
                Logger.w(
                    LOG_TAG,
                    "load conversation id=$id notFound " +
                            "elapsedMs=${System.currentTimeMillis() - startedAtMs}",
                )
                return
            }
            val title = record.summary.title.takeIf { it.isNotBlank() }
            seenThinkingKeys.clear()
            conversationBeingLoaded = id
            agent.load(ConversationId(id))
            if (!restoreDraft) agent.clearDraft()
            updateState {
                copy(
                    turns = emptyList(),
                    input = record.draftText.takeIf { restoreDraft }.orEmpty(),
                    pendingImages = if (restoreDraft) agent.draft.value.images.mapNotNull { it.toHomeImage() } else emptyList(),
                    currentConversationId = id,
                    currentConversationTitle = title,
                ).withClearedTransient()
            }
            applyConversation(agent.conversation.value, animateTail = false)
            Logger.i(
                LOG_TAG,
                "load conversation done id=$id elapsedMs=${System.currentTimeMillis() - startedAtMs}",
            )
        } catch (throwable: Throwable) {
            conversationBeingLoaded = null
            throw throwable
        } finally {
            updateState { copy(isLoadingConversation = false) }
            if (agent.conversation.value.id?.value != id) conversationBeingLoaded = null
        }
    }

    // ── 历史派生操作 ────────────────────────────────────────────────────────
    // TODO(收进 Agent)：契约暂无 fork / delete 命令，组合仍留在业务侧：
    //  仓储按回合截断派生（forkAtTurn）→ load（Agent）→ stream（Agent）。
    //  截断点与回填内容由仓储从持久化条目算，本层只见回合下标与契约类型。

    private suspend fun reGenerateAt(turnId: Long) {
        if (currentState.isGenerating) return
        val currentId = agent.conversation.value.id?.value ?: return
        val result = conversations.forkAtTurn(currentId, turnId.toInt(), ForkKind.Regenerate)
            ?: return
        Logger.i(LOG_TAG, "regenerate fork sourceId=$currentId turnId=$turnId newId=${result.newConversationId}")
        loadConversation(result.newConversationId)
        agent.updateDraft { draft ->
            draft.copy(
                text = result.promptText,
                images = result.images.map { DraftImage.Ready(it) },
                files = result.files,
            )
        }
        if (agent.stream() == TurnStart.Started) {
            updateState { copy(input = "") }
        }
    }

    private suspend fun forkAt(turnId: Long) {
        if (currentState.isGenerating) return
        val currentId = agent.conversation.value.id?.value ?: return
        val result = conversations.forkAtTurn(currentId, turnId.toInt(), ForkKind.Fork)
            ?: return
        Logger.i(LOG_TAG, "fork sourceId=$currentId turnId=$turnId newId=${result.newConversationId}")
        loadConversation(result.newConversationId)
    }

    private suspend fun rewindAt(turnId: Long) {
        if (currentState.isGenerating) return
        val currentId = agent.conversation.value.id?.value ?: return
        val result = conversations.forkAtTurn(currentId, turnId.toInt(), ForkKind.Rewind)
            ?: return
        Logger.i(LOG_TAG, "rewind sourceId=$currentId turnId=$turnId newId=${result.newConversationId}")
        loadConversation(result.newConversationId)
        agent.updateDraft { draft ->
            draft.copy(
                text = result.promptText,
                images = result.images.map { DraftImage.Ready(it) },
                files = result.files,
            )
        }
        updateState {
            copy(
                input = result.promptText,
                pendingImages = result.images.map { it.toHomeImage() },
                pendingFiles = result.files.map { it.toHomeFile() },
                expandedActionTurnId = null,
                expandedActionSource = null,
            )
        }
    }

    internal suspend fun deleteConversationNow(id: String) {
        val startedAtMs = System.currentTimeMillis()
        Logger.i(LOG_TAG, "delete conversation id=$id started")
        conversations.deleteConversation(id)
        if (id != agent.conversation.value.id?.value) {
            Logger.d(LOG_TAG, "delete conversation id=$id notCurrent skipped")
            return
        }
        draftSaveJob?.cancel()
        draftSaveJob = null
        resetPacers()
        agent.discard()
        conversationBeingLoaded = null
        seenThinkingKeys.clear()
        conversations.setLastOpenedConversationId("")
        updateState { HomeChatUiState() }
        Logger.i(
            LOG_TAG,
            "delete conversation done id=$id elapsedMs=${System.currentTimeMillis() - startedAtMs}",
        )
    }

    // ── 展开态 ──────────────────────────────────────────────────────────────

    private fun toggleToolRun(turnId: Long, runStartIndex: Int) {
        val key = "${turnId}_${runStartIndex}"
        updateState {
            copy(
                expandedToolRuns = if (key in expandedToolRuns) {
                    expandedToolRuns - key
                } else {
                    expandedToolRuns + key
                },
            )
        }
    }

    private fun toggleToolResult(turnId: Long, runStartIndex: Int, toolIndex: Int) {
        val key = "${turnId}_${runStartIndex}_${toolIndex}"
        updateState {
            copy(
                expandedToolResults = if (key in expandedToolResults) {
                    expandedToolResults - key
                } else {
                    expandedToolResults + key
                },
            )
        }
    }

    private fun toggleThinking(turnId: Long, blockIndex: Int) {
        val key = "${turnId}_$blockIndex"
        updateState {
            copy(
                expandedThinking = if (key in expandedThinking) {
                    expandedThinking - key
                } else {
                    expandedThinking + key
                },
                // 用户干预：移出自动展开跟踪，后续新块不再自动收起它
                autoExpandedThinking = autoExpandedThinking - key,
            )
        }
    }

    private fun toggleActionRow(turnId: Long, source: ActionSource) {
        updateState {
            if (expandedActionTurnId == turnId && expandedActionSource == source) {
                return@updateState this
            }
            copy(expandedActionTurnId = turnId, expandedActionSource = source)
        }
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private fun resetPacers() {
        textPacer.reset()
        thinkingPacer.reset()
        pacedTextBlockId = null
        pacedThinkingBlockId = null
    }

    override fun onCleared() {
        draftSaveJob?.cancel()
        draftSaveJob = null
        // 在途请求交给其他来源（或按拒绝结算）；本类不再持有来源身份
        approvalApprover.detach()
        agent.removeApprover(approvalApprover)
        super.onCleared()
    }

    companion object {
        private const val LOG_TAG = "niki914_zafiro_HomeChatState"
        private const val DRAFT_SAVE_DEBOUNCE_MS = 350L

        /** 生成中再次发送时，等当前回合取消清理的上限；超时保留草稿让用户重试。 */
        private const val SEND_AFTER_STOP_TIMEOUT_MS = 15_000L

        /** 分享挂载前等待启动恢复 / 在途加载的上限；超时按当前状态继续，不丢分享。 */
        private const val SHARE_LOAD_WAIT_TIMEOUT_MS = 5_000L
    }
}

/**
 * 前台对话框的审批来源：单槽挂起，把在途请求交给构造时传入的回调渲染，
 * 等 [settle]（用户裁决）或 [detach]（ViewModel 销毁）回灌。
 * 同一时刻只支持一个在途请求。
 */
private class ForegroundDialogApprover(
    private val onPendingChanged: (ApprovalRequest?) -> Unit,
) : Approver {
    private var cont: CancellableContinuation<ApprovalDecision>? = null

    override suspend fun decide(request: ApprovalRequest): ApprovalDecision =
        suspendCancellableCoroutine { current ->
            cont = current
            onPendingChanged(request)
            current.invokeOnCancellation {
                if (cont === current) cont = null
                onPendingChanged(null)
            }
        }

    /** UI 裁决入口。 */
    fun settle(decision: ApprovalDecision) {
        val current = cont
        cont = null
        onPendingChanged(null)
        current?.resume(decision)
    }

    /** 注销前上报在途请求：取消挂起，让 agent 按「来源没了」继续结算。 */
    fun detach() {
        val current = cont
        cont = null
        onPendingChanged(null)
        current?.cancel()
    }
}
