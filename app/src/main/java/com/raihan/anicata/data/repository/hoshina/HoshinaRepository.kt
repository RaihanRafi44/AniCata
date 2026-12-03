package com.raihan.anicata.data.repository.hoshina

import com.raihan.anicata.data.datasource.hoshina.HoshinaDataSource
import com.raihan.anicata.data.datasource.hoshina.HoshinaHistoryDataSource
import com.raihan.anicata.data.datasource.hoshina.HoshinaSessionException
import com.raihan.anicata.data.model.hoshina.ChatMessage
import com.raihan.anicata.data.model.hoshina.HoshinaChatReply
import com.raihan.anicata.data.model.hoshina.HoshinaSession
import com.raihan.anicata.utils.ResultWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import retrofit2.HttpException
import java.io.IOException

interface HoshinaRepository {
    fun checkHealth(): Flow<ResultWrapper<Boolean>>
    fun sendMessage(
        userId: String,
        sessionId: String?,
        message: String
    ): Flow<ResultWrapper<HoshinaChatReply>>

    fun getSessions(
        userId: String,
        limit: Int = HoshinaHistoryDataSource.MAX_SESSIONS_LIMIT
    ): Flow<ResultWrapper<List<HoshinaSession>>>

    fun getSessionMessages(
        userId: String,
        sessionId: String
    ): Flow<ResultWrapper<List<ChatMessage>>>

    fun deleteSession(userId: String, sessionId: String): Flow<ResultWrapper<Boolean>>
}

class HoshinaRepositoryImpl(
    private val dataSource: HoshinaDataSource
) : HoshinaRepository {

    override fun checkHealth(): Flow<ResultWrapper<Boolean>> {
        return safeFlow {
            dataSource.checkHealth()
        }
    }

    override fun sendMessage(
        userId: String,
        sessionId: String?,
        message: String
    ): Flow<ResultWrapper<HoshinaChatReply>> {
        return flow<ResultWrapper<HoshinaChatReply>> {
            val reply = dataSource.sendMessage(
                userId = userId,
                sessionId = sessionId,
                message = message
            )
            emit(ResultWrapper.Success(reply))
        }.onStart {
            emit(ResultWrapper.Loading())
        }.catch { throwable ->
            if (throwable is HoshinaSessionException) {
                emit(
                    ResultWrapper.Error(
                        exception = Exception(extractReadableError(throwable.cause)),
                        data = HoshinaChatReply(
                            reply = "",
                            recommendedAnimeIds = emptyList(),
                            sessionId = throwable.sessionId
                        )
                    )
                )
            } else {
                emit(ResultWrapper.Error(exception = Exception(extractReadableError(throwable))))
            }
        }.flowOn(Dispatchers.IO)
    }

    override fun getSessions(userId: String, limit: Int): Flow<ResultWrapper<List<HoshinaSession>>> {
        return safeFlow {
            dataSource.getSessions(userId = userId, limit = limit)
        }
    }

    override fun getSessionMessages(
        userId: String,
        sessionId: String
    ): Flow<ResultWrapper<List<ChatMessage>>> {
        return safeFlow {
            dataSource.getSessionMessages(userId = userId, sessionId = sessionId)
        }
    }

    override fun deleteSession(userId: String, sessionId: String): Flow<ResultWrapper<Boolean>> {
        return safeFlow {
            dataSource.deleteSession(userId = userId, sessionId = sessionId)
        }
    }

    private fun <T> safeFlow(block: suspend () -> T): Flow<ResultWrapper<T>> {
        return flow<ResultWrapper<T>> {
            val result = block()
            if (result is Collection<*> && result.isEmpty()) {
                emit(ResultWrapper.Empty(result))
            } else {
                emit(ResultWrapper.Success(result))
            }
        }.onStart {
            emit(ResultWrapper.Loading())
        }.catch { throwable ->
            emit(ResultWrapper.Error(exception = Exception(extractReadableError(throwable))))
        }.flowOn(Dispatchers.IO)
    }

    private fun extractReadableError(throwable: Throwable): String {
        if (throwable is HttpException) {
            return "Gemini API error (${throwable.code()})"
        }
        if (throwable is IOException) {
            return "Unable to connect to Hoshina. Please check your internet connection."
        }
        return throwable.message ?: "An error occurred while contacting Hoshina."
    }
}
