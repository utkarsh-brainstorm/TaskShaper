package com.utkarsh.taskshaper.sync

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.SyncLocalClockEntity
import com.utkarsh.taskshaper.data.local.SyncPeerEntity
import com.utkarsh.taskshaper.data.local.SyncSchemaTriggers
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Core Decentralized Two-Peer SQLite CDC & Replication Engine.
 *
 * Works over SupportSQLiteDatabase (Android Room in production OR raw SQLite in tests).
 * Satisfies:
 * - Trigger-based Change Data Capture (CDC) via sync_control suppression flag
 * - Persistent tombstones preventing deletion resurrection
 * - Causal Hybrid Logical Clock (HLC) ordering + deterministic Last-Writer-Wins conflict resolution
 * - Strict atomic transaction boundaries & crash recovery
 * - Exact change_id deduplication & idempotent replay
 * - Canonical logical state SHA-256 verification
 * - Safe change_log compaction up to MIN(lastAckedOutSeq)
 */
class SqliteSyncEngine(
    private val dbProvider: () -> SupportSQLiteDatabase,
    private val onCommittedCallback: (() -> Unit)? = null
) {

    constructor(appDatabase: AppDatabase) : this(
        dbProvider = { appDatabase.openHelper.writableDatabase },
        onCommittedCallback = {
            try {
                appDatabase.invalidationTracker.refreshVersionsAsync()
            } catch (_: Throwable) {}
        }
    )

    data class SyncApplyResult(
        val appliedCount: Int,
        val skippedDuplicates: Int,
        val conflictsResolvedLocalWin: Int,
        val maxSourceSeqCommitted: Long,
        val localDigest: String
    )

    data class OutboundBatch(
        val fromSeq: Long,
        val toSeq: Long,
        val changes: JSONArray,
        val batchSha256: String
    )

    fun getLocalNodeInfo(): SyncLocalClockEntity {
        val db = dbProvider()
        SyncSchemaTriggers.installTriggersAndInit(db)
        db.query("SELECT nodeId, deviceName, lastMs, counter, schemaVersion FROM sync_local_clock WHERE id = 1").use { c ->
            if (c.moveToFirst()) {
                return SyncLocalClockEntity(
                    id = 1,
                    nodeId = c.getString(0),
                    deviceName = c.getString(1),
                    lastMs = c.getLong(2),
                    counter = c.getLong(3),
                    schemaVersion = c.getInt(4)
                )
            }
        }
        throw IllegalStateException("sync_local_clock missing")
    }

    fun getMaxChangeSeq(): Long {
        val db = dbProvider()
        db.query("SELECT COALESCE(MAX(seq), 0) FROM change_log").use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    fun getPeer(peerId: String): SyncPeerEntity? {
        val db = dbProvider()
        db.query(
            "SELECT peerId, peerName, platform, sharedSecretHex, lastHost, lastPort, " +
                "lastAckedOutSeq, lastInSeqSeen, lastSyncAtMs, lastDigest, autoSyncEnabled, pairedAtMs " +
                "FROM sync_peers WHERE peerId = ?",
            arrayOf(peerId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return cursorToPeer(c)
        }
    }

    fun getAllPeers(): List<SyncPeerEntity> {
        val db = dbProvider()
        val list = mutableListOf<SyncPeerEntity>()
        db.query(
            "SELECT peerId, peerName, platform, sharedSecretHex, lastHost, lastPort, " +
                "lastAckedOutSeq, lastInSeqSeen, lastSyncAtMs, lastDigest, autoSyncEnabled, pairedAtMs " +
                "FROM sync_peers ORDER BY pairedAtMs ASC"
        ).use { c ->
            while (c.moveToNext()) list.add(cursorToPeer(c))
        }
        return list
    }

    private fun cursorToPeer(c: Cursor): SyncPeerEntity = SyncPeerEntity(
        peerId = c.getString(0),
        peerName = c.getString(1),
        platform = c.getString(2),
        sharedSecretHex = c.getString(3),
        lastHost = if (c.isNull(4)) null else c.getString(4),
        lastPort = c.getInt(5),
        lastAckedOutSeq = c.getLong(6),
        lastInSeqSeen = c.getLong(7),
        lastSyncAtMs = c.getLong(8),
        lastDigest = if (c.isNull(9)) null else c.getString(9),
        autoSyncEnabled = c.getInt(10) != 0,
        pairedAtMs = c.getLong(11)
    )

    fun savePeer(peer: SyncPeerEntity) {
        val db = dbProvider()
        val cv = ContentValues().apply {
            put("peerId", peer.peerId)
            put("peerName", peer.peerName)
            put("platform", peer.platform)
            put("sharedSecretHex", peer.sharedSecretHex)
            put("lastHost", peer.lastHost)
            put("lastPort", peer.lastPort)
            put("lastAckedOutSeq", peer.lastAckedOutSeq)
            put("lastInSeqSeen", peer.lastInSeqSeen)
            put("lastSyncAtMs", peer.lastSyncAtMs)
            put("lastDigest", peer.lastDigest)
            put("autoSyncEnabled", if (peer.autoSyncEnabled) 1 else 0)
            put("pairedAtMs", peer.pairedAtMs)
        }
        db.insert("sync_peers", SQLiteDatabase.CONFLICT_REPLACE, cv)
        onCommittedCallback?.invoke()
    }

    fun deletePeer(peerId: String) {
        val db = dbProvider()
        db.execSQL("DELETE FROM sync_peers WHERE peerId = ?", arrayOf(peerId))
        db.execSQL("DELETE FROM applied_changes WHERE sourceNodeId = ?", arrayOf(peerId))
        onCommittedCallback?.invoke()
    }

    fun updatePeerEndpoint(peerId: String, host: String?, port: Int) {
        val db = dbProvider()
        db.execSQL(
            "UPDATE sync_peers SET lastHost = ?, lastPort = ? WHERE peerId = ?",
            arrayOf<Any?>(host, port, peerId)
        )
    }

    /**
     * Builds compacted incremental delta batch for changes strictly after `sinceSeq`.
     * Multiple mutations to the same (tableName, rowSyncId) condense to the latest operation!
     */
    fun buildOutboundBatch(sinceSeq: Long): OutboundBatch {
        val db = dbProvider()
        SyncSchemaTriggers.captureUnloggedBaseline(db)
        val localInfo = getLocalNodeInfo()

        val maxSeq = getMaxChangeSeq()
        if (maxSeq <= sinceSeq) {
            val emptyArr = JSONArray()
            return OutboundBatch(
                fromSeq = sinceSeq,
                toSeq = sinceSeq,
                changes = emptyArr,
                batchSha256 = computeBatchSha256(emptyArr)
            )
        }

        // Collapse multiple operations on the same (tableName, rowSyncId) to latest seq
        data class PendingChange(
            val seq: Long,
            val tableName: String,
            val rowSyncId: String,
            val opType: String,
            val hlcTs: String
        )

        val latestByKey = LinkedHashMap<Pair<String, String>, PendingChange>()
        db.query(
            "SELECT seq, tableName, rowSyncId, opType, hlcTs FROM change_log WHERE seq > ? AND seq <= ? ORDER BY seq ASC",
            arrayOf<Any>(sinceSeq, maxSeq)
        ).use { c ->
            while (c.moveToNext()) {
                val item = PendingChange(
                    seq = c.getLong(0),
                    tableName = c.getString(1),
                    rowSyncId = c.getString(2),
                    opType = c.getString(3),
                    hlcTs = c.getString(4)
                )
                latestByKey[item.tableName to item.rowSyncId] = item
            }
        }

        // Order tables to respect logical dependencies: streaks before streak_history
        val tableOrder = mapOf(
            "streaks" to 1,
            "streak_history" to 2,
            "tasks" to 3,
            "reminders" to 4,
            "productivity_entries" to 5
        )

        val sortedItems = latestByKey.values.sortedWith(
            compareBy<PendingChange>({ tableOrder[it.tableName] ?: 99 }, { it.seq })
        )

        val changesArray = JSONArray()
        for (item in sortedItems) {
            val event = JSONObject()
            event.put("changeId", "${localInfo.nodeId}:${item.seq}")
            event.put("sourceNodeId", localInfo.nodeId)
            event.put("sourceSeq", item.seq)
            event.put("tableName", item.tableName)
            event.put("rowSyncId", item.rowSyncId)

            if (item.opType == "DELETE") {
                val tombHlc = getTombstoneHlc(db, item.tableName, item.rowSyncId) ?: item.hlcTs
                event.put("op", "DELETE")
                event.put("hlcTs", tombHlc)
                event.put("data", JSONObject.NULL)
            } else {
                val rowJson = readRowSnapshotJson(db, item.tableName, item.rowSyncId)
                if (rowJson != null) {
                    val rowHlc = getRowMetadataHlc(db, item.tableName, item.rowSyncId) ?: item.hlcTs
                    event.put("op", "UPSERT")
                    event.put("hlcTs", rowHlc)
                    event.put("data", rowJson)
                } else {
                    // Row was deleted concurrently or right after
                    val tombHlc = getTombstoneHlc(db, item.tableName, item.rowSyncId) ?: item.hlcTs
                    event.put("op", "DELETE")
                    event.put("hlcTs", tombHlc)
                    event.put("data", JSONObject.NULL)
                }
            }
            changesArray.put(event)
        }

        return OutboundBatch(
            fromSeq = sinceSeq,
            toSeq = maxSeq,
            changes = changesArray,
            batchSha256 = computeBatchSha256(changesArray)
        )
    }

    /**
     * Builds a full live snapshot batch for reconciliation if digests ever diverge.
     */
    fun buildFullStateSnapshot(): OutboundBatch {
        val db = dbProvider()
        SyncSchemaTriggers.captureUnloggedBaseline(db)
        val localInfo = getLocalNodeInfo()
        val maxSeq = getMaxChangeSeq()
        val changesArray = JSONArray()
        var synthSeq = 1L

        val tables = listOf("streaks", "streak_history", "tasks", "reminders", "productivity_entries")
        for (table in tables) {
            db.query("SELECT syncId FROM $table ORDER BY syncId ASC").use { c ->
                while (c.moveToNext()) {
                    val syncId = c.getString(0)
                    val rowJson = readRowSnapshotJson(db, table, syncId) ?: continue
                    val hlc = getRowMetadataHlc(db, table, syncId) ?: formatHlc(localInfo.lastMs, localInfo.counter, localInfo.nodeId)
                    val ev = JSONObject().apply {
                        put("changeId", "${localInfo.nodeId}:snap:$synthSeq")
                        put("sourceNodeId", localInfo.nodeId)
                        put("sourceSeq", synthSeq)
                        put("tableName", table)
                        put("rowSyncId", syncId)
                        put("op", "UPSERT")
                        put("hlcTs", hlc)
                        put("data", rowJson)
                    }
                    changesArray.put(ev)
                    synthSeq++
                }
            }
        }
        // Include tombstones so deletions aren't resurrected during full reconcile
        db.query("SELECT tableName, rowSyncId, deletedHlc FROM tombstones").use { c ->
            while (c.moveToNext()) {
                val ev = JSONObject().apply {
                    put("changeId", "${localInfo.nodeId}:snap:$synthSeq")
                    put("sourceNodeId", localInfo.nodeId)
                    put("sourceSeq", synthSeq)
                    put("tableName", c.getString(0))
                    put("rowSyncId", c.getString(1))
                    put("op", "DELETE")
                    put("hlcTs", c.getString(2))
                    put("data", JSONObject.NULL)
                }
                changesArray.put(ev)
                synthSeq++
            }
        }

        return OutboundBatch(
            fromSeq = 0L,
            toSeq = maxSeq,
            changes = changesArray,
            batchSha256 = computeBatchSha256(changesArray)
        )
    }

    /**
     * Applies an inbound encrypted batch atomically inside a single SQLite transaction.
     * Uses sync_control.isApplyingRemote = 1 to prevent echo-looping incoming changes back to change_log.
     */
    fun applyInboundBatch(
        peerId: String,
        changes: JSONArray,
        remoteToSeq: Long,
        expectedSha256: String? = null,
        isSnapshotReconcile: Boolean = false
    ): SyncApplyResult {
        if (expectedSha256 != null) {
            val actualSha = computeBatchSha256(changes)
            if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                throw SecurityException("Batch SHA-256 integrity verification failed")
            }
        }

        val db = dbProvider()
        SyncSchemaTriggers.installTriggersAndInit(db)

        var applied = 0
        var skippedDupes = 0
        var conflictsLocalWin = 0
        var maxSourceSeq = 0L
        var maxIncomingHlc: String? = null

        db.beginTransaction()
        try {
            db.execSQL("UPDATE sync_control SET isApplyingRemote = 1 WHERE id = 1")

            for (i in 0 until changes.length()) {
                val ev = changes.getJSONObject(i)
                val changeId = ev.getString("changeId")
                val sourceNodeId = ev.getString("sourceNodeId")
                val sourceSeq = ev.getLong("sourceSeq")
                val tableName = ev.getString("tableName")
                val rowSyncId = ev.getString("rowSyncId")
                val op = ev.getString("op")
                val incomingHlc = ev.getString("hlcTs")

                if (!isSnapshotReconcile && sourceSeq > maxSourceSeq) {
                    maxSourceSeq = sourceSeq
                }
                val prevMax = maxIncomingHlc
                if (prevMax == null || incomingHlc > prevMax) {
                    maxIncomingHlc = incomingHlc
                }

                // 1. Idempotency check (skip non-snapshot exact duplicate deliveries)
                if (!isSnapshotReconcile && isChangeApplied(db, changeId)) {
                    skippedDupes++
                    continue
                }

                // 2. Conflict Detection & Resolution via causal HLC + Tombstone guard
                val localHlc = getEffectiveLocalHlc(db, tableName, rowSyncId)
                if (localHlc != null && incomingHlc < localHlc) {
                    // Local state is strictly newer than incoming remote operation -> Local Wins deterministically!
                    conflictsLocalWin++
                    if (!isSnapshotReconcile) {
                        recordAppliedChange(db, changeId, sourceNodeId, sourceSeq)
                    }
                    continue
                }

                // 3. Apply operation (UPSERT or DELETE)
                if (op == "DELETE") {
                    deleteRowBySyncId(db, tableName, rowSyncId)
                    db.execSQL("DELETE FROM row_metadata WHERE tableName = ? AND rowSyncId = ?", arrayOf(tableName, rowSyncId))
                    db.execSQL(
                        "INSERT OR REPLACE INTO tombstones (tableName, rowSyncId, deletedHlc, deletedAtMs) VALUES (?, ?, ?, ?)",
                        arrayOf<Any>(tableName, rowSyncId, incomingHlc, System.currentTimeMillis())
                    )
                    applied++
                } else if (op == "UPSERT") {
                    val data = ev.getJSONObject("data")
                    val upserted = upsertRowFromJson(db, tableName, rowSyncId, data)
                    if (upserted) {
                        db.execSQL("DELETE FROM tombstones WHERE tableName = ? AND rowSyncId = ?", arrayOf(tableName, rowSyncId))
                        db.execSQL(
                            "INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode) VALUES (?, ?, ?, ?)",
                            arrayOf(tableName, rowSyncId, incomingHlc, sourceNodeId)
                        )
                        applied++
                    }
                }

                if (!isSnapshotReconcile) {
                    recordAppliedChange(db, changeId, sourceNodeId, sourceSeq)
                }
            }

            // Advance local HLC so any future local edits strictly dominate all synced remote HLCs
            maxIncomingHlc?.let { advanceLocalClockPast(db, it) }

            // Update peer checkpoint inside same atomic transaction
            if (!isSnapshotReconcile && remoteToSeq > 0L) {
                db.execSQL(
                    "UPDATE sync_peers SET lastInSeqSeen = MAX(lastInSeqSeen, ?) WHERE peerId = ?",
                    arrayOf<Any>(remoteToSeq, peerId)
                )
            }

            db.execSQL("UPDATE sync_control SET isApplyingRemote = 0 WHERE id = 1")
            db.setTransactionSuccessful()
        } finally {
            try {
                db.execSQL("UPDATE sync_control SET isApplyingRemote = 0 WHERE id = 1")
            } catch (_: Throwable) {}
            db.endTransaction()
        }

        if (applied > 0) {
            onCommittedCallback?.invoke()
        }

        return SyncApplyResult(
            appliedCount = applied,
            skippedDuplicates = skippedDupes,
            conflictsResolvedLocalWin = conflictsLocalWin,
            maxSourceSeqCommitted = maxOf(maxSourceSeq, remoteToSeq),
            localDigest = computeCanonicalStateDigest()
        )
    }

    /**
     * Records ACK from peer for outbound sequence `ackedOutSeq`, updates convergence digest,
     * and safely compacts acknowledged history entries from change_log.
     */
    fun recordPeerAckAndCompact(peerId: String, ackedOutSeq: Long, remoteDigest: String?) {
        val db = dbProvider()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE sync_peers SET lastAckedOutSeq = MAX(lastAckedOutSeq, ?), lastSyncAtMs = ?, lastDigest = ? WHERE peerId = ?",
                arrayOf<Any?>(ackedOutSeq, now, remoteDigest, peerId)
            )
            compactChangeLogInternal(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        onCommittedCallback?.invoke()
    }

    /**
     * Safe History Compaction:
     * Only deletes change_log rows acknowledged by ALL paired peers (or up to MIN(lastAckedOutSeq)).
     * Keeps tombstones for 30 days to prevent resurrection from delayed offline replays.
     */
    private fun compactChangeLogInternal(db: SupportSQLiteDatabase) {
        var minAcked = Long.MAX_VALUE
        var peerCount = 0
        db.query("SELECT lastAckedOutSeq FROM sync_peers").use { c ->
            while (c.moveToNext()) {
                peerCount++
                val ack = c.getLong(0)
                if (ack < minAcked) minAcked = ack
            }
        }
        if (peerCount > 0 && minAcked > 0L && minAcked < Long.MAX_VALUE) {
            db.execSQL("DELETE FROM change_log WHERE seq <= ?", arrayOf<Any>(minAcked))
        }
        val thirtyDaysAgo = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000L
        db.execSQL("DELETE FROM tombstones WHERE deletedAtMs < ?", arrayOf<Any>(thirtyDaysAgo))
    }

    /**
     * Deterministic Canonical Logical State Digest (SHA-256).
     * Excludes local auto-increment IDs so Android & GNOME produce identical hashes when converged!
     */
    fun computeCanonicalStateDigest(): String {
        val db = dbProvider()
        val lines = mutableListOf<String>()

        // 1. tasks
        db.query("SELECT syncId, dateKey, text, isDone, orderIndex, category FROM tasks ORDER BY syncId ASC").use { c ->
            while (c.moveToNext()) {
                lines.add("T|${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|${c.getInt(3)}|${c.getInt(4)}|${c.getString(5)}")
            }
        }
        // 2. reminders
        db.query("SELECT syncId, id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp FROM reminders ORDER BY syncId ASC").use { c ->
            while (c.moveToNext()) {
                val snoozed = if (c.isNull(6)) "" else c.getString(6)
                val fired = if (c.isNull(7)) "" else c.getString(7)
                lines.add("R|${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|${c.getString(3)}|${c.getString(4)}|${c.getInt(5)}|$snoozed|$fired|${c.getLong(8)}")
            }
        }
        // 3. productivity_entries
        db.query("SELECT syncId, dateKey, title, sanity, score FROM productivity_entries ORDER BY syncId ASC").use { c ->
            while (c.moveToNext()) {
                lines.add("P|${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|${c.getInt(3)}|${c.getInt(4)}")
            }
        }
        // 4. streaks
        db.query("SELECT syncId, name, score, createdDateKey FROM streaks ORDER BY syncId ASC").use { c ->
            while (c.moveToNext()) {
                lines.add("S|${c.getString(0)}|${c.getString(1)}|${c.getInt(2)}|${c.getString(3)}")
            }
        }
        // 5. streak_history (joined with streaks.syncId so logical identity is independent of local PK)
        db.query(
            """
            SELECT sh.syncId, COALESCE(s.syncId, CAST(sh.streakId AS TEXT)), sh.dateKey, sh.isChecked
            FROM streak_history sh
            LEFT JOIN streaks s ON sh.streakId = s.id
            ORDER BY 2 ASC, sh.dateKey ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                lines.add("H|${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|${c.getInt(3)}")
            }
        }

        val canonical = lines.joinToString("\n").toByteArray(Charsets.UTF_8)
        return SyncCrypto.sha256Hex(canonical)
    }

    // ── Internal SQL Helpers ──

    private fun readRowSnapshotJson(db: SupportSQLiteDatabase, table: String, rowSyncId: String): JSONObject? {
        return when (table) {
            "tasks" -> db.query(
                "SELECT dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt FROM tasks WHERE syncId = ? LIMIT 1",
                arrayOf(rowSyncId)
            ).use { c ->
                if (!c.moveToFirst()) null else JSONObject().apply {
                    put("dateKey", c.getString(0))
                    put("text", c.getString(1))
                    put("isDone", c.getInt(2) != 0)
                    put("createdAt", c.getLong(3))
                    put("orderIndex", c.getInt(4))
                    put("category", c.getString(5))
                    put("syncId", c.getString(6))
                    put("updatedAt", c.getLong(7))
                }
            }
            "reminders" -> db.query(
                "SELECT id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt FROM reminders WHERE syncId = ? LIMIT 1",
                arrayOf(rowSyncId)
            ).use { c ->
                if (!c.moveToFirst()) null else JSONObject().apply {
                    put("id", c.getString(0))
                    put("dateKey", c.getString(1))
                    put("text", c.getString(2))
                    put("time", c.getString(3))
                    put("isDismissed", c.getInt(4) != 0)
                    put("snoozedUntil", if (c.isNull(5)) JSONObject.NULL else c.getString(5))
                    put("firedAt", if (c.isNull(6)) JSONObject.NULL else c.getString(6))
                    put("scheduledTimestamp", c.getLong(7))
                    put("syncId", c.getString(8))
                    put("updatedAt", c.getLong(9))
                }
            }
            "productivity_entries" -> db.query(
                "SELECT dateKey, title, sanity, score, createdAt, syncId, updatedAt FROM productivity_entries WHERE syncId = ? LIMIT 1",
                arrayOf(rowSyncId)
            ).use { c ->
                if (!c.moveToFirst()) null else JSONObject().apply {
                    put("dateKey", c.getString(0))
                    put("title", c.getString(1))
                    put("sanity", c.getInt(2))
                    put("score", c.getInt(3))
                    put("createdAt", c.getLong(4))
                    put("syncId", c.getString(5))
                    put("updatedAt", c.getLong(6))
                }
            }
            "streaks" -> db.query(
                "SELECT id, name, score, createdDateKey, syncId, updatedAt FROM streaks WHERE syncId = ? LIMIT 1",
                arrayOf(rowSyncId)
            ).use { c ->
                if (!c.moveToFirst()) null else JSONObject().apply {
                    put("id", c.getLong(0))
                    put("name", c.getString(1))
                    put("score", c.getInt(2))
                    put("createdDateKey", c.getString(3))
                    put("syncId", c.getString(4))
                    put("updatedAt", c.getLong(5))
                }
            }
            "streak_history" -> db.query(
                """
                SELECT sh.streakId, sh.dateKey, sh.isChecked, sh.syncId, sh.updatedAt, s.syncId
                FROM streak_history sh
                LEFT JOIN streaks s ON sh.streakId = s.id
                WHERE sh.syncId = ? LIMIT 1
                """.trimIndent(),
                arrayOf(rowSyncId)
            ).use { c ->
                if (!c.moveToFirst()) null else JSONObject().apply {
                    put("streakId", c.getLong(0))
                    put("dateKey", c.getString(1))
                    put("isChecked", c.getInt(2) != 0)
                    put("syncId", c.getString(3))
                    put("updatedAt", c.getLong(4))
                    put("streakSyncId", if (c.isNull(5)) JSONObject.NULL else c.getString(5))
                }
            }
            else -> null
        }
    }

    private fun upsertRowFromJson(
        db: SupportSQLiteDatabase,
        table: String,
        rowSyncId: String,
        data: JSONObject
    ): Boolean {
        return when (table) {
            "tasks" -> {
                val dateKey = data.getString("dateKey")
                val text = data.getString("text")
                val isDone = if (data.optBoolean("isDone", false)) 1 else 0
                val createdAt = data.optLong("createdAt", System.currentTimeMillis())
                val orderIndex = data.optInt("orderIndex", 0)
                val category = data.optString("category", "General")
                val updatedAt = data.optLong("updatedAt", System.currentTimeMillis())

                val existingId = findRowIdBySyncId(db, "tasks", rowSyncId)
                if (existingId != null) {
                    db.execSQL(
                        "UPDATE tasks SET dateKey = ?, text = ?, isDone = ?, createdAt = ?, orderIndex = ?, category = ?, updatedAt = ? WHERE id = ?",
                        arrayOf<Any>(dateKey, text, isDone, createdAt, orderIndex, category, updatedAt, existingId)
                    )
                } else {
                    db.execSQL(
                        "INSERT INTO tasks (dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any>(dateKey, text, isDone, createdAt, orderIndex, category, rowSyncId, updatedAt)
                    )
                }
                true
            }
            "reminders" -> {
                val id = data.optString("id", rowSyncId)
                val dateKey = data.getString("dateKey")
                val text = data.getString("text")
                val time = data.getString("time")
                val isDismissed = if (data.optBoolean("isDismissed", false)) 1 else 0
                val snoozedUntil = if (data.isNull("snoozedUntil")) null else data.optString("snoozedUntil")
                val firedAt = if (data.isNull("firedAt")) null else data.optString("firedAt")
                val scheduledTimestamp = data.optLong("scheduledTimestamp", 0L)
                val updatedAt = data.optLong("updatedAt", System.currentTimeMillis())

                db.execSQL(
                    """
                    INSERT OR REPLACE INTO reminders (id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any?>(id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, rowSyncId, updatedAt)
                )
                true
            }
            "productivity_entries" -> {
                val dateKey = data.getString("dateKey")
                val title = data.getString("title")
                val sanity = data.getInt("sanity")
                val score = data.getInt("score")
                val createdAt = data.optLong("createdAt", System.currentTimeMillis())
                val updatedAt = data.optLong("updatedAt", System.currentTimeMillis())

                val existingId = findRowIdBySyncId(db, "productivity_entries", rowSyncId)
                if (existingId != null) {
                    db.execSQL(
                        "UPDATE productivity_entries SET dateKey = ?, title = ?, sanity = ?, score = ?, createdAt = ?, updatedAt = ? WHERE id = ?",
                        arrayOf<Any>(dateKey, title, sanity, score, createdAt, updatedAt, existingId)
                    )
                } else {
                    db.execSQL(
                        "INSERT INTO productivity_entries (dateKey, title, sanity, score, createdAt, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any>(dateKey, title, sanity, score, createdAt, rowSyncId, updatedAt)
                    )
                }
                true
            }
            "streaks" -> {
                val id = data.getLong("id")
                val name = data.getString("name")
                val score = data.getInt("score")
                val createdDateKey = data.getString("createdDateKey")
                val updatedAt = data.optLong("updatedAt", System.currentTimeMillis())

                val existingId = findRowIdBySyncId(db, "streaks", rowSyncId)
                if (existingId != null) {
                    db.execSQL(
                        "UPDATE streaks SET name = ?, score = ?, createdDateKey = ?, updatedAt = ? WHERE id = ?",
                        arrayOf<Any>(name, score, createdDateKey, updatedAt, existingId)
                    )
                } else {
                    // Check if local streak already exists with same PK id but different syncId
                    var resolvedId = id
                    db.query("SELECT id FROM streaks WHERE id = ?", arrayOf<Any>(id)).use { c ->
                        if (c.moveToFirst()) {
                            resolvedId = System.currentTimeMillis() + (1..9999).random()
                        }
                    }
                    db.execSQL(
                        "INSERT INTO streaks (id, name, score, createdDateKey, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                        arrayOf<Any>(resolvedId, name, score, createdDateKey, rowSyncId, updatedAt)
                    )
                }
                true
            }
            "streak_history" -> {
                val remoteStreakId = data.getLong("streakId")
                val streakSyncId = if (data.isNull("streakSyncId")) null else data.optString("streakSyncId")
                val dateKey = data.getString("dateKey")
                val isChecked = if (data.optBoolean("isChecked", false)) 1 else 0
                val updatedAt = data.optLong("updatedAt", System.currentTimeMillis())

                // Resolve local streakId via streakSyncId first!
                var localStreakId: Long? = null
                if (!streakSyncId.isNullOrEmpty()) {
                    localStreakId = findRowIdBySyncId(db, "streaks", streakSyncId)
                }
                if (localStreakId == null) {
                    db.query("SELECT id FROM streaks WHERE id = ?", arrayOf<Any>(remoteStreakId)).use { c ->
                        if (c.moveToFirst()) localStreakId = c.getLong(0)
                    }
                }
                val finalStreakId = localStreakId ?: remoteStreakId

                // Match by syncId OR natural unique (streakId, dateKey)
                val existingBySync = findRowIdBySyncId(db, "streak_history", rowSyncId)
                val existingByNatural = db.query(
                    "SELECT id FROM streak_history WHERE streakId = ? AND dateKey = ? LIMIT 1",
                    arrayOf<Any>(finalStreakId, dateKey)
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

                val targetId = existingBySync ?: existingByNatural
                if (targetId != null) {
                    db.execSQL(
                        "UPDATE streak_history SET streakId = ?, dateKey = ?, isChecked = ?, syncId = ?, updatedAt = ? WHERE id = ?",
                        arrayOf<Any>(finalStreakId, dateKey, isChecked, rowSyncId, updatedAt, targetId)
                    )
                } else {
                    db.execSQL(
                        "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(finalStreakId, dateKey, isChecked, rowSyncId, updatedAt)
                    )
                }
                true
            }
            else -> false
        }
    }

    private fun deleteRowBySyncId(db: SupportSQLiteDatabase, table: String, rowSyncId: String) {
        if (table in SyncSchemaTriggers.SYNCED_TABLES) {
            if (table == "streaks") {
                val streakId = findRowIdBySyncId(db, "streaks", rowSyncId)
                if (streakId != null) {
                    db.execSQL("DELETE FROM streak_history WHERE streakId = ?", arrayOf<Any>(streakId))
                }
            }
            db.execSQL("DELETE FROM $table WHERE syncId = ?", arrayOf(rowSyncId))
        }
    }

    private fun findRowIdBySyncId(db: SupportSQLiteDatabase, table: String, syncId: String): Long? {
        db.query("SELECT id FROM $table WHERE syncId = ? LIMIT 1", arrayOf(syncId)).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    private fun getRowMetadataHlc(db: SupportSQLiteDatabase, table: String, rowSyncId: String): String? {
        db.query(
            "SELECT hlcTs FROM row_metadata WHERE tableName = ? AND rowSyncId = ? LIMIT 1",
            arrayOf(table, rowSyncId)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun getTombstoneHlc(db: SupportSQLiteDatabase, table: String, rowSyncId: String): String? {
        db.query(
            "SELECT deletedHlc FROM tombstones WHERE tableName = ? AND rowSyncId = ? LIMIT 1",
            arrayOf(table, rowSyncId)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun getEffectiveLocalHlc(db: SupportSQLiteDatabase, table: String, rowSyncId: String): String? {
        val meta = getRowMetadataHlc(db, table, rowSyncId)
        val tomb = getTombstoneHlc(db, table, rowSyncId)
        return when {
            meta == null -> tomb
            tomb == null -> meta
            meta >= tomb -> meta
            else -> tomb
        }
    }

    private fun isChangeApplied(db: SupportSQLiteDatabase, changeId: String): Boolean {
        db.query("SELECT 1 FROM applied_changes WHERE changeId = ? LIMIT 1", arrayOf(changeId)).use { c ->
            return c.moveToFirst()
        }
    }

    private fun recordAppliedChange(
        db: SupportSQLiteDatabase,
        changeId: String,
        sourceNodeId: String,
        sourceSeq: Long
    ) {
        db.execSQL(
            "INSERT OR IGNORE INTO applied_changes (changeId, sourceNodeId, sourceSeq, appliedAtMs) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(changeId, sourceNodeId, sourceSeq, System.currentTimeMillis())
        )
    }

    private fun advanceLocalClockPast(db: SupportSQLiteDatabase, remoteHlc: String) {
        val parts = remoteHlc.split(":", limit = 3)
        if (parts.size < 2) return
        val remoteMs = parts[0].toLongOrNull() ?: return
        val remoteCounter = parts[1].toLongOrNull() ?: 0L

        db.query("SELECT lastMs, counter FROM sync_local_clock WHERE id = 1").use { c ->
            if (!c.moveToFirst()) return
            val curMs = c.getLong(0)
            val curCounter = c.getLong(1)
            val nowMs = System.currentTimeMillis()
            val newMs = maxOf(nowMs, maxOf(curMs, remoteMs))
            val newCounter = when {
                newMs > curMs && newMs > remoteMs -> 0L
                newMs == curMs && newMs == remoteMs -> maxOf(curCounter, remoteCounter) + 1L
                newMs == remoteMs -> remoteCounter + 1L
                else -> curCounter + 1L
            }
            db.execSQL(
                "UPDATE sync_local_clock SET lastMs = ?, counter = ? WHERE id = 1",
                arrayOf<Any>(newMs, newCounter)
            )
        }
    }

    companion object {
        fun formatHlc(ms: Long, counter: Long, nodeId: String): String =
            String.format(java.util.Locale.US, "%013d:%06d:%s", ms, counter, nodeId)

        fun computeBatchSha256Lines(items: List<List<String>>): String {
            val sb = StringBuilder()
            for (fields in items) {
                sb.append(fields.joinToString("|")).append('\n')
            }
            return SyncCrypto.sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
        }

        /**
         * Canonical deterministic SHA-256 of a batch of changes (sorted keys, UTF-8).
         */
        fun computeBatchSha256(changes: JSONArray): String {
            val rows = ArrayList<List<String>>(changes.length())
            for (i in 0 until changes.length()) {
                val obj = changes.getJSONObject(i)
                rows.add(
                    listOf(
                        obj.getString("changeId"),
                        obj.getString("tableName"),
                        obj.getString("rowSyncId"),
                        obj.getString("op"),
                        obj.getString("hlcTs")
                    )
                )
            }
            return computeBatchSha256Lines(rows)
        }
    }
}
