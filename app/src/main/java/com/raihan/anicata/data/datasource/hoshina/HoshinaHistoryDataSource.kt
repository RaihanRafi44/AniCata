package com.raihan.anicata.data.datasource.hoshina

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.raihan.anicata.data.model.hoshina.ChatMessage
import com.raihan.anicata.data.model.hoshina.ChatRole
import com.raihan.anicata.data.model.hoshina.HoshinaSession
import com.raihan.anicata.data.model.hoshina.formatPreviewText
import com.raihan.anicata.data.model.hoshina.formatSessionTitle
import com.raihan.anicata.data.source.firebase.HoshinaFirestoreMessage
import com.raihan.anicata.data.source.firebase.HoshinaFirestoreSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

interface HoshinaHistoryDataSource {
    suspend fun getSessions(userId: String, limit: Int = MAX_SESSIONS_LIMIT): List<HoshinaSession>

    suspend fun getMessages(userId: String, sessionId: String): List<ChatMessage>

    suspend fun createSession(userId: String, firstMessage: String): String

    suspend fun saveMessage(
        userId: String,
        sessionId: String,
        role: String,
        text: String,
        recommendedAnimeIds: List<Int> = emptyList()
    ): ChatMessage

    suspend fun enforceMaxSessionsLimit(
        userId: String,
        maxSessions: Int = MAX_SESSIONS_LIMIT
    )

    suspend fun deleteSession(userId: String, sessionId: String): Boolean

    companion object {
        const val MAX_SESSIONS_LIMIT = 25
    }
}

