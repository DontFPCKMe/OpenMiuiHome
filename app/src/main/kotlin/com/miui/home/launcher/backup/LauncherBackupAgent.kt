package com.miui.home.launcher.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import java.io.File

class LauncherBackupAgent : BackupAgent() {
    private val directory get() = File(createDeviceProtectedStorageContext().filesDir, "open_home_backup")

    private fun snapshot(emit: (File) -> Unit) {
        val work = directory
        work.deleteRecursively()
        try {
            HomeArchive(this).use { it.write(work, cloud = false) }
            work.listFiles().orEmpty().filter { it.isFile && HomeArchive.supported(it.name) }.forEach(emit)
        } finally {
            work.deleteRecursively()
        }
    }

    override fun onFullBackup(data: FullBackupDataOutput) {
        snapshot { fullBackupFile(it, data) }
    }

    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput, newState: ParcelFileDescriptor?) {
        val buffer = ByteArray(32768)
        snapshot { file ->
            require(file.length() in 1..HomeArchive.MAX_FILE_BYTES)
            data.writeEntityHeader(file.name, file.length().toInt())
            file.inputStream().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    data.writeEntityData(buffer, count)
                }
            }
        }
    }

    override fun onRestore(data: BackupDataInput, appVersionCode: Int, newState: ParcelFileDescriptor?) {
        val work = directory
        work.deleteRecursively()
        check(work.mkdirs())
        val buffer = ByteArray(32768)
        while (data.readNextHeader()) {
            if (!HomeArchive.supported(data.key) || data.dataSize.toLong() !in 1..HomeArchive.MAX_FILE_BYTES) {
                data.skipEntityData()
                continue
            }
            File(work, data.key).outputStream().use { output ->
                var remaining = data.dataSize
                while (remaining > 0) {
                    val count = data.readEntityData(buffer, 0, minOf(buffer.size, remaining))
                    check(count > 0)
                    output.write(buffer, 0, count)
                    remaining -= count
                }
            }
        }
    }

    override fun onRestoreFinished() {
        val work = directory
        val legacy = File(createDeviceProtectedStorageContext().filesDir, HomeArchive.SNAPSHOT)
        if (legacy.isFile && !File(work, HomeArchive.SNAPSHOT).exists()) {
            work.mkdirs()
            legacy.copyTo(File(work, HomeArchive.SNAPSHOT))
        }
        if (!work.exists()) return
        try {
            HomeArchive(this).use { if (it.restore(work)) legacy.delete() }
        } finally {
            work.deleteRecursively()
        }
    }
}
