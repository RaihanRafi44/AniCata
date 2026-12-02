package com.raihan.anicata.ui.chatbot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raihan.anicata.ui.main.HoshinaIcon
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatbotScreen(
    modifier: Modifier = Modifier,
    onNavigateBack: (() -> Unit)? = null,
    onAnimeClick: (Int) -> Unit = {},
    viewModel: ChatbotViewModel = koinViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    var showHistorySheet by remember { mutableStateOf(false) }

    ChatbotContent(
        uiState = uiState,
        modifier = modifier,
        onNavigateBack = onNavigateBack,
        onAnimeClick = onAnimeClick,
        onInputChanged = viewModel::onInputTextChanged,
        onSendMessage = { viewModel.sendMessage() },
        onQuickPromptClick = { prompt -> viewModel.sendMessage(customPrompt = prompt) },
        onRetryClick = viewModel::retryLastFailedPrompt,
        onNewChatClick = viewModel::startNewChat,
        onOpenHistoryClick = {
            viewModel.loadSessions()
            showHistorySheet = true
        },
        onRefreshStatusClick = viewModel::refreshStatusAndSessions
    )

    if (showHistorySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            sheetState = sheetState,
            containerColor = Color.White
        ) {
            SessionHistorySheetContent(
                sessions = uiState.sessions,
                currentSessionId = uiState.currentSessionId,
                isLoading = uiState.isLoadingSessions,
                onSelectSession = { sessionId ->
                    viewModel.selectSession(sessionId)
                    showHistorySheet = false
                },
                onDeleteSession = viewModel::deleteSession,
                onStartNewChat = {
                    viewModel.startNewChat()
                    showHistorySheet = false
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatbotContent(
    uiState: ChatbotUiState,
    modifier: Modifier = Modifier,
    onNavigateBack: (() -> Unit)? = null,
    onAnimeClick: (Int) -> Unit = {},
    onInputChanged: (String) -> Unit = {},
    onSendMessage: () -> Unit = {},
    onQuickPromptClick: (String) -> Unit = {},
    onRetryClick: () -> Unit = {},
    onNewChatClick: () -> Unit = {},
    onOpenHistoryClick: () -> Unit = {},
    onRefreshStatusClick: () -> Unit = {}
) {
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size, uiState.isSending) {
        val targetIndex = if (uiState.isSending) {
            uiState.messages.size
        } else {
            uiState.messages.lastIndex
        }
        if (targetIndex >= 0) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.White)
            .navigationBarsPadding()
            .imePadding()
    ) {
        Surface(
            color = TealContainer,
            shadowElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White,
                            border = BorderStroke(1.5.dp, TealPrimary),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = HoshinaIcon,
                                    contentDescription = "Hoshina",
                                    tint = TealPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Column {
                            Text(
                                text = "Hoshina AI",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = DarkText
                            )
                            StatusIndicatorRow(
                                isOnline = uiState.isBackendOnline,
                                onRefreshClick = onRefreshStatusClick
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { onNavigateBack?.invoke() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = DarkText,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenHistoryClick) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = "Riwayat Percakapan",
                            tint = DarkText
                        )
                    }
                    IconButton(onClick = onNewChatClick) {
                        Icon(
                            imageVector = Icons.Rounded.AddComment,
                            contentDescription = "Percakapan Baru",
                            tint = TealPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        }

        AnimatedVisibility(visible = uiState.isBackendOnline == false) {
            Surface(
                color = Color(0xFFFFF8E1),
                border = BorderStroke(1.dp, Color(0xFFFFE082)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "API key Gemini belum dikonfigurasi. Isi GEMINI_API_KEY di secrets.properties.",
                        fontSize = 12.sp,
                        color = Color(0xFF795548),
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onRefreshStatusClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "Cek Lagi",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TealPrimary
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when {
                uiState.isLoadingMessages -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = TealPrimary)
                        Text(
                            text = "Memuat percakapan...",
                            fontSize = 13.sp,
                            color = Color.Gray
                        )
                    }
                }

                uiState.messages.isEmpty() -> {
                    WelcomeHoshinaView(
                        onQuickPromptClick = onQuickPromptClick,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(
                            items = uiState.messages,
                            key = { it.id }
                        ) { message ->
                            ChatMessageBubble(
                                message = message,
                                onAnimeClick = onAnimeClick,
                                onRetryClick = onRetryClick
                            )
                        }

                        if (uiState.isSending) {
                            item(key = "typing_indicator") {
                                TypingIndicatorBubble()
                            }
                        }
                    }
                }
            }
        }

        Surface(
            color = Color(0xFFF7FAF9),
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, Color(0xFFE0E0E0)),
            modifier = Modifier
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    //.navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = uiState.inputText,
                    onValueChange = onInputChanged,
                    enabled = !uiState.isSending,
                    maxLines = 4,
                    placeholder = {
                        Text(
                            text = "Ask Hoshina about anime or manga...",
                            fontSize = 13.sp,
                            color = Color.Gray
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (uiState.inputText.isNotBlank() && !uiState.isSending) {
                                onSendMessage()
                            }
                        }
                    ),
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TealPrimary,
                        unfocusedBorderColor = Color(0xFFD0D0D0),
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                        disabledContainerColor = Color(0xFFF3F4F6),
                        disabledBorderColor = Color(0xFFE5E7EB),
                        focusedTextColor = DarkText,
                        unfocusedTextColor = DarkText
                    ),
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(8.dp))

                val canSend = uiState.inputText.isNotBlank() && !uiState.isSending
                IconButton(
                    onClick = onSendMessage,
                    enabled = canSend,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) TealPrimary else TealPrimary.copy(alpha = 0.35f)
                        )
                ) {
                    if (uiState.isSending) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusIndicatorRow(
    isOnline: Boolean?,
    onRefreshClick: () -> Unit
) {
    val dotColor = when (isOnline) {
        true -> Color(0xFF16A34A)
        false -> Color(0xFFDC2626)
        null -> Color(0xFFF59E0B)
    }
    val statusText = when (isOnline) {
        true -> "Online"
        false -> "Offline"
        null -> "Connecting..."
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.clickable(onClick = onRefreshClick)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = statusText,
            fontSize = 11.sp,
            color = Color(0xFF475569),
            fontWeight = FontWeight.Medium
        )
    }
}
