package com.miui.home.model

internal const val LAPTOP = "laptop"
internal const val LAPTOP_APPS = "laptop_all_apps"
internal const val LAPTOP_CONTAINER = -104L
internal const val LAPTOP_SCREEN = 100
internal const val BEFORE_LAPTOP = "launcher_mode_before_laptop"

internal fun tabletGrid(landscape: Boolean, laptop: Boolean = false): Grid {
    val capacity = if (laptop) 13 else 9
    return if (landscape) Grid(6, 4, capacity) else Grid(4, 6, capacity)
}

// LayoutTransformRuleGridChanged reserves wide widgets, moves occupied 2x2 blocks
// as a unit, then walks the remaining slots (including empty ones) in reading order.
internal fun Workspace.rotateTablet(target: Grid, rtl: Boolean): Workspace {
    if (grid == target) return this
    if (grid.columns == target.columns && grid.rows == target.rows) return copy(grid = target).arrange()
    if (grid.columns != target.rows || grid.rows != target.columns ||
        minOf(grid.columns, grid.rows) != 4 || maxOf(grid.columns, grid.rows) != 6) return changeGrid(target)
    val placed = mutableMapOf<Long, Cell>()
    val columns = grid.columns
    val order = if (rtl) columns - 1 downTo 0 else 0 until columns
    val newOrder = if (rtl) target.columns - 1 downTo 0 else 0 until target.columns
    for ((page, cells) in items.filter { it.onDesktop }.groupBy { it.cell.screen }) {
        val source = BooleanArray(24)
        val result = BooleanArray(24)
        val bySlot = cells.associateBy { it.cell.y * columns + it.cell.x }
        val assigned = mutableMapOf<Int, Int>()
        fun copyBlock(x: Int, y: Int, dx: Int, dy: Int, width: Int) {
            for (row in 0..1) for (column in 0 until width) {
                val from = (y + row) * columns + x + column
                val to = (dy + row) * target.columns + dx + column
                source[from] = true
                result[to] = true
                assigned[from] = to
            }
        }
        val bands = cells.filter { it.spanX == 4 && it.cell.x == 0 && it.cell.y in listOf(0, 2) }
        for (wide in bands) copyBlock(0, wide.cell.y, 0, wide.cell.y, 4)
        val middle = bands.any { it.cell.y == 2 }
        for (index in 0 until 6) {
            val x = index * 2 % columns
            val y = index * 2 / columns * 2
            if (source[y * columns + x]) continue
            val occupied = cells.any {
                (it.isWidget || it.spanX > 1 || it.spanY > 1) && it.cell.x in x..x + 1 && it.cell.y in y..y + 1
            }
            if (!occupied) continue
            val slot = when {
                middle && columns == 4 && index == 4 -> 2
                middle && columns == 6 && index == 2 -> 4
                else -> index
            }
            copyBlock(x, y, slot * 2 % target.columns, slot * 2 / target.columns * 2, 2)
        }
        val free = ArrayDeque<Int>()
        for (y in 0 until target.rows) for (x in newOrder) {
            val index = y * target.columns + x
            if (!result[index]) free.addLast(index)
        }
        for (y in 0 until grid.rows) for (x in order) {
            val index = y * columns + x
            val dest = assigned[index] ?: free.removeFirst()
            val item = bySlot[index] ?: continue
            placed[item.id] = Cell(page, dest % target.columns, dest / target.columns)
        }
    }
    return copy(grid = target, items = items.map { item ->
        placed[item.id]?.let { item.copy(cell = it) } ?: item
    }).arrange()
}

internal data class LaptopAreas(val desktop: Workspace, val apps: Workspace)

private fun Workspace.allAppPages(): Workspace = copy(
    screenMetadata = screens.associateWith { ScreenMetadata(screenMetadata[it]?.title, LAPTOP_SCREEN) },
)

private fun List<Item>.withChildren(all: List<Item>): List<Item> {
    val parents = filter { it.isFolder || it.isStack }.mapTo(HashSet()) { it.id }
    return this + all.filter { it.cell.container in parents }
}

internal fun Workspace.laptopAreas(target: Grid, rtl: Boolean): LaptopAreas {
    val appPages = screens.filter { screenMetadata[it]?.type == LAPTOP_SCREEN }
    if (appPages.isEmpty() && items.none { it.cell.container == LAPTOP_CONTAINER }) {
        return migrateToLaptop(target, rtl)
    }
    val workPages = screens - appPages.toSet()
    val desktop = items.filter { it.onDesktop || it.inDock }.withChildren(items)
    val apps = items.filter { it.cell.container == LAPTOP_CONTAINER }.map {
        it.copy(cell = it.cell.copy(container = DESKTOP))
    }.withChildren(items)
    val pages = appPages.ifEmpty { apps.filter { it.onDesktop }.map { it.cell.screen }.distinct().ifEmpty { listOf(nextScreen) } }
    val workspace = workPages.ifEmpty { listOf(maxOf(nextScreen, pages.max() + 1)) }
    val home = defaultScreen.takeIf { it in workspace } ?: workspace.first()
    return LaptopAreas(
        Workspace(grid, workspace, desktop, home, screenMetadata.filterKeys { it in workspace })
            .arrange().rotateTablet(target, rtl),
        Workspace(grid, pages, apps, pages.first(), screenMetadata.filterKeys { it in pages })
            .arrange().rotateTablet(target, rtl).allAppPages(),
    )
}

