package com.woorisseum.core.data.transaction.card.material

/** 앱 전용 영속 공간의 원본 파일 I/O. 파일명은 저장소가 발급한 UUID만 허용한다. */
internal expect class CardMaterialFileStore(root: String, box: com.woorisseum.core.data.security.LocalSecretBox) {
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

/** 암호문 헤더가 훼손된 파일을 구버전 평문으로 오인해 덮어쓰지 않는다. */
internal fun isLegacyPhoto(bytes: ByteArray): Boolean =
    (bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte()) ||
    (bytes.size >= 8 && bytes.copyOfRange(0,8).contentEquals(byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,13,10,26,10))) ||
    (bytes.size >= 12 && bytes.copyOfRange(4,8).decodeToString() == "ftyp" &&
        bytes.copyOfRange(8,12).decodeToString() in setOf("heic","heix","hevc","hevx","mif1","msf1"))
