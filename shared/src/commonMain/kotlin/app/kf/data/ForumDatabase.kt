package app.kf.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.Problem
import app.kf.domain.Topic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal suspend fun <T> storage(block: () -> T): T = withContext(Dispatchers.IO) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw ForumFailure(Problem.Storage)
    }
}

internal class ForumDatabase(private val files: SecureFiles, private val namespace: String) : PageStore, Bookmarks {
    private val mutex = Mutex()
    private val format = Json { ignoreUnknownKeys = true }
    private var connection: SQLiteConnection? = null

    private fun connect(): SQLiteConnection {
        connection?.let { return it }
        val db = BundledSQLiteDriver().open(files.databasePath(namespace))
        try {
            db.prepare("CREATE TABLE IF NOT EXISTS pages_v1 (id TEXT PRIMARY KEY, saved INTEGER, data BLOB)").use { it.step() }
            db.prepare("CREATE TABLE IF NOT EXISTS bookmarks (id INTEGER UNIQUE, data BLOB)").use { it.step() }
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
            val bytes = files.open(sql.getBlob(1))
            val page = try {
                format.decodeFromString<ForumPage>(bytes.decodeToString())
            } catch (_: SerializationException) {
                // A snapshot with an incompatible schema must be fetched again.
                return@use null
            }
            Snapshot(page, sql.getLong(0))
        }
    }

    override suspend fun put(key: String, value: Snapshot) = query {
        prepare("INSERT OR REPLACE INTO pages_v1 VALUES(?,?,?)").use { sql ->
            sql.bindText(1, key)
            sql.bindLong(2, value.savedAt)
            sql.bindBlob(3, files.seal(format.encodeToString(value.page).encodeToByteArray()))
            sql.step()
        }
        prepare("""DELETE FROM pages_v1 WHERE id IN (
            SELECT id FROM pages_v1 WHERE id <> 'home'
            AND id NOT IN (SELECT 'r2:' || id || ':1' FROM bookmarks)
            ORDER BY saved DESC LIMIT -1 OFFSET 240)""").use { it.step() }
        Unit
    }

    override suspend fun all(): List<Topic> = query {
        prepare("SELECT data FROM bookmarks ORDER BY rowid DESC").use { sql ->
            buildList {
                while (sql.step()) add(format.decodeFromString<Topic>(files.open(sql.getBlob(0)).decodeToString()))
            }
        }
    }

    override suspend fun set(topic: Topic, saved: Boolean) = query {
        val statement = if (saved) "INSERT OR REPLACE INTO bookmarks VALUES(?,?)" else "DELETE FROM bookmarks WHERE id=?"
        prepare(statement).use { sql ->
            sql.bindLong(1, topic.ref.id)
            if (saved) sql.bindBlob(2, files.seal(format.encodeToString(topic).encodeToByteArray()))
            sql.step()
        }
        Unit
    }

    suspend fun close() = mutex.withLock { storage { connection?.close(); connection = null } }
}
