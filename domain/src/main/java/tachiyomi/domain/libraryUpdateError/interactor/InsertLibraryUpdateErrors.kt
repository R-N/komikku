package tachiyomi.domain.libraryUpdateError.interactor

import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors.Result
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateError.repository.LibraryUpdateErrorRepository
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.libraryUpdateErrorMessage.repository.LibraryUpdateErrorMessageRepository

class InsertLibraryUpdateErrors(
    private val libraryUpdateErrorRepository: LibraryUpdateErrorRepository,
    private val libraryUpdateErrorMessageRepository: LibraryUpdateErrorMessageRepository,
) {
    /** Records (or replaces) the failed update [message] of an entry. */
    suspend fun upsert(mangaId: Long, message: String) = withNonCancellableContext {
        try {
            val messageId = libraryUpdateErrorMessageRepository.insert(LibraryUpdateErrorMessage(-1L, message))
            libraryUpdateErrorRepository.upsert(LibraryUpdateError(id = -1L, mangaId = mangaId, messageId = messageId))
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }
    }

    suspend fun upsert(libraryUpdateError: LibraryUpdateError) = withNonCancellableContext {
        try {
            libraryUpdateErrorRepository.upsert(libraryUpdateError)
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }
    }

    suspend fun insert(libraryUpdateError: LibraryUpdateError) = withNonCancellableContext {
        try {
            libraryUpdateErrorRepository.insert(libraryUpdateError)
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }
    }

    suspend fun insertAll(libraryUpdateErrors: List<LibraryUpdateError>) = withNonCancellableContext {
        try {
            libraryUpdateErrorRepository.insertAll(libraryUpdateErrors)
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }
    }
}
