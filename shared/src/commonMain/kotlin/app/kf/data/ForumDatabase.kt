package app.kf.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal suspend fun <T> storage(block: () -> T): T = withContext(Dispatchers.IO) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ForumFailure) {
        throw e
    } catch (_: Exception) {
        throw ForumFailure(Problem.Storage)
    }
}

internal class ForumDatabase(
    private val files: SecureFiles,
    private val namespace: String,
    private val preferredPages: () -> List<String> = { emptyList() },
) : PageStore {
    private val mutex = Mutex()
    private val format = Json { ignoreUnknownKeys = true }
    private var connection: SQLiteConnection? = null

    private fun connect(): SQLiteConnection {
        connection?.let { return it }
        val db = BundledSQLiteDriver().open(files.databasePath(namespace))
        try {
            db.prepare("CREATE TABLE IF NOT EXISTS pages_v1 (id TEXT PRIMARY KEY, saved INTEGER, data BLOB)").use { it.step() }
            connection = db
            return db
        } catch (e: Exception) {
            db.close()
            throw e
        }
    }

    private suspend fun <T> query(block: SQLiteConnection.() -> T) = mutex.withLock {
        storage { connect().block() }
    }

    override suspend fun get(key: String): Snapshot? = query {
        prepare("SELECT saved, data FROM pages_v1 WHERE id=?").use { sql ->
            sql.bindText(1, key)
            if (!sql.step()) return@use null
            val payload = sql.getBlob(1)
            val page = try {
                format.decodeFromString<ForumPage>(files.openPage(payload).decodeToString())
            } catch (_: Exception) {
                // Only a replaceable page may be treated as a cache miss.
                return@use null
            }
            Snapshot(page, sql.getLong(0))
        }
    }

    override suspend fun put(key: String, value: Snapshot) = query {
        prepare("INSERT OR REPLACE INTO pages_v1 VALUES(?,?,?)").use { sql ->
            sql.bindText(1, key)
            sql.bindLong(2, value.savedAt)
            sql.bindBlob(3, files.sealPage(format.encodeToString(value.page).encodeToByteArray()))
            sql.step()
        }
        val preferred = preferredPages()
        val order = if (preferred.isEmpty()) "" else "(id IN (${preferred.joinToString { "?" }})) DESC,"
        prepare("""DELETE FROM pages_v1 WHERE id IN (
            SELECT id FROM pages_v1 WHERE id <> 'home'
            ORDER BY $order saved DESC, rowid DESC LIMIT -1 OFFSET 240)""").use { sql ->
            preferred.forEachIndexed { index, id -> sql.bindText(index + 1, id) }
            sql.step()
        }
        Unit
    }

    override suspend fun keys(): Set<String> = query {
        prepare("SELECT id FROM pages_v1 WHERE id LIKE 'r2:%'").use { sql ->
            buildSet { while (sql.step()) add(sql.getText(0)) }
        }
    }

    override suspend fun searchableKeys(): List<String> = query {
        prepare("SELECT id FROM pages_v1 ORDER BY saved DESC, rowid DESC LIMIT 241").use { sql ->
            buildList { while (sql.step()) add(sql.getText(0)) }
        }
    }

    override suspend fun markStale(topicId: Long?, boardId: Long?, all: Boolean) = query {
        prepare("UPDATE pages_v1 SET saved=0 WHERE ?=1 OR id='home' OR id LIKE ? OR id LIKE ?").use { sql ->
            sql.bindLong(1, if (all) 1 else 0)
            sql.bindText(2, "r2:$topicId:%")
            sql.bindText(3, "b:$boardId:%")
            sql.step()
        }
        Unit
    }

    override suspend fun removeTopic(topicId: Long) = query {
        prepare("DELETE FROM pages_v1 WHERE id LIKE ?").use { sql ->
            sql.bindText(1, "r2:$topicId:%")
            sql.step()
        }
        Unit
    }

    suspend fun close() = mutex.withLock { storage { connection?.close(); connection = null } }
}
