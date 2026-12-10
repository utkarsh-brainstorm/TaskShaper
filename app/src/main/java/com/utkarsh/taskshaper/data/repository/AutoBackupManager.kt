package com.utkarsh.taskshaper.data.repository

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.utkarsh.taskshaper.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AutoBackupManager(
    private val context: Context,
    private val database: AppDatabase
) {
    val jsonBackupManager = JsonBackupManager(database)
    private val scope = CoroutineScope(Dispatchers.IO)

    /**
     * Checks if the database contains any user-created tasks, reminders, productivity entries, or streaks.
     */
    suspend fun hasAnyData(): Boolean {
        return try {
            val taskCount = database.taskDao().getAllTasks().size
            val remCount = database.reminderDao().getAllReminders().size
            val prodCount = database.productivityEntryDao().getAllEntries().size
            val streakCount = database.streakDao().getAllStreaks().size
            (taskCount + remCount + prodCount + streakCount) > 0
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Synchronously checks all persistent backup locations and auto-restores data if the database is currently empty.
     * This is invoked synchronously on Application.onCreate() to guarantee all data is loaded BEFORE any ViewModel
     * or Composable screen renders.
     */
    suspend fun autoRestoreIfEmptySync(): Boolean = withContext(Dispatchers.IO) {
        try {
            if (hasAnyData()) {
                Log.d(TAG, "Database already contains data; skipping auto-restore.")
                return@withContext false
            }

            Log.i(TAG, "Database is completely empty. Searching for persistent backup across storage locations...")

            // Candidate 1: Public Downloads folder (survives app re-install and APK updates)
            val publicJson = readFromPublicDownloads()
            if (!publicJson.isNullOrBlank() && isValidBackupJson(publicJson)) {
                val success = jsonBackupManager.importJson(publicJson)
                if (success) {
                    Log.i(TAG, "Successfully restored database from Public Downloads backup!")
                    return@withContext true
                }
            }

            // Candidate 2: App-specific external storage (survives in-place updates)
            context.getExternalFilesDir(null)?.let { dir ->
                val extFile = File(dir, BACKUP_FILE_NAME)
                if (extFile.exists() && extFile.length() > 0) {
                    val json = extFile.readText()
                    if (isValidBackupJson(json) && jsonBackupManager.importJson(json)) {
                        Log.i(TAG, "Successfully restored database from App-specific external storage!")
                        return@withContext true
                    }
                }
            }

            // Candidate 3: Internal private files directory
            val internalFile = File(context.filesDir, BACKUP_FILE_NAME)
            if (internalFile.exists() && internalFile.length() > 0) {
                val json = internalFile.readText()
                if (isValidBackupJson(json) && jsonBackupManager.importJson(json)) {
                    Log.i(TAG, "Successfully restored database from internal private storage!")
                    return@withContext true
                }
            }

            Log.i(TAG, "No valid persistent backup found; starting with a fresh database.")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed during auto-restore check", e)
        }
        false
    }

    /**
     * Asynchronous wrapper for autoRestoreIfEmptySync.
     */
    fun autoRestoreIfEmpty() {
        scope.launch {
            autoRestoreIfEmptySync()
        }
    }

    /**
     * Persists the current database snapshot to internal, external, and public Downloads directories.
     * Guarded to NEVER overwrite an existing backup if the current database is empty!
     */
    fun triggerAutoBackup() {
        scope.launch {
            saveBackupInternal()
        }
    }

    /**
     * Performs a synchronous backup save, returning true and a status message.
     */
    suspend fun saveBackupNow(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        saveBackupInternal()
    }

    private suspend fun saveBackupInternal(): Pair<Boolean, String> {
        try {
            if (!hasAnyData()) {
                Log.d(TAG, "Database has no records; skipping auto-backup to preserve existing backup files.")
                return false to "Database is empty; nothing to backup."
            }

            val json = jsonBackupManager.exportUnifiedJson()
            if (json.isBlank() || !isValidBackupJson(json)) {
                return false to "Export produced empty or invalid JSON."
            }

            var savedAtLeastOnce = false

            // 1. Internal private files
            try {
                val internalFile = File(context.filesDir, BACKUP_FILE_NAME)
                writeAtomically(internalFile, json)
                savedAtLeastOnce = true
            } catch (e: Exception) {
                Log.w(TAG, "Internal backup failed", e)
            }

            // 2. App-specific external storage
            try {
                context.getExternalFilesDir(null)?.let { dir ->
                    val extAppFile = File(dir, BACKUP_FILE_NAME)
                    writeAtomically(extAppFile, json)
                    savedAtLeastOnce = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "External app-specific backup failed", e)
            }

            // 3. Public Downloads folder (survives app uninstalls & updates)
            try {
                val publicSuccess = writeToPublicDownloads(json)
                if (publicSuccess) {
                    savedAtLeastOnce = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Public download backup failed", e)
            }

            return if (savedAtLeastOnce) {
                Log.i(TAG, "Persistent backup successfully saved across storage tiers.")
                true to "Backup saved to Download/$BACKUP_FILE_NAME"
            } else {
                false to "Failed to save backup to storage."
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Auto-backup failed", e)
            return false to (e.message ?: "Backup error")
        }
    }

    /**
     * Writes to public Downloads directory using direct file access and MediaStore fallback (API 29+).
     */
    private fun writeToPublicDownloads(content: String): Boolean {
        var written = false

        // Direct File method (works on pre-Android 10 and environments with legacy storage / Termux)
        val downloadPaths = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BACKUP_FILE_NAME),
            File("/sdcard/Download", BACKUP_FILE_NAME),
            File("/storage/emulated/0/Download", BACKUP_FILE_NAME)
        )

        for (targetFile in downloadPaths) {
            try {
                targetFile.parentFile?.mkdirs()
                writeAtomically(targetFile, content)
                written = true
                break
            } catch (_: Exception) {}
        }

        // MediaStore method for Android 10+ (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                val selectionArgs = arrayOf(BACKUP_FILE_NAME)
                var existingUri: Uri? = null

                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                        existingUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                    }
                }

                val targetUri = existingUri ?: run {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, BACKUP_FILE_NAME)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                }

                if (targetUri != null) {
                    resolver.openOutputStream(targetUri, "wt")?.use { stream ->
                        stream.write(content.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                    written = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore Downloads write attempt", e)
            }
        }

        return written
    }

    /**
     * Reads the backup JSON from public Downloads directory using direct file and MediaStore.
     */
    private fun readFromPublicDownloads(): String? {
        // Direct File method
        val candidateFiles = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BACKUP_FILE_NAME),
            File("/sdcard/Download", BACKUP_FILE_NAME),
            File("/storage/emulated/0/Download", BACKUP_FILE_NAME)
        )

        for (f in candidateFiles) {
            if (f.exists() && f.length() > 0) {
                try {
                    val text = f.readText()
                    if (isValidBackupJson(text)) return text
                } catch (_: Exception) {}
            }
        }

        // MediaStore method for Android 10+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                val selectionArgs = arrayOf(BACKUP_FILE_NAME)

                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                        val contentUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                        resolver.openInputStream(contentUri)?.use { stream ->
                            val text = stream.bufferedReader().readText()
                            if (isValidBackupJson(text)) return text
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore Downloads read attempt", e)
            }
        }

        return null
    }

    private fun writeAtomically(file: File, content: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            temp.writeText(content)
            if (temp.exists() && temp.length() > 0) {
                if (file.exists()) file.delete()
                temp.renameTo(file)
            }
        } catch (_: Exception) {
            file.writeText(content)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun isValidBackupJson(json: String): Boolean {
        val trimmed = json.trim()
        if (trimmed.length < 10) return false
        // Make sure it contains at least one of the core domain keys
        return (trimmed.contains("\"taskman\"") ||
                trimmed.contains("\"productivity_tracker\"") ||
                trimmed.contains("\"streaks\"") ||
                trimmed.contains("\"_reminders\""))
    }

    companion object {
        private const val TAG = "AutoBackupManager"
        const val BACKUP_FILE_NAME = "TaskShaper_Persistent_Backup.json"
    }
}
