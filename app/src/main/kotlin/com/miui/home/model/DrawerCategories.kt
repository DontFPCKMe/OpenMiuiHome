package com.miui.home.model

import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.util.Log
import androidx.core.database.sqlite.transaction
import com.miui.home.R
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class DrawerCategory(val id: Int, val title: String, val members: Set<String>)

class DrawerCategories(private val context: Context) : SQLiteOpenHelper(context, "open_category.db", null, 2) {
    val revision = MutableStateFlow(0)
    private val titles get() = context.resources.getStringArray(R.array.drawer_category_names)
    private val packageCategories by lazy { readPackageCategories() }
    internal fun categoryId(packageName: String): Int? = packageCategories[packageName]
    private val factoryCategories get() = context.getDatabasePath("app_category_new.db")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE category (categoryId INTEGER PRIMARY KEY, categoryName TEXT, " +
            "categoryOrder INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE repository (packageName TEXT, categoryId INTEGER)")
        db.execSQL("CREATE TABLE favorites (componentKey TEXT, categoryId INTEGER, PRIMARY KEY(componentKey,categoryId))")
        createIndex(db)
        importCategories(db, TABLES)
        initializeDefaults(db)
    }

    private fun importCategories(db: SQLiteDatabase, tables: Set<String>) {
        val source = factoryCategories
        if (source.isFile) runCatching {
            SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                for (table in tables) {
                    old.query(table, null, null, null, null, null, null).use { cursor ->
                        val fields = ContentValues()
                        while (cursor.moveToNext()) {
                            fields.clear()
                            DatabaseUtils.cursorRowToContentValues(cursor, fields)
                            db.insertWithOnConflict(table, null, fields, SQLiteDatabase.CONFLICT_IGNORE)
                        }
                    }
                }
            }
        }.onFailure { Log.w("HomeCategories", "Cannot read original category database", it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createIndex(db)
            initializeDefaults(db)
        }
    }

    private fun createIndex(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE categorized (componentKey TEXT PRIMARY KEY)")
        db.execSQL("CREATE INDEX by_package ON repository(packageName)")
    }

    private fun initializeDefaults(db: SQLiteDatabase) {
        if (DatabaseUtils.queryNumEntries(db, "category") == 0L) {
            titles.indices.forEach { index ->
                db.execSQL("INSERT INTO category(categoryId,categoryOrder) VALUES(?,?)", arrayOf(index, index))
            }
        }
        db.execSQL("INSERT OR IGNORE INTO categorized SELECT DISTINCT componentKey FROM favorites")
    }

    // HyperOS ships a package classifier independently of the user's drawer database.
    private fun readPackageCategories(): Map<String, Int> {
        val locations = listOf("/product", "/system_ext", "/system")
        val image = locations.map { File(it, "priv-app/MiuiHome/MiuiHome.apk") }.firstOrNull { it.canRead() }
            ?: return emptyMap()
        return runCatching {
            ZipFile(image).use { archive ->
                val index = archive.getEntry("assets/flutter_assets/assets/raw/app_category.txt") ?: return emptyMap()
                archive.getInputStream(index).bufferedReader().useLines { lines ->
                    val categories = mutableMapOf<String, Int>()
                    for (line in lines) {
                        val id = line.substringAfter('\t').toIntOrNull() ?: continue
                        categories[line.substringBefore('\t')] = id
                    }
                    categories
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun category(entry: AppEntry): Int {
        return when (packageCategories[entry.packageName]) {
            1 -> 9
            2 -> 1
            3, 4, 8, 14 -> 8
            5, 10 -> 4
            6 -> 3
            7, 11 -> 5
            9 -> 6
            12 -> 11
            13, 27, 209 -> 2
            15 -> 7
            else -> when (entry.packageName) {
                "com.android.mms", "com.android.contacts", "com.android.incallui" -> 1
                "com.miui.player", "com.miui.video" -> 2
                "com.android.camera", "com.miui.gallery", "com.miui.mediaeditor" -> 3
                "com.xiaomi.market", "com.xiaomi.shop", "com.xiaomi.youpin" -> 6
                "com.xiaomi.gamecenter" -> 7
                "com.mi.health", "com.xiaomi.smarthome", "com.miui.weather2" -> 8
                "com.mipay.wallet" -> 9
                "com.android.thememanager", "com.miui.themestore" -> 10
                else -> when (entry.category) {
                    ApplicationInfo.CATEGORY_GAME -> 7
                    ApplicationInfo.CATEGORY_SOCIAL -> 1
                    ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> 2
                    ApplicationInfo.CATEGORY_IMAGE -> 3
                    ApplicationInfo.CATEGORY_NEWS -> 5
                    ApplicationInfo.CATEGORY_MAPS -> 8
                    ApplicationInfo.CATEGORY_PRODUCTIVITY -> 4
                    else -> if (entry.info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0) 4 else 0
                }
            }
        }
    }

    fun suggestFolder(entries: List<AppEntry>): String? {
        if (entries.size < 2) return null
        val ids = entries.map { category(it) }.distinct()
        return ids.singleOrNull()?.takeIf { it > 0 }?.let { titles.getOrNull(it) }
    }

    fun categories(catalog: Catalog): List<DrawerCategory> {
        val db = writableDatabase
        val titles = titles
        return db.transaction {
            val definitions = linkedMapOf<Int, String>()
            rawQuery("SELECT categoryId,categoryName FROM category WHERE categoryId>0 ORDER BY categoryOrder,categoryId", null)
                .use { rows ->
                    while (rows.moveToNext()) {
                        val id = rows.getInt(0)
                        val name = rows.getString(1)?.takeIf(String::isNotBlank) ?: titles.getOrNull(id) ?: continue
                        definitions[id] = name
                    }
                }
            val known = mutableSetOf<String>()
            rawQuery("SELECT componentKey FROM categorized", null).use { rows ->
                while (rows.moveToNext()) known += rows.getString(0)
            }
            val useSystemIndex = factoryCategories.isFile && DatabaseUtils.queryNumEntries(db, "repository") > 0
            for (entry in catalog.entries) {
                val key = entry.categoryKey
                if (!known.add(key)) continue
                val matches = mutableSetOf<Int>()
                rawQuery("SELECT categoryId FROM repository WHERE packageName=?", arrayOf(entry.packageName)).use { rows ->
                    while (rows.moveToNext()) matches += rows.getInt(0)
                }
                if (matches.isEmpty() && !useSystemIndex) {
                    val id = category(entry)
                    matches += id
                    execSQL("INSERT INTO repository(packageName,categoryId) VALUES(?,?)", arrayOf<Any>(entry.packageName, id))
                }
                for (id in matches.intersect(definitions.keys)) {
                    execSQL("INSERT OR IGNORE INTO favorites(componentKey,categoryId) VALUES(?,?)", arrayOf<Any>(key, id))
                }
                execSQL("INSERT INTO categorized(componentKey) VALUES(?)", arrayOf(key))
            }
            val members = mutableMapOf<Int, MutableSet<String>>()
            rawQuery("SELECT categoryId,componentKey FROM favorites", null).use { rows ->
                while (rows.moveToNext()) members.getOrPut(rows.getInt(0)) { mutableSetOf() }.add(rows.getString(1))
            }
            definitions.map { (id, name) -> DrawerCategory(id, name, members[id].orEmpty()) }
        }
    }

    fun nextId(db: SQLiteDatabase): Long =
        DatabaseUtils.longForQuery(db, "SELECT max(1000, coalesce(max(categoryId),0)+1) FROM category", null)

    fun save(category: DrawerCategory) {
        val title = category.title.trim()
        require(title.isNotEmpty() && title.length <= 32)
        writableDatabase.transaction {
            val id = if (category.id > 0) category.id.toLong() else nextId(this)
            val args = arrayOf(id.toString())
            val duplicate = DatabaseUtils.longForQuery(this,
                "SELECT count(*) FROM category WHERE categoryName=? COLLATE NOCASE AND categoryId!=?",
                arrayOf(title, id.toString()))
            require(duplicate == 0L)
            if (category.id > 0) {
                val name = ContentValues().apply { put("categoryName", title) }
                require(update("category", name, "categoryId=?", args) == 1)
            } else {
                execSQL("INSERT INTO category(categoryId,categoryName,categoryOrder) " +
                    "SELECT ?,?,coalesce(min(categoryOrder),1)-1 FROM category WHERE categoryId>0",
                    arrayOf<Any>(id, title))
            }
            delete("favorites", "categoryId=?", args)
            category.members.forEach { key ->
                execSQL("INSERT INTO favorites(componentKey,categoryId) VALUES(?,?)", arrayOf<Any>(key, id))
            }
        }
        changed("category", "favorites")
    }

    fun remove(id: Int) {
        require(id > 0)
        writableDatabase.transaction {
            delete("category", "categoryId=?", arrayOf(id.toString()))
            delete("favorites", "categoryId=?", arrayOf(id.toString()))
        }
        changed("category", "favorites")
    }

    fun reorder(ids: List<Int>) {
        writableDatabase.transaction {
            ids.forEachIndexed { index, id ->
                execSQL("UPDATE category SET categoryOrder=? WHERE categoryId=?", arrayOf(index + 1, id))
            }
        }
        changed("category")
    }

    fun backup(file: File) {
        require(!file.exists())
        writableDatabase.execSQL("VACUUM INTO ?", arrayOf(file.absolutePath))
    }

    fun restore(file: File, restoreWorkspace: () -> Unit) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { input ->
            require(input.isDatabaseIntegrityOk)
            val fields = linkedMapOf(
                "category" to arrayOf("categoryId", "categoryName", "categoryOrder"),
                "repository" to arrayOf("packageName", "categoryId"),
                "favorites" to arrayOf("componentKey", "categoryId"),
            )
            val hasIndex = DatabaseUtils.longForQuery(input,
                "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='categorized'", null) > 0L
            if (hasIndex) fields["categorized"] = arrayOf("componentKey")
            writableDatabase.transaction {
                delete("categorized", null, null)
                for ((table, columns) in fields) {
                    delete(table, null, null)
                    input.query(table, columns, null, null, null, null, null).use { cursor ->
                        val values = ContentValues()
                        while (cursor.moveToNext()) {
                            values.clear()
                            DatabaseUtils.cursorRowToContentValues(cursor, values)
                            insertOrThrow(table, null, values)
                        }
                    }
                }
                initializeDefaults(this)
                restoreWorkspace()
            }
        }
        changed(*TABLES.toTypedArray())
    }

    fun reset() {
        writableDatabase.transaction {
            for (table in TABLES) delete(table, null, null)
            delete("categorized", null, null)
            importCategories(this, setOf("repository"))
            initializeDefaults(this)
        }
        changed(*TABLES.toTypedArray())
    }

    fun refreshRepository(catalog: Catalog): Int {
        val entries = catalog.entries.distinctBy { it.packageName }
        writableDatabase.transaction {
            for (entry in entries) {
                delete("repository", "packageName=?", arrayOf(entry.packageName))
                execSQL("INSERT INTO repository(packageName,categoryId) VALUES(?,?)",
                    arrayOf<Any>(entry.packageName, category(entry)))
            }
        }
        changed("repository")
        return entries.size
    }

    fun changed(vararg tables: String) {
        revision.update { it + 1 }
        for (table in tables) {
            val uri = Uri.parse("content://${context.packageName}.launcher.category/$table")
            context.contentResolver.notifyChange(uri, null)
        }
    }

    companion object {
        val TABLES = setOf("category", "repository", "favorites")
    }
}
