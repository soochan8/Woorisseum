package com.woorisseum.core.data.security

import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** 스키마·식별자·revision을 유지하며 기존 민감값을 한 트랜잭션으로 암호화한다. */
internal class LocalPrivacyMigration(private val cipher: LocalFieldCipher,
    private val files: com.woorisseum.core.data.transaction.card.material.CardMaterialFileStore) : RoomDatabase.Callback() {
    override suspend fun onOpen(connection: SQLiteConnection) {
        try { files.ids().forEach { files.read(it) } }
        catch (_: com.woorisseum.core.data.transaction.card.material.MaterialFileException) { throw LocalCryptoException() }
        connection.execSQL("PRAGMA secure_delete=ON")
        connection.execSQL("BEGIN IMMEDIATE")
        try {
            protect(connection, "cards", "id", "lastFour") { "card:$it:lastFour" }
            protect(connection,"cards","id","alias") { "card:$it:alias" }
            protect(connection,"cards","id","ownerName") { "card:$it:ownerName" }
            for (field in listOf("merchant","memo","cardName","spenderName","cardOwnerSnapshot")) {
                protect(connection,"expenses","id",field) { "expense:$it:$field" }
            }
            protect(connection, "finance_pending", "userId", "payload", "requestId") { "pending:${it.first}:${it.second}" }
            protect(connection, "card_sharing_links", "rowid", "payload", "requestId") { "sharing:${it.second}" }
            protect(connection,"card_material_photos","id","name") { "photo:$it:name" }
            protect(connection, "card_materials", "cardId", "link") { "material:$it:link" }
            protect(connection, "card_materials", "cardId", "termsJson") { "material:$it:terms" }
            connection.execSQL("COMMIT")
        } catch (error: Throwable) {
            connection.execSQL("ROLLBACK")
            throw error // 키 오류를 평문 저장·삭제·재생성으로 숨기지 않는다.
        }
    }
    private fun protect(c: SQLiteConnection, table: String, id: String, field: String, purpose: (String) -> String) =
        protect(c,table,id,field,id) { purpose(it.first) }

    private fun protect(c: SQLiteConnection, table: String, id: String, field: String, extra: String,
        purpose: (Pair<String,String>) -> String) {
        val rows = mutableListOf<Pair<String,String>>()
        c.prepare("SELECT $id,$field,$extra FROM $table WHERE $field IS NOT NULL").use { q ->
            while (q.step()) {
                val key=q.getText(0); val value=q.getText(1); val aad=purpose(key to q.getText(2))
                if (!value.startsWith("enc:v1:")) rows += key to requireNotNull(cipher.seal(value,aad))
                else cipher.open(value,aad) // 훼손·키 분실 시 마이그레이션을 확정하지 않는다.
            }
        }
        c.prepare("UPDATE $table SET $field=? WHERE $id=?").use { update ->
            rows.forEach { (key,value) -> update.bindText(1,value); update.bindText(2,key); update.step(); update.reset() }
        }
    }
}
