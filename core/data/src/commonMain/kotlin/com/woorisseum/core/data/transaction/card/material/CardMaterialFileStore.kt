package com.woorisseum.core.data.transaction.card.material

/** 앱 전용 영속 공간의 원본 파일 I/O. 파일명은 저장소가 발급한 UUID만 허용한다. */
internal expect class CardMaterialFileStore(root: String) {
    fun write(id: String, bytes: ByteArray)
    fun read(id: String): ByteArray
    fun exists(id: String): Boolean
    fun delete(id: String)
    fun ids(): List<String>
}
internal class MaterialFileException : Exception()
internal fun requirePhotoId(id: String) {
    require(Regex("[0-9a-f-]{36}").matches(id))
}
