package com.raihan.anicata.ui.chatbot

import androidx.compose.animation.core.RepeatMode
import java.util.Locale
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.raihan.anicata.data.model.hoshina.ChatMessage
import com.raihan.anicata.data.model.hoshina.ChatRole
import com.raihan.anicata.data.model.hoshina.RecommendedAnimePreview
import com.raihan.anicata.ui.main.HoshinaIcon

@Composable
internal fun ChatMessageBubble(
    message: ChatMessage,
    onAnimeClick: (Int) -> Unit,
    onRetryClick: () -> Unit
) {
    val isUser = message.role == ChatRole.USER

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (!isUser) {
                Surface(
                    shape = CircleShape,
                    color = if (message.isError) ErrorBg else TealContainer,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (message.isError) ErrorBorder else TealPrimary.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier
                        .padding(top = 2.dp, end = 8.dp)
                        .size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (message.isError) Icons.Rounded.ErrorOutline else HoshinaIcon,
                            contentDescription = null,
                            tint = if (message.isError) ErrorText else TealPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Surface(
                shape = if (isUser) {
                    RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
                } else {
                    RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp)
                },
                color = when {
                    isUser -> TealPrimary
                    message.isError -> ErrorBg
                    else -> TealLight
                },
                border = when {
                    isUser -> null
                    message.isError -> BorderStroke(1.dp, ErrorBorder)
                    else -> BorderStroke(1.dp, TealBorder)
                },
                modifier = Modifier.widthIn(max = 300.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = if (isUser) AnnotatedString(message.text) else formatMarkdownText(message.text),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = when {
                            isUser -> Color.White
                            message.isError -> ErrorText
                            else -> DarkText
                        }
                    )

                    if (message.isError) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRetryClick)
                                .padding(vertical = 2.dp, horizontal = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Try again",
                                tint = ErrorText,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Try again",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ErrorText
                            )
                        }
                    }
                }
            }
        }

        if (!isUser && !message.isError && message.recommendedAnimeIds.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            RecommendedAnimeSection(
                recommendedIds = message.recommendedAnimeIds,
                previews = message.recommendedAnimes,
                onAnimeClick = onAnimeClick,
                modifier = Modifier.padding(start = 38.dp)
            )
        }
    }
}

@Composable
private fun RecommendedAnimeSection(
    recommendedIds: List<Int>,
    previews: List<RecommendedAnimePreview>,
    onAnimeClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val previewById = remember(previews) { previews.associateBy { it.id } }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Related Recommendations:",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF475569),
            modifier = Modifier.padding(bottom = 6.dp)
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                items = recommendedIds.take(15),
                key = { it }
            ) { animeId ->
                val preview = previewById[animeId]
                if (preview != null) {
                    RecommendedAnimeCard(
                        preview = preview,
                        onClick = { onAnimeClick(animeId) }
                    )
                } else {
                    Surface(
                        onClick = { onAnimeClick(animeId) },
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, TealBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = TealPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Open Anime #$animeId",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = TealPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecommendedAnimeCard(
    preview: RecommendedAnimePreview,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, TealBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.width(136.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(152.dp)
                    .background(TealContainer)
            ) {
                AsyncImage(
                    model = preview.imageUrl,
                    contentDescription = preview.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                if (preview.score != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = Color(0xFFFBBF24),
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f", preview.score),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.padding(8.dp)) {
                Text(
                    text = preview.title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DarkText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 15.sp
                )
                val metaParts = listOfNotNull(
                    preview.type?.takeIf { it.isNotBlank() },
                    preview.episodes?.let { "$it ep" }
                )
                if (metaParts.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = metaParts.joinToString(" • "),
                        fontSize = 10.sp,
                        color = Color(0xFF64748B),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun TypingIndicatorBubble() {
    val transition = rememberInfiniteTransition(label = "typing")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typingAlpha"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = CircleShape,
            color = TealContainer,
            border = BorderStroke(1.dp, TealPrimary.copy(alpha = 0.4f)),
            modifier = Modifier
                .padding(end = 8.dp)
                .size(30.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = HoshinaIcon,
                    contentDescription = null,
                    tint = TealPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
            color = TealLight,
            border = BorderStroke(1.dp, TealBorder)
        ) {
            Text(
                text = "Hoshina is searching & typing...",
                fontSize = 13.sp,
                color = TealPrimary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .alpha(alpha)
            )
        }
    }
}