class HoshinaFirestoreHistoryDataSource(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore
) : HoshinaHistoryDataSource {

    private data class StoredMemorySession(
        val title: String,
        var lastMessage: String,
        var lastRole: String,
        val createdAtMillis: Long,
        val createdAtIso: String,
        var updatedAtMillis: Long,
        var updatedAtIso: String,
        val messages: MutableList<ChatMessage> = mutableListOf()
    )

    // Fallback memori lokal ketika user belum login (guest) sehingga aturan auth Firestore tidak terbentur.
    private val memoryLock = Any()
    private val memorySessions = ConcurrentHashMap<String, MutableMap<String, StoredMemorySession>>()

    override suspend fun getSessions(userId: String, limit: Int): List<HoshinaSession> {
        val cleanUserId = normalizeUserId(userId)
        val safeLimit = limit.coerceIn(1, HoshinaHistoryDataSource.MAX_SESSIONS_LIMIT)

        if (!shouldUseFirestore(cleanUserId)) {
            synchronized(memoryLock) {
                return memorySessions[cleanUserId].orEmpty().entries
                    .sortedByDescending { it.value.updatedAtMillis }
                    .take(safeLimit)
                    .map { (sid, session) ->
                        HoshinaSession(
                            sessionId = sid,
                            title = session.title,
                            lastMessage = session.lastMessage,
                            lastRole = session.lastRole,
                            createdAt = session.createdAtIso,
                            updatedAt = session.updatedAtIso
                        )
                    }
            }
        }

        val snapshot = sessionsCollection(cleanUserId)
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .limit(safeLimit.toLong())
            .get()
            .await()

        return snapshot.documents.mapNotNull { doc ->
            val dto = doc.toObject(HoshinaFirestoreSession::class.java) ?: return@mapNotNull null
            val sid = dto.id.ifBlank { doc.id }
            HoshinaSession(
                sessionId = sid,
                title = dto.title.ifBlank { "Obrolan Baru" },
                lastMessage = dto.lastMessage,
                lastRole = dto.lastRole.ifBlank { "user" },
                createdAt = dto.createdAt?.toDate()?.toInstant()?.toString(),
                updatedAt = dto.updatedAt?.toDate()?.toInstant()?.toString()
            )
        }
    }

    override suspend fun getMessages(userId: String, sessionId: String): List<ChatMessage> {
        val cleanUserId = normalizeUserId(userId)
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return emptyList()

        if (!shouldUseFirestore(cleanUserId)) {
            synchronized(memoryLock) {
                return memorySessions[cleanUserId]?.get(cleanSessionId)?.messages?.toList().orEmpty()
            }
        }

        val snapshot = messagesCollection(cleanUserId, cleanSessionId)
            .orderBy("timestamp", Query.Direction.ASCENDING)
            .get()
            .await()

        return snapshot.documents.mapIndexedNotNull { index, doc ->
            val dto = doc.toObject(HoshinaFirestoreMessage::class.java) ?: return@mapIndexedNotNull null
            val mappedRole = when (dto.role.lowercase()) {
                "user" -> ChatRole.USER
                "model" -> ChatRole.MODEL
                else -> return@mapIndexedNotNull null
            }
            ChatMessage(
                id = dto.id.ifBlank { doc.id.ifBlank { "msg_$index" } },
                role = mappedRole,
                text = dto.text,
                timestamp = dto.timestamp?.toDate()?.toInstant()?.toString(),
                recommendedAnimeIds = dto.recommendedAnimeIds
            )
        }
    }

    override suspend fun createSession(userId: String, firstMessage: String): String {
        val cleanUserId = normalizeUserId(userId)
        val title = formatSessionTitle(firstMessage)
        val preview = formatPreviewText(firstMessage)

        if (!shouldUseFirestore(cleanUserId)) {
            val newId = "session_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            val nowMillis = System.currentTimeMillis()
            val nowIso = Instant.ofEpochMilli(nowMillis).toString()
            synchronized(memoryLock) {
                val userSessions = memorySessions.getOrPut(cleanUserId) { mutableMapOf() }
                userSessions[newId] = StoredMemorySession(
                    title = title,
                    lastMessage = preview,
                    lastRole = "user",
                    createdAtMillis = nowMillis,
                    createdAtIso = nowIso,
                    updatedAtMillis = nowMillis,
                    updatedAtIso = nowIso
                )
            }
            return newId
        }

        val newSessionRef = sessionsCollection(cleanUserId).document()
        val payload = hashMapOf<String, Any>(
            "title" to title,
            "lastMessage" to preview,
            "lastRole" to "user",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        newSessionRef.set(payload).await()
        return newSessionRef.id
    }

    override suspend fun saveMessage(
        userId: String,
        sessionId: String,
        role: String,
        text: String,
        recommendedAnimeIds: List<Int>
    ): ChatMessage {
        val cleanUserId = normalizeUserId(userId)
        val cleanSessionId = sessionId.trim()
        val normalizedRole = if (role.equals("model", ignoreCase = true)) "model" else "user"
        val preview = formatPreviewText(text)
        val nowMillis = System.currentTimeMillis()
        val nowIso = Instant.ofEpochMilli(nowMillis).toString()

        if (!shouldUseFirestore(cleanUserId)) {
            val msgId = "${normalizedRole}_${UUID.randomUUID()}"
            val message = ChatMessage(
                id = msgId,
                role = if (normalizedRole == "model") ChatRole.MODEL else ChatRole.USER,
                text = text,
                timestamp = nowIso,
                recommendedAnimeIds = recommendedAnimeIds
            )
            synchronized(memoryLock) {
                val userSessions = memorySessions.getOrPut(cleanUserId) { mutableMapOf() }
                val session = userSessions.getOrPut(cleanSessionId) {
                    StoredMemorySession(
                        title = formatSessionTitle(text),
                        lastMessage = preview,
                        lastRole = normalizedRole,
                        createdAtMillis = nowMillis,
                        createdAtIso = nowIso,
                        updatedAtMillis = nowMillis,
                        updatedAtIso = nowIso
                    )
                }
                if (normalizedRole == "model") {
                    session.lastMessage = preview
                    session.lastRole = normalizedRole
                }
                session.updatedAtMillis = nowMillis
                session.updatedAtIso = nowIso
                session.messages.add(message)
            }
            return message
        }

        val sessionRef = sessionsCollection(cleanUserId).document(cleanSessionId)
        val messageRef = sessionRef.collection(COLLECTION_MESSAGES).document()

        val messagePayload = hashMapOf<String, Any>(
            "role" to normalizedRole,
            "text" to text,
            "timestamp" to FieldValue.serverTimestamp()
        )
        if (recommendedAnimeIds.isNotEmpty()) {
            messagePayload["recommendedAnimeIds"] = recommendedAnimeIds
        }

        val sessionUpdatePayload = if (normalizedRole == "model") {
            hashMapOf<String, Any>(
                "lastMessage" to preview,
                "lastRole" to normalizedRole,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        } else {
            hashMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
        }

        val batch = firestore.batch()
        batch.set(messageRef, messagePayload)
        batch.update(sessionRef, sessionUpdatePayload)
        batch.commit().await()

        return ChatMessage(
            id = messageRef.id,
            role = if (normalizedRole == "model") ChatRole.MODEL else ChatRole.USER,
            text = text,
            timestamp = nowIso,
            recommendedAnimeIds = recommendedAnimeIds
        )
    }

    override suspend fun enforceMaxSessionsLimit(userId: String, maxSessions: Int) {
        withContext(Dispatchers.IO) {
            val cleanUserId = normalizeUserId(userId)
            val safeMax = maxSessions.coerceAtLeast(1)

            if (!shouldUseFirestore(cleanUserId)) {
                synchronized(memoryLock) {
                    val userSessions = memorySessions[cleanUserId] ?: return@withContext
                    val excess = userSessions.size - safeMax
                    if (excess <= 0) return@withContext
                    userSessions.entries
                        .sortedBy { it.value.updatedAtMillis }
                        .take(excess)
                        .map { it.key }
                        .forEach { userSessions.remove(it) }
                }
                return@withContext
            }

            val snapshot = sessionsCollection(cleanUserId)
                .orderBy("updatedAt", Query.Direction.ASCENDING)
                .get()
                .await()

            val excess = snapshot.documents.size - safeMax
            if (excess <= 0) return@withContext

            snapshot.documents.take(excess).forEach { oldSessionDoc ->
                deleteSessionWithMessages(oldSessionDoc.reference)
            }
        }
    }

    override suspend fun deleteSession(userId: String, sessionId: String): Boolean {
        val cleanUserId = normalizeUserId(userId)
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return false

        if (!shouldUseFirestore(cleanUserId)) {
            synchronized(memoryLock) {
                return memorySessions[cleanUserId]?.remove(cleanSessionId) != null
            }
        }

        val sessionRef = sessionsCollection(cleanUserId).document(cleanSessionId)
        deleteSessionWithMessages(sessionRef)
        return true
    }

    private suspend fun deleteSessionWithMessages(sessionRef: DocumentReference) {
        val messageSnapshot = sessionRef.collection(COLLECTION_MESSAGES).get().await()
        val messageDocs = messageSnapshot.documents

        // Firestore WriteBatch memiliki batas maksimal 500 operasi per batch.
        if (messageDocs.size < FIRESTORE_BATCH_LIMIT) {
            val batch = firestore.batch()
            messageDocs.forEach { batch.delete(it.reference) }
            batch.delete(sessionRef)
            batch.commit().await()
            return
        }

        messageDocs.chunked(FIRESTORE_BATCH_LIMIT - 1).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { batch.delete(it.reference) }
            batch.commit().await()
        }
        val finalBatch = firestore.batch()
        finalBatch.delete(sessionRef)
        finalBatch.commit().await()
    }

    private fun shouldUseFirestore(userId: String): Boolean {
        val authUid = auth.currentUser?.uid
        return !authUid.isNullOrBlank() && authUid == userId
    }

    private fun normalizeUserId(userId: String): String {
        return userId.trim().ifEmpty { "guest" }
    }

    private fun sessionsCollection(userId: String): CollectionReference {
        return firestore.collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_HOSHINA_SESSIONS)
    }

    private fun messagesCollection(userId: String, sessionId: String): CollectionReference {
        return sessionsCollection(userId)
            .document(sessionId)
            .collection(COLLECTION_MESSAGES)
    }

    companion object {
        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_HOSHINA_SESSIONS = "hoshina_sessions"
        private const val COLLECTION_MESSAGES = "messages"
        private const val FIRESTORE_BATCH_LIMIT = 450
    }
}
