package com.woorisseum.core.data.transaction.card.material
import com.woorisseum.core.data.security.*
import kotlinx.cinterop.*
import platform.Foundation.*
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual class CardMaterialFileStore actual constructor(root: String, private val box: LocalSecretBox) {
    private val directory = "$root/card-materials"
    private val manager = NSFileManager.defaultManager
    private fun file(id: String): String { requirePhotoId(id); return "$directory/$id.bin" }
    actual fun write(id: String, bytes: ByteArray) {
        if (!manager.createDirectoryAtPath(directory, true, mapOf(NSFileProtectionKey to NSFileProtectionComplete), null)) throw MaterialFileException()
        val sealed = box.seal(bytes, "card-material:$id")
        val data = sealed.usePinned { NSData.create(bytes = it.addressOf(0), length = sealed.size.toULong()) }
        if (!data.writeToFile(file(id), atomically = true)) throw MaterialFileException()
        if (!manager.setAttributes(mapOf(NSFileProtectionKey to NSFileProtectionComplete), file(id), null)) throw MaterialFileException()
    }
    actual fun read(id: String): ByteArray {
        val data = NSData.create(contentsOfFile = file(id)) ?: throw MaterialFileException()
        if (data.length > 20uL * 1024uL * 1024uL + 128uL) throw MaterialFileException()
        val bytes = ByteArray(data.length.toInt()).also { bytes ->
            if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        }
        return if (isLocalCiphertext(bytes)) box.open(bytes, "card-material:$id")
        else if (isLegacyPhoto(bytes)) bytes.also { write(id, it) }
        else throw MaterialFileException()
    }
    actual fun exists(id: String): Boolean = manager.fileExistsAtPath(file(id))
    actual fun delete(id: String) {
        val path = file(id)
        if (manager.fileExistsAtPath(path) && !manager.removeItemAtPath(path, null)) throw MaterialFileException()
    }
    actual fun ids(): List<String> = manager.contentsOfDirectoryAtPath(directory, null)?.mapNotNull {
        val name = it as? String ?: return@mapNotNull null
        name.removeSuffix(".bin").takeIf { name.endsWith(".bin") && Regex("[0-9a-f-]{36}").matches(it) }
    }.orEmpty()
}
