package com.utkarsh.taskshaper.data.local

import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

/**
 * Installs identical SQLite CDC triggers and initializes sync singleton rows
 * across Room migrations, fresh database creation, and open events.
 */
object SyncSchemaTriggers {

    val SYNCED_TABLES = listOf(
        "tasks",
        "reminders",
        "productivity_entries",
        "streaks",
        "streak_history"
    )

    private const val NOW_MS_EXPR =
        "(CAST(strftime('%s','now') AS INTEGER) * 1000 + CAST(substr(strftime('%f','now'), 4, 3) AS INTEGER))"

    private const val ADVANCE_CLOCK_SQL = """
        UPDATE sync_local_clock SET
            counter = CASE WHEN $NOW_MS_EXPR <= lastMs THEN counter + 1 ELSE 0 END,
            lastMs = MAX(lastMs, $NOW_MS_EXPR)
        WHERE id = 1;
    """

    fun installTriggersAndInit(db: SupportSQLiteDatabase, defaultDeviceName: String? = null) {
        val devName = (defaultDeviceName ?: safeDeviceName()).replace("'", "''")
        val nodeId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()

        db.execSQL(
            "INSERT OR IGNORE INTO sync_control (id, isApplyingRemote) VALUES (1, 0)"
        )
        db.execSQL(
            "INSERT OR IGNORE INTO sync_local_clock (id, nodeId, deviceName, lastMs, counter, schemaVersion) " +
                "VALUES (1, '$nodeId', '$devName', $nowMs, 0, 3)"
        )

        for (table in SYNCED_TABLES) {
            installTriggersForTable(db, table)
        }
    }

    fun installTriggersForTable(db: SupportSQLiteDatabase, table: String) {
        // AFTER INSERT trigger
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_${table}_ai
            AFTER INSERT ON $table
            WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
            BEGIN
                $ADVANCE_CLOCK_SQL
                DELETE FROM tombstones WHERE tableName = '$table' AND rowSyncId = NEW.syncId;
                INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode)
                    SELECT '$table', NEW.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), nodeId
                    FROM sync_local_clock WHERE id = 1;
                INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                    SELECT '$table', NEW.syncId, 'INSERT', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                    FROM sync_local_clock WHERE id = 1;
            END;
            """.trimIndent()
        )

        // AFTER UPDATE trigger
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_${table}_au
            AFTER UPDATE ON $table
            WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
            BEGIN
                $ADVANCE_CLOCK_SQL
                INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode)
                    SELECT '$table', NEW.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), nodeId
                    FROM sync_local_clock WHERE id = 1;
                INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                    SELECT '$table', NEW.syncId, 'UPDATE', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                    FROM sync_local_clock WHERE id = 1;
            END;
            """.trimIndent()
        )

        // AFTER DELETE trigger (records persistent tombstone + DELETE log)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_${table}_ad
            AFTER DELETE ON $table
            WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
            BEGIN
                $ADVANCE_CLOCK_SQL
                DELETE FROM row_metadata WHERE tableName = '$table' AND rowSyncId = OLD.syncId;
                INSERT OR REPLACE INTO tombstones (tableName, rowSyncId, deletedHlc, deletedAtMs)
                    SELECT '$table', OLD.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                    FROM sync_local_clock WHERE id = 1;
                INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                    SELECT '$table', OLD.syncId, 'DELETE', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                    FROM sync_local_clock WHERE id = 1;
            END;
            """.trimIndent()
        )
    }

    /**
     * Ensures any pre-existing rows (e.g., after DB v2->v3 migration) have row_metadata & change_log entries.
     */
    fun captureUnloggedBaseline(db: SupportSQLiteDatabase) {
        for (table in SYNCED_TABLES) {
            db.execSQL(
                """
                INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                SELECT '$table', t.syncId, 'INSERT',
                    printf('%013d:%06d:%s', c.lastMs, c.counter, c.nodeId), c.lastMs
                FROM $table t, sync_local_clock c
                WHERE c.id = 1
                  AND NOT EXISTS (
                      SELECT 1 FROM row_metadata rm
                      WHERE rm.tableName = '$table' AND rm.rowSyncId = t.syncId
                  );
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode)
                SELECT '$table', t.syncId,
                    printf('%013d:%06d:%s', c.lastMs, c.counter, c.nodeId), c.nodeId
                FROM $table t, sync_local_clock c
                WHERE c.id = 1;
                """.trimIndent()
            )
        }
    }

    private fun safeDeviceName(): String {
        return try {
            val model = Build.MODEL?.trim().orEmpty()
            val brand = Build.BRAND?.trim().orEmpty()
            when {
                model.isNotEmpty() && brand.isNotEmpty() && !model.lowercase().startsWith(brand.lowercase()) ->
                    "$brand $model"
                model.isNotEmpty() -> model
                else -> "Android Device"
            }
        } catch (_: Throwable) {
            "Android Device"
        }
    }
}
