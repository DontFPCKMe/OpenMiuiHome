package com.miui.home.model.core

import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Bundle
import androidx.core.database.sqlite.transaction
import com.miui.home.model.DrawerCategories
import com.miui.home.provider.HomeProvider

open class CategoryProvider : HomeProvider() {
    protected open val status = false
    private val tables get() = if (status) setOf("table_app_state") else DrawerCategories.TABLES
    private val pending = ThreadLocal<MutableSet<String>>()
    private val database: SQLiteOpenHelper by lazy {
        if (!status) app.categories else object :
            SQLiteOpenHelper(app.createDeviceProtectedStorageContext(), "open_app_status.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE table_app_state (_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "package_name TEXT, class_name TEXT, click_time INTEGER NOT NULL DEFAULT 0, flag INTEGER)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
    }

    private inner class Target(uri: Uri, selection: String?, selectionArgs: Array<out String>?) {
        val table = uri.pathSegments.first()
        val where: String?
        val args: Array<out String>?

        init {
            require(table in tables && uri.pathSegments.size in 1..2)
            if (uri.pathSegments.size == 1) {
                where = selection
                args = selectionArgs
            } else {
                require(selection.isNullOrEmpty())
                where = "rowid=?"
                args = arrayOf(ContentUris.parseId(uri).toString())
            }
        }
    }

    private fun notifyTables(vararg names: String) {
        pending.get()?.let {
            it.addAll(names)
            return
        }
        if (status) {
            app.contentResolver.notifyChange(Uri.parse("content://${app.packageName}.launcher.status/table_app_state"), null)
        } else app.categories.changed(*names)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        require(trustedCaller())
        val target = Target(uri, selection, selectionArgs)
        return database.readableDatabase.query(target.table, projection, target.where, target.args,
            null, null, sortOrder).apply { setNotificationUri(app.contentResolver, uri) }
    }

    private fun SQLiteDatabase.insertRow(table: String, original: ContentValues): Long {
        val values = ContentValues(original)
        if (table == "category" && values.getAsLong("categoryId") == null) {
            values.put("categoryId", app.categories.nextId(this))
        }
        return insertOrThrow(table, null, values)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        require(trustedCaller())
        val table = uri.pathSegments.single()
        require(table in tables)
        val id = database.writableDatabase.transaction { insertRow(table, requireNotNull(values)) }
        notifyTables(table)
        return ContentUris.withAppendedId(uri, id)
    }

    override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int {
        require(trustedCaller())
        val table = uri.pathSegments.single()
        require(table in tables)
        database.writableDatabase.transaction { values.forEach { insertRow(table, it) } }
        if (values.isNotEmpty()) notifyTables(table)
        return values.size
    }

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        require(trustedCaller())
        val tables = mutableSetOf<String>()
        pending.set(tables)
        val results = try {
            database.writableDatabase.transaction { super.applyBatch(operations) }
        } finally {
            pending.remove()
        }
        if (tables.isNotEmpty()) notifyTables(*tables.toTypedArray())
        return results
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        require(trustedCaller())
        val target = Target(uri, selection, selectionArgs)
        val count = database.writableDatabase.update(target.table, values, target.where, target.args)
        if (count != 0) notifyTables(target.table)
        return count
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        require(trustedCaller())
        val target = Target(uri, selection, selectionArgs)
        val count = database.writableDatabase.delete(target.table, target.where, target.args)
        if (count != 0) notifyTables(target.table)
        return count
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (status || method != "update_default_app_category" || !trustedCaller()) return null
        val size = app.categories.refreshRepository(app.catalog.value)
        return Bundle().apply { putInt("count", size) }
    }
}
