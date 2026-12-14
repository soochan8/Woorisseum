package com.woorisseum.core.data.transaction.card.material
import com.woorisseum.core.data.security.*
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import com.woorisseum.core.data.local.*
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.card.material.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/** 파일 준비 후 메타데이터를 확정한다. 실패 시 이전 자료와 참조 파일을 보존한다. */
internal class LocalCardMaterialRepository(private val database: WoorisseumDatabase,
    private val files: CardMaterialFileStore, private val cipher: LocalFieldCipher) : CardMaterialRepository {
    private val dao = database.cardMaterialDao()
    // 이 저장소의 파일·임시 참조만 직렬화한다. 다른 DB 작업의 전역 잠금이 아니다.
    private val mutex = Mutex()
    private data class StagedPhoto(val sessionId: String, val cardId: String, val photo: CardMaterialPhoto)
    private val staged = mutableMapOf<String, StagedPhoto>()
    private suspend fun materialId(cardId: String): String {
        val origin = database.cardSharingDao().materialOrigin(cardId)
        return if (origin != null && database.cardDao().findById(origin) != null) origin else cardId
    }
    private var initialized = false
    private suspend fun initialize() {
        if (initialized) return
        val referenced = dao.referencedPhotoIds().toSet()
        files.ids().forEach { if (it in referenced) files.read(it) else deleteBestEffort(it) }
        initialized = true
    }
    override suspend fun load(cardId: String): AppResult<CardMaterialDraft> = access {
        initialize()
        database.withReadTransaction {
            if (database.cardDao().findById(cardId) == null) return@withReadTransaction AppResult.Failure(AppError.NotFound)
            val origin = materialId(cardId)
            val row = dao.find(origin)
            AppResult.Success(CardMaterialDraft(cardId, cipher.open(row?.link,"material:$origin:link").orEmpty(), dao.photos(origin).map { it.copy(name=requireNotNull(cipher.open(it.name,"photo:${it.id}:name"))).toDomain() }, row?.revision ?: 0, cipher.open(row?.termsJson,"material:$origin:terms")?.let(::decodeCardTerms)))
        }
    }
    override suspend fun stagePhoto(cardId: String, sessionId: String, input: CardPhotoInput): AppResult<CardMaterialPhoto> = access {
        initialize()
        if (input.bytes.isEmpty() || input.bytes.size.toLong() > CardMaterialLimits.PHOTO_BYTES ||
            input.mimeType !in setOf("image/jpeg", "image/png", "image/heic", "image/heif")) return@access AppResult.Failure(AppError.InvalidInput)
        if (database.cardDao().findById(cardId) == null) return@access AppResult.Failure(AppError.NotFound)
        val photo = CardMaterialPhoto(Uuid.random().toString(), input.name, input.mimeType, input.bytes.size.toLong())
        files.write(photo.id, input.bytes)
        staged[photo.id] = StagedPhoto(sessionId, materialId(cardId), photo)
        AppResult.Success(photo)
    }
    override suspend fun readPhoto(photoId: String): AppResult<ByteArray> = access {
        initialize()
        if (photoId !in staged && dao.photo(photoId) == null) return@access AppResult.Failure(AppError.NotFound)
        AppResult.Success(files.read(photoId))
    }
    override suspend fun save(draft: CardMaterialDraft, sessionId: String): AppResult<CardMaterialDraft> = access {
        initialize()
        val origin = materialId(draft.cardId)
        val link = draft.link.trim()
        if (!isValidCardMaterialLink(link) || draft.terms?.isValidForSave() == false || draft.revision < 0 || draft.revision == Long.MAX_VALUE ||
            draft.photos.size > CardMaterialLimits.PHOTO_COUNT || draft.photos.distinctBy { it.id }.size != draft.photos.size ||
            draft.photos.any { it.byteCount <= 0 || it.byteCount > CardMaterialLimits.PHOTO_BYTES } ||
            draft.photos.sumOf { it.byteCount } > CardMaterialLimits.TOTAL_BYTES) return@access AppResult.Failure(AppError.InvalidInput)
        val oldPhotos = dao.photos(origin)
        val allowed = oldPhotos.associate { it.id to it.copy(name=requireNotNull(cipher.open(it.name,"photo:${it.id}:name"))).toDomain() } + staged.values.filter {
            it.sessionId == sessionId && it.cardId == origin
        }.associate { it.photo.id to it.photo }
        if (draft.photos.any { allowed[it.id] != it || !files.exists(it.id) }) return@access AppResult.Failure(AppError.Storage)
        val result = database.withWriteTransaction {
            if (database.cardDao().findById(draft.cardId) == null) return@withWriteTransaction AppResult.Failure(AppError.NotFound)
            val original = dao.find(origin)
            if (original == null && link.isEmpty() && draft.photos.isEmpty() && draft.terms?.conditions.isNullOrEmpty()) return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
            if ((original?.revision ?: 0) != draft.revision) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
            if (original == null) dao.insert(CardMaterialEntity(origin, requireNotNull(cipher.seal(link,"material:$origin:link")), 1, cipher.seal(draft.terms?.let(::encodeCardTerms),"material:$origin:terms")))
            else if (dao.update(origin, requireNotNull(cipher.seal(link,"material:$origin:link")), cipher.seal(draft.terms?.let(::encodeCardTerms),"material:$origin:terms"), draft.revision) != 1) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
            dao.deletePhotos(origin)
            dao.insertPhotos(draft.photos.mapIndexed { index, photo ->
                CardMaterialPhotoEntity(photo.id, origin, requireNotNull(cipher.seal(photo.name,"photo:${photo.id}:name")), photo.mimeType, photo.byteCount, index)
            })
            AppResult.Success(draft.copy(link = link, revision = draft.revision + 1))
        }
        if (result is AppResult.Success) {
            val kept = draft.photos.map { it.id }.toSet()
            oldPhotos.filter { it.id !in kept }.forEach { deleteBestEffort(it.id) }
            kept.forEach { staged.remove(it) }
        }
        result
    }
    override suspend fun discardSession(sessionId: String) { access {
        val ids = staged.filterValues { it.sessionId == sessionId }.keys.toList()
        ids.forEach { staged.remove(it); deleteBestEffort(it) }
        AppResult.Success(Unit)
    } }
    /** 카드 행 삭제의 cascade 이후 실행한다. 파일 정리 실패는 다음 초기화 때 재시도한다. */
    internal suspend fun cleanupDeletedCard(cardId: String) { access {
        initialize()
        staged.filterValues { it.cardId == cardId }.keys.toList().forEach { staged.remove(it) }
        val keep = dao.referencedPhotoIds().toSet() + staged.keys
        files.ids().filter { it !in keep }.forEach(::deleteBestEffort)
        AppResult.Success(Unit)
    } }
    private fun deleteBestEffort(id: String) { try { files.delete(id) } catch (_: MaterialFileException) { /* 다음 시작에서 미참조 파일 재정리 */ } }
    private suspend fun <T> access(block: suspend () -> AppResult<T>): AppResult<T> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { block() }
            catch (_: LocalCryptoException) { AppResult.Failure(AppError.Storage) }
            catch (_: SQLiteException) { AppResult.Failure(AppError.Storage) }
            catch (_: MaterialFileException) { AppResult.Failure(AppError.Storage) }
            catch (_: kotlinx.serialization.SerializationException) { AppResult.Failure(AppError.Storage) }
        }
    }
}
private fun CardMaterialPhotoEntity.toDomain() = CardMaterialPhoto(id, name, mimeType, byteCount)
