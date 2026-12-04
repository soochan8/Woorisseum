package com.woorisseum.core.data.transaction.card.material

import java.io.File
import java.io.IOException

internal actual class CardMaterialFileStore actual constructor(root: String) {
    private val directory = File(root, "card-materials")
    private fun file(id: String): File { requirePhotoId(id); return File(directory, "$id.bin") }
    private fun <T> access(block: () -> T): T = try { block() } catch (_: IOException) { throw MaterialFileException() }
    actual fun write(id: String, bytes: ByteArray) = access {
        if (!directory.isDirectory && !directory.mkdirs()) throw MaterialFileException()
        val target = file(id)
        val temporary = File(directory, "$id.tmp")
        try {
            temporary.outputStream().use { it.write(bytes) }
            if (!temporary.renameTo(target)) throw MaterialFileException()
        } finally { temporary.delete() }
    }
    actual fun read(id: String): ByteArray = access { file(id).readBytes() }
    actual fun exists(id: String): Boolean = file(id).isFile
    actual fun delete(id: String) { val f = file(id); if (f.exists() && !f.delete()) throw MaterialFileException() }
    actual fun ids(): List<String> = access {
        directory.listFiles()?.mapNotNull { f ->
            if (f.extension == "tmp") { f.delete(); null }
            else f.nameWithoutExtension.takeIf { f.extension == "bin" && Regex("[0-9a-f-]{36}").matches(it) }
        }.orEmpty()
    }
}
