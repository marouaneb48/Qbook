package com.qbook.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private fun bookCount(size: Int) = if (size == 1) "1 book" else "$size books"

@Composable
internal fun LibrarySearch(query: String, hint: String, onChange: (String) -> Unit) {
    val fill = Color(0xFFEDEFE7)
    TextField(query, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        placeholder = { Text(hint, fontSize = 14.sp) },
        leadingIcon = { Glyph("search", color = Muted) },
        singleLine = true, shape = RoundedCornerShape(14.dp),
        colors = TextFieldDefaults.colors(focusedContainerColor = fill, unfocusedContainerColor = fill,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onChange("") },
                modifier = Modifier.semantics { contentDescription = "Clear search" }) { Glyph("close") }
        })
}

@Composable
internal fun LibraryTabs(tab: String, busy: Boolean, onImport: () -> Unit, switch: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Surface(shadowElevation = 2.dp, color = Paper) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((name, icon) in listOf("Series" to "series", "Library" to "book", "Saved" to "bookmark")) {
                val selected = name == tab
                val color = if (selected) Forest else Color(0xFF58675D)
                Column(Modifier.widthIn(min = 70.dp).clip(RoundedCornerShape(16.dp))
                    .selectable(selected, role = Role.Tab) { focus.clearFocus(); switch(name) }
                    .padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.width(58.dp).height(30.dp)
                        .background(if (selected) Color(0xFFDFEADB) else Color.Transparent, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center) { Glyph(icon, color = color) }
                    Text(name, color = color, fontSize = 12.sp, lineHeight = 18.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
            FilledTonalIconButton(onClick = onImport, enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "Import a book" }) { Glyph("plus") }
        }
    }
}

