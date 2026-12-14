package com.woorisseum.core.data.transaction.card.material
import com.woorisseum.core.data.security.*
import java.io.File
import java.io.IOException

internal actual class CardMaterialFileStore actual constructor(root: String, private val box: LocalSecretBox) {
    private val directory = File(root, "card-materials")
    private fun file(id: String): File { requirePhotoId(id); return File(directory, "$id.bin") }
    private fun <T> access(block: () -> T): T = try { block() } catch (_: IOException) { throw MaterialFileException() }
    actual fun write(id: String, bytes: ByteArray) = access {
        if (!directory.isDirectory && !directory.mkdirs()) throw MaterialFileException()
        val target = file(id)
        val temporary = File(directory, "$id.tmp")
        try {
            java.io.FileOutputStream(temporary).use { it.write(box.seal(bytes, "card-material:$id")); it.fd.sync() }
            if (!temporary.renameTo(target)) throw MaterialFileException()
        } finally { temporary.delete() }
    }
    actual fun read(id: String): ByteArray = access {
        if (file(id).length() > 20L * 1024L * 1024L + 128L) throw MaterialFileException()
        val bytes = file(id).readBytes()
        if (isLocalCiphertext(bytes)) box.open(bytes, "card-material:$id")
        else if (isLegacyPhoto(bytes)) bytes.also { write(id, it) }
        else throw MaterialFileException() // 원자적 교체 성공 후에만 원본 평문 반환
    }
    actual fun exists(id: String): Boolean = file(id).isFile
    actual fun delete(id: String) { val f = file(id); if (f.exists() && !f.delete()) throw MaterialFileException() }
    actual fun ids(): List<String> = access {
        directory.listFiles()?.mapNotNull { f ->
            if (f.extension == "tmp") { f.delete(); null }
            else f.nameWithoutExtension.takeIf { f.extension == "bin" && Regex("[0-9a-f-]{36}").matches(it) }
        }.orEmpty()
    }
}
