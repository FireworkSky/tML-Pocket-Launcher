package app.com.tmlpocket.feature.launcher

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.com.tmlpocket.feature.mods.ModTextTranslation
import app.com.tmlpocket.feature.mods.TranslationMemory
import app.com.tmlpocket.feature.mods.TranslationScope

/** Package updates invalidate inference, not reviewed translations. All calls run on IO. */
internal class TranslationDatabase(context: Context) : SQLiteOpenHelper(context, "translation-memory.db", null, 2), TranslationMemory {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entries(owner TEXT, scene TEXT, source TEXT, target TEXT NOT NULL, kind INTEGER, PRIMARY KEY(owner,scene,source,kind))")
        db.execSQL("CREATE INDEX by_source ON entries(source,kind)")
        db.execSQL("CREATE INDEX by_kind ON entries(kind)")
        db.execSQL("CREATE TABLE version(stamp TEXT PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion == 1 && newVersion == 2)
        db.delete("entries", "kind<>2", null)
        db.execSQL("DROP TABLE IF EXISTS refresh")
        db.execSQL("CREATE INDEX IF NOT EXISTS by_kind ON entries(kind)")
    }

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun activate(stamp: String, profiles: Map<String, String>) = transaction { db ->
        val previous = db.rawQuery("SELECT stamp FROM version", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val current = profiles.map { (key, digest) -> "$key=$digest" }.toSet() + stamp
        if (previous == current) return@transaction
        if (stamp !in previous) db.delete("entries", "kind=0", null)
        else for (entry in (previous - current) + (current - previous)) {
            val owner = entry.substringBefore('=')
            db.delete("entries", "kind=0 AND (owner=? OR instr(owner,?)=1 OR instr(owner,?)>0)",
                arrayOf(owner, "$owner|", "|$owner|"))
        }
        db.delete("version", null, null)
        db.compileStatement("INSERT INTO version VALUES(?)").use { sql ->
            for (version in current) { sql.bindString(1, version); sql.executeInsert() }
        }
    }

    override fun read(scope: TranslationScope, keys: List<String>) = lookup(scope, keys, true)
    override fun reviewed(scope: TranslationScope, keys: List<String>) = lookup(scope, keys, false)

    private fun lookup(scope: TranslationScope, keys: List<String>, automatic: Boolean): Map<String, String> = buildMap {
        for (chunk in keys.filter { it.length in 1..4096 }.chunked(100)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val filter = if (automatic) "" else "kind=2 AND "
            val sql = "SELECT source,target FROM entries WHERE source IN ($placeholders) AND $filter" +
                "((owner=? AND scene=? AND kind=0) OR (owner='' AND scene='' AND kind=2) " +
                "OR (owner=? AND scene=? AND kind=2)) ORDER BY kind, length(owner)"
            val args = chunk + listOf(scope.namespace, scope.scene, scope.owner, scope.scene)
            readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
                while (c.moveToNext()) put(c.getString(0), c.getString(1))
            }
        }
    }

    private fun insert(db: SQLiteDatabase, owner: String, scene: String, pairs: Map<String, String>, kind: Int) {
        db.compileStatement("INSERT OR REPLACE INTO entries(owner,scene,source,target,kind) VALUES(?,?,?,?,?)").use { sql ->
            sql.bindString(1, owner)
            sql.bindString(2, scene)
            sql.bindLong(5, kind.toLong())
            for ((source, target) in pairs) {
                if (kind == 0 && (source.length !in 1..4096 || !ModTextTranslation.safe(source, target))) continue
                sql.bindString(3, source)
                sql.bindString(4, target)
                sql.executeInsert()
            }
        }
    }

    private var writesSinceTrim = 256

    override fun save(scope: TranslationScope, values: Map<String, String>) {
        if (scope.scene == "comments") return
        transaction { db ->
            insert(db, scope.namespace, scope.scene, values, 0)
            writesSinceTrim += values.size
            if (writesSinceTrim >= 256) {
                db.execSQL("DELETE FROM entries WHERE rowid IN (SELECT rowid FROM entries WHERE kind=0 ORDER BY rowid DESC LIMIT -1 OFFSET 12000)")
                writesSinceTrim = 0
            }
        }
    }

    fun correct(source: String, target: String, scope: TranslationScope? = null) = transaction { db ->
        val owner = scope?.owner.orEmpty()
        val scene = scope?.scene.orEmpty()
        if (scope != null) require(owner.startsWith("workshop:") && scene in setOf("overview", "title"))
        require(source.isNotBlank() && source.length <= 1024)
        if (scene == "title") {
            require(target.isBlank() || ModTextTranslation.safeTitle(source, target))
            // One displayed name per item, even if Steam changes its formatting or spelling.
            db.delete("entries", "owner=? AND scene='title' AND kind=2", arrayOf(owner))
        } else {
            require(source.any { it in 'a'..'z' || it in 'A'..'Z' })
            require(target.isBlank() || (target.length <= 2048 && ModTextTranslation.safe(source, target)))
            if (target.isBlank()) db.delete("entries", "source=? AND owner=? AND scene=? AND kind=2", arrayOf(source, owner, scene))
        }
        if (target.isNotBlank()) insert(db, owner, scene, mapOf(source to target), 2)
    }

    fun workshopTitles(): Map<String, String> = readableDatabase.rawQuery(
        "SELECT owner,target FROM entries WHERE kind=2 AND scene='title'", null,
    ).use { cursor -> buildMap {
        while (cursor.moveToNext()) put(cursor.getString(0).removePrefix("workshop:"), cursor.getString(1))
    } }

    data class Correction(val source: String, val target: String, val owner: String, val scene: String)

    fun corrections(): List<Correction> = readableDatabase.rawQuery(
        "SELECT source,target,owner,scene FROM entries WHERE kind=2 ORDER BY owner,scene,source", null,
    ).use { c -> buildList {
        while (c.moveToNext()) add(Correction(c.getString(0), c.getString(1), c.getString(2), c.getString(3)))
    } }

    fun clearAutomatic() = transaction { db ->
        db.delete("entries", "kind<2", null)
    }
}