private fun Workspace.migrateToLaptop(target: Grid, rtl: Boolean): LaptopAreas {
    val retained = items.filter {
        when (it.type) {
            ItemType.APP, ItemType.FOLDER, 3, ItemType.LARGE_FOLDER, ItemType.DENSE_FOLDER,
            ItemType.FOLDER_2X1_10, ItemType.FOLDER_2X1_18 -> true
            else -> false
        }
    }
    val normalized = retained.map { item ->
        when {
            item.isFolder -> item.copy(type = ItemType.FOLDER, spanX = 1, spanY = 1)
            item.isLargeIcon -> item.copy(spanX = 1, spanY = 1, attributes = item.attributes - "iconType")
            else -> item
        }
    }
    val dock = normalized.filter { it.inDock }.withChildren(normalized)
    val seen = mutableSetOf<Pair<Long, String>>()
    val icons = normalized.filter { it.onDesktop }.withChildren(normalized).filter { item ->
        item.type != ItemType.APP || item.intent == null || seen.add(item.profile to item.intent)
    }
    val pages = screens.filter { it != quickCallPage }.ifEmpty { listOf(1L) }
    val inventory = Workspace(grid, pages, icons).arrange().rotateTablet(target, rtl)
    val blank = maxOf(nextScreen, inventory.nextScreen)
    return LaptopAreas(Workspace(target, listOf(blank), dock).arrange(), inventory.packApps(rtl))
}

internal fun Workspace.packApps(rtl: Boolean): Workspace {
    val positions = mutableMapOf<Long, Cell>()
    for (page in screens) {
        val entries = items.filter { it.onDesktop && it.cell.screen == page }
        if (entries.any { it.spanX != 1 || it.spanY != 1 }) continue
        val sorted = entries.sortedWith(compareBy<Item> { it.cell.y }.thenBy { if (rtl) -it.cell.x else it.cell.x })
        for ((index, entry) in sorted.withIndex()) {
            val x = index % grid.columns
            positions[entry.id] = Cell(page, if (rtl) grid.columns - x - 1 else x, index / grid.columns)
        }
    }
    return copy(items = items.map { item ->
        positions[item.id]?.let { item.copy(cell = it) } ?: item
    }).allAppPages()
}

internal fun HomeState.tabletLayout(
    enabled: Boolean,
    target: Grid,
    rtl: Boolean,
    imported: () -> LaptopAreas? = { null },
): HomeState {
    if (simple) return this
    if (!enabled && !laptop) return copy(workspace = workspace.rotateTablet(target, rtl))
    val layouts = savedLayouts.toMutableMap()
    if (!enabled) {
        val mode = preferences[BEFORE_LAPTOP]?.takeIf { it == "drawer" || it == "desktop" } ?: "desktop"
        val previous = layouts.remove(mode) ?: layouts["desktop"] ?: Workspace(target)
        layouts[LAPTOP] = workspace
        return HomeState(previous.rotateTablet(target, rtl),
            preferences - BEFORE_LAPTOP + (Preference.MODE to mode), layouts)
    }
    val stored = if (laptop) workspace else layouts.remove(LAPTOP)
    val apps = layouts[LAPTOP_APPS]
    val source = if (stored == null || apps == null) imported() ?: workspace.laptopAreas(target, rtl) else null
    val inventory = apps ?: requireNotNull(source).apps
    layouts[LAPTOP_APPS] = inventory.rotateTablet(target, rtl).allAppPages()
    if (!laptop) layouts[mode] = workspace
    val options = if (laptop) preferences else preferences + (BEFORE_LAPTOP to mode) + (Preference.MODE to LAPTOP)
    val desktop = stored ?: requireNotNull(source).desktop
    return HomeState(desktop.rotateTablet(target, rtl), options, layouts)
}

internal fun HomeState.populateLaptop(catalog: Catalog, rtl: Boolean): HomeState {
    val apps = savedLayouts[LAPTOP_APPS] ?: return this
    val existing = apps.items.mapNotNullTo(HashSet()) { it.appKey() }
    val suppressed = catalog.hidden(this)
    val missing = catalog.entries.filter { it.key.key !in suppressed && existing.add(it.key) }
    if (missing.isEmpty()) return this
    var id = maxOf(workspace.nextId, apps.nextId, savedLayouts[LAPTOP]?.nextId ?: 1L)
    val items = missing.map { it.item(id++).copy(cell = Cell(apps.screens.first(), -1, -1)) }
    val filled = apps.copy(items = apps.items + items).arrange().packApps(rtl)
    return copy(savedLayouts = savedLayouts + (LAPTOP_APPS to filled))
}
