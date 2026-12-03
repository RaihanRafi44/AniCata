package com.raihan.anicata.data.source.firebase

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.ServerTimestamp

data class HoshinaFirestoreSession(
    @DocumentId val id: String = "",
    val title: String = "Obrolan Baru",
    val lastMessage: String = "",
    val lastRole: String = "user",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class HoshinaFirestoreMessage(
    @DocumentId val id: String = "",
    val role: String = "user",
    val text: String = "",
    @ServerTimestamp val timestamp: Timestamp? = null,
    val recommendedAnimeIds: List<Int> = emptyList()
)
