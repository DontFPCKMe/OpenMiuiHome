package com.miui.home.launcher.cloudbackup

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import com.miui.home.launcher.backup.HomeArchive
import java.io.File
import java.nio.file.Files

class BackupRestoreHomeService : Service() {
    private val binder = object : IBackupRestoreHome.Stub() {
        override fun backupHome(): List<Bundle> {
            val descriptors = mutableListOf<ParcelFileDescriptor>()
            return try {
                withTemporaryDirectory { archive, directory ->
                    archive.write(directory, cloud = true)
                    directory.listFiles().orEmpty().filter { it.isFile && HomeArchive.supported(it.name) }.map { file ->
                        val stream = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        descriptors += stream
                        Bundle().apply {
                            putString("fileName", file.name)
                            putParcelable("parcelFileDescriptor", stream)
                        }
                    }
                }
            } catch (failure: Exception) {
                descriptors.forEach { it.close() }
                Log.w("HomeArchive", "Unable to export workspace", failure)
                emptyList()
            }
        }

        override fun restoreHome(files: MutableList<Uri>?, resources: MutableList<Uri>?): Boolean {
            if (files.isNullOrEmpty()) return false
            return runCatching {
                withTemporaryDirectory { archive, directory ->
                    for (uri in files) archive.accept(directory, uri, files.size == 1)
                    for (uri in resources.orEmpty()) archive.accept(directory, uri, single = false, icon = true)
                    archive.restore(directory)
                }
            }.onFailure { Log.w("HomeArchive", "Unable to restore workspace", it) }.getOrDefault(false)
        }
    }

    private fun <T> withTemporaryDirectory(operation: (HomeArchive, File) -> T): T {
        val token = Binder.clearCallingIdentity()
        return try {
            val directory = Files.createTempDirectory(cacheDir.toPath(), "workspace-").toFile()
            try {
                HomeArchive(this).use { operation(it, directory) }
            } finally {
                directory.deleteRecursively()
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun onBind(intent: Intent) = binder.asBinder()
}