@Composable
internal fun SeriesOverview(
    library: LibrarySnapshot, repo: BookRepository, scroll: LazyGridState, query: String,
    search: (String) -> Unit, recent: Boolean, toggleSort: () -> Unit,
    modifier: Modifier, open: (BookSeries) -> Unit
) {
    val index = library.series
    val groups = remember(index, query, recent) {
        val matches = index.findGroups(query)
        if (!recent) matches else matches.sortedByDescending { series ->
            series.books.maxOf { library.positions[it.id]?.updated ?: 0L }
        }
    }
    val focus = LocalFocusManager.current
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 16.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Series", fontFamily = FontFamily.Serif, fontSize = 30.sp, lineHeight = 36.sp, color = Ink)
                val count = if (query.isBlank()) index.namedCount else groups.count { it.assigned }
                val total = remember(index, query) { index.findBooks(library.books, query).size }
                Text("$count series · " + bookCount(total), fontSize = 13.sp, color = Forest)
            }
            LibraryRefinementButton(repo)
            LibraryFolderButton(repo)
            DisplayTestButton()
            FilterChip(selected = !recent, onClick = {
                if (recent) { toggleSort(); scroll.requestScrollToItem(0) }
            }, label = { Text("A–Z", fontSize = 12.sp) })
            Spacer(Modifier.width(8.dp))
            FilterChip(selected = recent, onClick = {
                if (!recent) { toggleSort(); scroll.requestScrollToItem(0) }
            }, label = { Text("Recent", fontSize = 12.sp) })
        }
        LibrarySearch(query, "Search series, books or authors") {
            search(it)
            // Reset on the next measure, after the keyed results have changed.
            scroll.requestScrollToItem(0)
        }
        if (groups.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (library.books.isEmpty()) "Import a book to get started." else "No matching series or books.", color = Muted)
            }
        } else LazyVerticalGrid(columns = GridCells.Adaptive(310.dp), state = scroll,
            modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(groups, key = { it.key }) { group ->
                val matches = remember(group, query) { index.findBooks(group.books, query) }
                val reading = remember(group, library) {
                    group.books.count { (library.positions[it.id]?.updated ?: 0L) > 0L && (library.progress[it.id] ?: 0f) < .99f }
                }
                Surface(onClick = { focus.clearFocus(); open(group) }, shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFFFFEFA), shadowElevation = 1.dp) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 118.dp).padding(start = 14.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        SeriesCovers(matches, repo)
                        Column(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(group.name, fontSize = 16.sp, lineHeight = 21.sp, color = Ink, fontWeight = FontWeight.Medium)
                            if (!group.matchesName(query)) {
                                Text(matches.first().title, fontSize = 12.sp, lineHeight = 16.sp, color = Forest,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            val label = when {
                                matches.size < group.books.size -> matches.size.toString() + " of " + bookCount(group.books.size)
                                reading > 0 -> bookCount(group.books.size) + " · $reading in progress"
                                else -> bookCount(group.books.size)
                            }
                            Text(label, color = Forest, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                        Glyph("next", Modifier.size(16.dp), Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun SeriesCovers(books: List<Book>, repo: BookRepository) {
    Box(Modifier.size(76.dp, 88.dp).clearAndSetSemantics {}) {
        val count = minOf(3, books.size)
        val shape = RoundedCornerShape(2.dp, 5.dp, 5.dp, 2.dp)
        for (i in count - 1 downTo 0) {
            val x = when (count) { 1 -> 10; 2 -> i * 19; else -> i * 10 }
            key(books[i].id) {
                BookCover(books[i], repo, Modifier.offset(x.dp, (4 + 4 * (count - 1) - i * 4).dp)
                    .size(55.dp, 76.dp).shadow(3.dp, shape), compact = true)
            }
        }
    }
}

@Composable
internal fun SeriesHeading(group: BookSeries, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "All series" }) { Glyph("back") }
        Column(Modifier.weight(1f)) {
            Text(group.name, fontFamily = FontFamily.Serif, fontSize = 23.sp, lineHeight = 28.sp)
            Text(bookCount(group.books.size), fontSize = 13.sp, color = Forest)
        }
    }
}

@Composable
internal fun BookOptions(book: Book, repo:BookRepository, change: () -> Unit, remove: () -> Unit, storage: () -> Unit, view: (() -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    var refine by remember(book.id) { mutableStateOf(false) }
    if(refine)RefinementDialog(repo,book,{refine=false;storage()}){refine=false}
    Box {
        IconButton(onClick = { menu = true }, modifier = Modifier.size(if (view == null) 44.dp else 32.dp)
            .semantics { contentDescription = "Book options for " + book.title }) {
            Glyph("more", Modifier.size(if (view == null) 20.dp else 16.dp), Forest)
        }
        DropdownMenu(menu, { menu = false }) {
            if (view != null) DropdownMenuItem(text = { Text("View series") }, onClick = { menu = false; view() })
            if(REFINEMENT_ENABLED && book.id in repo.localPackages?.stamps.orEmpty())
                DropdownMenuItem(text = { Text("Book refinement") }, onClick = { menu = false; refine=true })
            DropdownMenuItem(text = { Text("Book storage") }, onClick = { menu = false; storage() })
            DropdownMenuItem(text = { Text("Change series") }, onClick = { menu = false; change() })
            DropdownMenuItem(text = { Text("Remove from library") }, onClick = { menu = false; remove() })
        }
    }
}

@Composable
internal fun SeriesBookRow(book: Book, repo: BookRepository, progress: Float, resume: Boolean,
                          open: () -> Unit, change: () -> Unit, remove: () -> Unit, storage: () -> Unit) {
    Surface(onClick = open, color = Color(0xFFFFFEFA), shadowElevation = 1.dp, shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BookCover(book, repo, Modifier.fillMaxWidth(.19f).aspectRatio(.70f)
                .shadow(3.dp, RoundedCornerShape(4.dp, 12.dp, 12.dp, 4.dp)).clearAndSetSemantics {})
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(book.title, fontFamily = FontFamily.Serif, fontSize = 20.sp, lineHeight = 26.sp, color = Ink)
                if (book.author.isNotBlank() && book.author != book.series) {
                    Text(book.author, Modifier.padding(top = 5.dp), color = Color(0xFF58675D), fontSize = 14.sp, lineHeight = 19.sp)
                }
                BookRepairBadge(book,repo)
                Spacer(Modifier.height(16.dp))
                val label = when {
                    progress >= .99f -> "Finished"
                    progress > 0f -> (if (resume) "Continue · " else "") + (progress * 100).roundToInt() + "% read"
                    else -> "Ready to read"
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Glyph(if (progress >= .99f) "check" else "book", Modifier.size(16.dp), Forest)
                    Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Forest)
                }
                if (progress > 0f && progress < .99f) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.padding(top = 6.dp)
                        .widthIn(max = 240.dp).fillMaxWidth().height(3.dp), color = Forest, trackColor = Color(0xFFDFE3D9))
                }
            }
            Box(Modifier.align(Alignment.Top)) { BookOptions(book, repo, change, remove, storage) }
        }
    }
}

@Composable
internal fun SeriesEditor(book: Book, library: LibrarySnapshot, dismiss: () -> Unit, save: (String?) -> Unit) {
    val index = library.series
    val current = index.groupFor(book)
    var name by rememberSaveable(book.id) { mutableStateOf(if (current.assigned) current.name else "") }
    val suggestions = remember(index, name) { index.suggestedNames(name) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Change series") }, text = {
        Column {
            Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Forest)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Select or type a series") }, trailingIcon = {
                    if (name.isNotEmpty()) IconButton(onClick = { name = "" },
                        modifier = Modifier.semantics { contentDescription = "Clear series" }) { Glyph("close") }
                })
            if (book.id in library.seriesOverrides) {
                TextButton(onClick = { save(null) }) { Text("Restore original series") }
            }
            if (name.isBlank()) Text("Save with a blank name to use No series.", Modifier.padding(top = 8.dp),
                fontSize = 12.sp, color = Forest)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                items(suggestions, key = { it }) { suggestion ->
                    Text(suggestion, Modifier.fillMaxWidth().clickable { name = suggestion }.padding(vertical = 12.dp),
                        fontSize = 14.sp, color = Ink)
                    HorizontalDivider()
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { save(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
