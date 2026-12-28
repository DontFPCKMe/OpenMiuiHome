package com.miui.home.launcher.osmosis

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.WireFormat
import com.miui.home.model.*
import java.io.ByteArrayOutputStream

internal fun message(write: CodedOutputStream.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    val coded = CodedOutputStream.newInstance(bytes)
    coded.write()
    coded.flush()
    return bytes.toByteArray()
}

internal fun ByteArray.fields(read: CodedInputStream.(field: Int, wire: Int) -> Boolean) {
    val coded = CodedInputStream.newInstance(this)
    while (!coded.isAtEnd) {
        val tag = coded.readTag()
        if (tag == 0) break
        val handled = coded.read(WireFormat.getTagFieldNumber(tag), WireFormat.getTagWireType(tag))
        if (!handled) require(coded.skipField(tag))
    }
}

// Layout contains repeated screens (1) and hotseat items (2). LayoutItem
// serializes the row before the column, unlike the favorites table.
internal object LayoutTransfer {
    data class Entry(val cell: Cell, val packages: List<String>, val folder: String? = null)
    data class Transfer(val grid: Grid, val entries: List<Entry>)

    fun export(workspace: Workspace): ByteArray = message {
        val top = workspace.items.filter { it.cell.container < 0 }
        workspace.screens.forEach { page ->
            writeByteArray(1, message {
                writeInt32(1, page.toInt())
                writeInt32(2, workspace.grid.columns)
                writeInt32(3, workspace.grid.rows)
                for (item in top.filter { it.onDesktop && it.cell.screen == page }) {
                    encode(workspace, item)?.let { writeByteArray(4, it) }
                }
            })
        }
        top.filter(Item::inDock).sortedBy { it.cell.x }.forEach { item ->
            encode(workspace, item)?.let { writeByteArray(2, it) }
        }
    }

    private fun encode(layout: Workspace, item: Item): ByteArray? {
        val packages = when {
            item.isFolder -> layout.children(item.id).mapNotNull(Item::packageName)
            item.isWidget -> return null
            else -> listOfNotNull(item.packageName())
        }
        if (packages.isEmpty()) return null
        return message {
            writeInt32(1, item.id.toInt())
            writeInt32(2, item.cell.y)
            writeInt32(3, item.cell.x)
            if (item.isFolder) {
                writeByteArray(5, message {
                    writeString(1, item.title)
                    for (pkg in packages) writeByteArray(2, encodePackage(pkg))
                })
            } else writeByteArray(4, encodePackage(packages.first()))
        }
    }

    private fun encodePackage(name: String) = message {
        writeByteArray(1, message { writeString(1, name) })
    }

    fun parse(bytes: ByteArray): Transfer {
        val entries = mutableListOf<Entry>()
        var grid = Grid(4, 6)
        var page = 0L
        bytes.fields { field, wire ->
            when {
                field == 1 && wire == 2 -> {
                    page++
                    var columns = 4
                    var rows = 6
                    readByteArray().fields { index, type ->
                        when {
                            index == 2 && type == 0 -> columns = readInt32()
                            index == 3 && type == 0 -> rows = readInt32()
                            index == 4 && type == 2 -> decode(readByteArray(), page)?.let(entries::add)
                            else -> return@fields false
                        }
                        true
                    }
                    if (page == 1L) grid = Grid(columns.coerceIn(3, 8), rows.coerceIn(4, 12))
                }
                field == 2 && wire == 2 -> decode(readByteArray(), 0)?.let(entries::add)
                else -> return@fields false
            }
            require(entries.size <= 2000 && page <= 200)
            true
        }
        return Transfer(grid, entries)
    }

    private fun decode(bytes: ByteArray, page: Long): Entry? {
        val packages = mutableListOf<String>()
        var folder: String? = null
        var x = 0
        var y = 0
        bytes.fields { field, wire ->
            when {
                field == 2 && wire == 0 -> y = readInt32()
                field == 3 && wire == 0 -> x = readInt32()
                field == 4 && wire == 2 -> decodePackage(readByteArray())?.let(packages::add)
                field == 5 && wire == 2 -> {
                    folder = ""
                    readByteArray().fields { id, type ->
                        when {
                            id == 1 && type == 2 -> folder = readStringRequireUtf8().take(80)
                            id == 2 && type == 2 -> decodePackage(readByteArray())?.let(packages::add)
                            else -> return@fields false
                        }
                        require(packages.size <= 2000)
                        true
                    }
                }
                else -> return@fields false
            }
            true
        }
        if (packages.isEmpty()) return null
        val cell = if (page == 0L) Cell(0, x, 0, HOTSEAT) else Cell(page, x, y)
        return Entry(cell, packages, folder)
    }

    private fun decodePackage(bytes: ByteArray): String? {
        var pkg: String? = null
        bytes.fields { field, wire ->
            if (field != 1 || wire != 2) return@fields false
            readByteArray().fields inner@{ id, type ->
                if (id != 1 || type != 2) return@inner false
                pkg = readStringRequireUtf8().takeIf { it.isNotBlank() && it.length <= 255 }
                true
            }
            true
        }
        return pkg
    }

    fun apply(transfer: Transfer, previous: Workspace, catalog: Catalog): Workspace {
        val arranged = mutableListOf<Item>()
        val seen = mutableSetOf<AppKey>()
        var id = previous.nextId
        for (entry in transfer.entries) {
            val apps = entry.packages.mapNotNull(catalog::first).filter { seen.add(it.key) }
            if (apps.isEmpty()) continue
            if (entry.folder != null && apps.size > 1) {
                val folder = Item(id++, entry.folder, type = ItemType.FOLDER, cell = entry.cell)
                arranged += folder
                apps.forEachIndexed { i, app ->
                    arranged += app.item(id++).copy(cell = Cell(-1, i, 0, folder.id))
                }
            } else arranged += apps.first().item(id++).copy(cell = entry.cell)
        }
        if (arranged.isEmpty()) return previous
        val preserved = previous.items.filterNot { it.type == ItemType.APP && it.appKey() in seen }
        val pages = (1L..(arranged.maxOfOrNull { it.cell.screen } ?: 1L).coerceAtLeast(1L)).toList()
        val merged = (pages + previous.screens).distinct()
        return Workspace(transfer.grid, merged, arranged + preserved).arrange()
    }
}
