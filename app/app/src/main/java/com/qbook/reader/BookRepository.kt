package com.qbook.reader

import androidx.core.content.edit

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Package paths are always confined to a single book, including URL-decoded EPUB references. */
object BookPaths {
    fun resolve(root: File, name: String): File {
        require(!name.contains('\\') && !name.contains('\u0000')) { "Invalid book path" }
        val file = File(root, name).canonicalFile
        require(file.toPath().startsWith(root.canonicalFile.toPath()) && file != root.canonicalFile) { "Book path escapes its folder" }
        return file
    }
    fun reference(base: String, href: String): String {
        val uri = URI(base).resolve(href)
        require(uri.scheme == null && uri.authority == null) { "External book resource is unsupported" }
        return uri.path.removePrefix("/")
    }
    fun unzip(input: InputStream, root: File) {
        var total = 0L
        var entries = 0
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 10000) { "This book contains too many files" }
                val file = resolve(root, entry.name)
                if (entry.isDirectory) file.mkdirs() else {
                    require(!file.exists()) { "Duplicate file in book archive" }
                    file.parentFile?.mkdirs()
                    file.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var perFile = 0L
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            perFile += n; total += n
                            require(perFile <= 32L * 1024 * 1024 && total <= 160L * 1024 * 1024) { "Book is too large (160 MB unpacked maximum)" }
                            output.write(buffer, 0, n)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }
}

class BookRepository(private val context: Context) {
    companion object {
        // Activity recreation can leave the previous IO install running.
        // All repository instances must finish one install before starting another.
        private val bundledInstallLock = Any()
    }
    val root = File(context.filesDir, "books").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    private val assignments = context.getSharedPreferences("book_series", Context.MODE_PRIVATE)
    private val cache = WeightedCache<String,Document>(3,12L*1024*1024) { doc ->
        2L*(doc.units.values.sumOf{it.markdown.length.toLong()+it.title.length}+doc.notes.values.sumOf{it.length.toLong()})+doc.units.size*256L
    }
    private val searches = WeightedCache<String,List<SearchEntry>>(2,8L*1024*1024) { rows -> rows.sumOf{2L*(it.text.length+it.label.length)+128} }
    private val catalog by lazy { context.assets.open("library/catalog.json").bufferedReader().use{JSONArray(it.readText()).objects()}.associateBy{it.getString("id")} }
    fun folder(book: Book) = BookPaths.resolve(root, book.id)
    // Inspect only this title. Loading it can install a bundled book or update
    // its navigation files, which a read-only storage page must never do.
    private val additional get()=localPackages?.extension?.rows.orEmpty()
    private fun isScience(id:String)=catalog[id]?.optBoolean("science")==true || id in additional
    internal fun storage(book:Book)=measureBookStorage(context,book,catalog[book.id] ?: additional[book.id]?.metadata(),folder(book))
    internal val localPackages by lazy {
        if(context.assets.list("library").orEmpty().contains("packages.txt"))LocalPackages.open(context) else null
    }
    internal fun <T> storageOperation(block:()->T):T=synchronized(bundledInstallLock){block()}
    internal fun invalidateEdition(id:String){
        cache.remove(id)
        searches.remove(id)
    }
    private val logoPreferences by lazy{context.getSharedPreferences(LOGO_PREFS,Context.MODE_PRIVATE)}
    internal fun scienceSource(book:Book):Document=rawScience(book).also{
        it.science?.applyLogos(logoChoices(logoPreferences.getString(book.id,null)))
    }
    internal fun logoImage(book:Book,path:String,hash:String):ByteArray {
        require(path.matches(Regex("""assets/\d{6}-[a-f0-9]{16}\.(avif|webp|jpg)""")))
        val external=localPackages?.external(book.id)
        val data=if(external==null)scienceSource(book).science!!.image(path)
            else external.archive(context.assets).bytes(path)
        check(data.libraryDigest()==hash)
        return data
    }
    private fun rawScience(book:Book):Document{
        check(isScience(book.id))
        val packages=localPackages
        packages?.external(book.id)?.let{return ScienceBook(it.archive(context.assets)).document(book)}
        val source=SampleZip.bundled(context.assets,book.id)
        val file=packages?.file(book.id)
        val frozen=packages?.finalInfo(book.id)!=null
        val useLocal=packages?.slim==true || frozen
        if(useLocal && file?.isFile!=true)error("Choose Library folder to reconnect Qbook, or prepare the library with Setup.")
        return ScienceBook(if(useLocal)source.local(checkNotNull(file),frozen) else source).document(book)
    }
    private val repairs by lazy { BookRepairs.get(context) }
    internal val repairCounts get()=repairs.counts

    fun initialize(): List<Book> = synchronized(bundledInstallLock) {
        if(localPackages?.slim==true)PortableLibrary.get(context)
        repairs.initialize()
        // Bridge the legacy starter flag so explicit removals remain respected.
        if (prefs.getBoolean("starterInstalled", false)) {
            prefs.edit().putBoolean("bundled-installed-starter-book", true).apply()
        }
        val added=prefs.edit()
        catalog.keys.filterNot{prefs.contains("catalog-added-$it")}.forEach{added.putLong("catalog-added-$it",System.currentTimeMillis())}
        added.apply()
        library()
    }
    private fun installBundled(id: String, asset: String, revision: Int) {
        val key = "bundled-installed-$id"
        val revisionKey = "bundled-revision-$id"
        val existingMetadata = File(root, "$id/metadata.json")
        // Respect an explicit library removal, but refresh books still installed.
        if (prefs.getBoolean(key, false) && !existingMetadata.exists()) return
        if (prefs.getInt(revisionKey, 0) >= revision) return
        val stage = File(context.cacheDir, "bundled-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            context.assets.open("books/$asset").use { BookPaths.unzip(it, stage) }
            val prepared = parseStructured(stage,id)
            val book = prepared.book.copy(added=if(existingMetadata.exists())Book.from(JSONObject(existingMetadata.readText())).added
                else prefs.getLong("catalog-added-$id",prepared.book.added))
            val dest = folder(book)
            if (existingMetadata.exists()) {
                val existing = Book.from(JSONObject(existingMetadata.readText()))
                // New illustrations have content-based names. Install missing resources
                // before switching manifests so an interrupted update can be retried.
                File(stage,"assets").walkTopDown().filter { it.isFile }.forEach { resource ->
                    val target = BookPaths.resolve(dest, resource.relativeTo(stage).invariantSeparatorsPath)
                    if (!target.exists()) {
                        target.parentFile?.mkdirs()
                        val pending = File(target.parentFile, "${target.name}.new")
                        resource.copyTo(pending, overwrite=true)
                        java.nio.file.Files.move(pending.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    }
                }
                // Install the cover before publishing metadata that references it.
                book.cover?.let { cover ->
                    val target = BookPaths.resolve(dest, cover)
                    target.parentFile?.mkdirs()
                    val pending = File(target.parentFile, "${target.name}.new")
                    BookPaths.resolve(stage, cover).copyTo(pending, overwrite = true)
                    java.nio.file.Files.move(pending.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                }
                val replacement = File(dest, "book.json.new")
                File(stage, "book.json").copyTo(replacement, overwrite = true)
                java.nio.file.Files.move(replacement.toPath(), File(dest, "book.json").toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                existingMetadata.writeText(book.copy(added = existing.added).json().toString())
                cache.remove(id);searches.remove(id)
                if (id in setOf("epi-python", "advances-financial-machine-learning",
                    "ace-data-science-interview", "quant-interviews", "practical-quant-finance",
                    "joshi-quant-interviews", "starter-book")) {
                    // Reclaim replaced scans after publishing the new manifest. SVG names
                    // include their content hash so later revisions can safely replace them.
                    val svgStems = File(stage,"assets").listFiles().orEmpty()
                        .filter { it.extension == "svg" }
                        .map { it.nameWithoutExtension.substringBeforeLast('-') }.toSet()
                    val ownedSvg = Regex("[a-zA-Z0-9-]+-[a-f0-9]{12}\\.svg")
                    File(dest,"assets").listFiles().orEmpty().filter {
                        it.isFile && !File(stage,"assets/${it.name}").exists() &&
                            ((it.extension in setOf("png", "webp", "jpeg", "jpg") && it.nameWithoutExtension in svgStems) ||
                             (it.extension == "png" && File(stage,"assets/${it.nameWithoutExtension}.webp").exists()) ||
                             (ownedSvg.matches(it.name) && it.nameWithoutExtension.substringBeforeLast('-') in svgStems))
                    }.forEach { check(it.delete()) { "Could not retire replaced bundled image" } }
                }
                if (id == "ace-data-science-interview") {
                    // Retire only the redundant technical source panels after
                    // their transcriptions and updated manifest are installed.
                    val sourceCrop = Regex("source-p\\d{3}-b\\d{2}(?:-[a-f0-9]{12})?\\.(?:png|svg)")
                    File(dest,"assets").listFiles().orEmpty().filter {
                        it.isFile && sourceCrop.matches(it.name) && !File(stage,"assets/${it.name}").exists()
                    }.forEach { check(it.delete()) { "Could not retire transcribed source crop" } }
                }
                if (id == "casecoach") {
                    // This bundled book owns its content-hashed illustrations. Remove
                    // obsolete versions only after the new manifest is safe to read.
                    val owned = Regex("(?:[a-f0-9]{24}\\.webp|fragment-[a-f0-9]{20}\\.png|(?:panel|drawing|tree)-[a-f0-9]{20}\\.svg|figure-[a-f0-9]{18}\\.svg)")
                    File(dest,"assets").listFiles().orEmpty().filter {
                        it.isFile && owned.matches(it.name) && !File(stage,"assets/${it.name}").exists()
                    }.forEach { check(it.delete()) { "Could not retire old exhibit" } }
                }
            } else {
                try {
                    stage.copyRecursively(dest, overwrite = true)
                    File(dest, "metadata.json").writeText(book.json().toString())
                } catch (e: Exception) { dest.deleteRecursively(); throw e }
            }
            prefs.edit().putBoolean(key, true).putInt(revisionKey, revision).apply()
            cache.put(id,withEdits(prepared.copy(book=book)))
        } finally { stage.deleteRecursively() }
    }
    fun library(): List<Book> {
        val installed=root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull {
        runCatching { Book.from(JSONObject(File(it, "metadata.json").readText())) }.getOrNull()
        }.associateBy{it.id}.toMutableMap()
        catalog.forEach { (id,row) ->
            val removed=prefs.getBoolean("bundled-removed-$id",false) ||
                (prefs.getBoolean("bundled-installed-$id",false) && id !in installed)
            if(!removed)installed[id]=Book.from(row).copy(added=installed[id]?.added ?: prefs.getLong("catalog-added-$id",0))
        }
        if(additional.isNotEmpty() && PortableLibrary.get(context).linked){
            for((id,entry) in additional)if(!prefs.getBoolean("bundled-removed-$id",false))installed[id]=entry.book
        }
        val times=installed.values.associate{it.id to maxOf(position(it.id).updated,it.added)}
        return installed.values.sortedByDescending { times.getValue(it.id) }
    }

    fun snapshot(books:List<Book> = library()):LibrarySnapshot {
        val positions=books.associate{it.id to position(it.id)}
        val progress=books.associate { book ->
            val p=positions.getValue(book.id)
            book.id to if(p.updated==0L)0f else if(isScience(book.id))
                prefs.getFloat("science-progress-"+book.id,0f)
            else runCatching {
                val navigation=catalog[book.id]?.getJSONObject("navigation") ?: run {
                    val file=File(folder(book),"navigation.json")
                    if(file.exists())JSONObject(file.readText()) else BookNavigation.from(load(book)).json()
                }
                BookNavigation.from(navigation).progress(p)
            }.getOrDefault(0f)
        }
        return LibrarySnapshot(books,positions,progress,seriesOverrides())
    }

    private fun seriesOverrides() = assignments.all.mapNotNull { (id, value) ->
        (value as? String)?.let { id to it }
    }.toMap()

    // Null restores the publisher's name. An empty value deliberately leaves a book unassigned.
    fun setSeries(library: LibrarySnapshot, book: Book, name: String?): LibrarySnapshot {
        val chosen = name?.let(library.series::canonicalName)
        assignments.edit { putString(book.id, chosen?.takeUnless { it == cleanSeries(book.series) }) }
        return library.copy(seriesOverrides = seriesOverrides())
    }

    fun coverBytes(book:Book):ByteArray? {
        additional[book.id]?.let{entry->
            val source=checkNotNull(localPackages?.external(book.id))
            return checkNotNull(source.extension).bytes(source.tree,entry.cover)
        }
        val thumbnail=catalog[book.id]?.optString("thumbnail")?.takeUnless{it.isBlank() || it=="null"}
        return if(thumbnail!=null)context.assets.open(thumbnail).use{it.readBytes()}
        else book.cover?.let{BookPaths.resolve(folder(book),it).readBytes()}
    }

    suspend fun search(doc:Document,query:String):List<SearchHit> {
        val entries=searches[doc.book.id] ?: buildSearchIndex(doc){BookPaths.resolve(folder(doc.book),it.path).readText()}
            .also{searches.put(doc.book.id,it)}
        return searchIndex(entries,query)
    }

    fun import(uri: Uri): Book {
        var name = "Imported book"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        val stage = File(context.cacheDir, "import-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(context.cacheDir, "source-${UUID.randomUUID()}")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                source.outputStream().use { output ->
                    val buf = ByteArray(8192); var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n; require(total <= 80L * 1024 * 1024) { "Please choose a book smaller than 80 MB" }
                        digest.update(buf, 0, n); output.write(buf, 0, n)
                    }
                }
            } ?: error("This file cannot be opened")
            val id = "book-" + digest.digest().take(12).joinToString("") { "%02x".format(it) }
            val existing = File(root, "$id/metadata.json")
            if (existing.exists()) return Book.from(JSONObject(existing.readText()))
            val extension = name.substringAfterLast('.', "").lowercase()
            val book = if (extension in listOf("txt", "md")) {
                require(source.length() <= 8L * 1024 * 1024) { "Text books must be smaller than 8 MB" }
                File(stage,"text.md").writeText(source.readText())
                Book(id, name.substringBeforeLast('.'), "Unknown author", if(extension == "md") "Markdown" else "Text", chapterCount = 1)
            } else {
                source.inputStream().use { BookPaths.unzip(it, stage) }
                when {
                    File(stage, "book.json").exists() -> parseStructured(stage, id).book
                    File(stage, "META-INF/container.xml").exists() -> parseEpub(stage, id).book
                    else -> error("Choose an EPUB, a Qbook package, Markdown, or plain text file")
                }
            }
            val dest = folder(book)
            require(!dest.exists()) { "This book is already in the library" }
            try {
                stage.copyRecursively(dest, overwrite = false)
                File(dest, "metadata.json").writeText(book.json().toString())
            } catch(e: Exception) { dest.deleteRecursively(); throw e }
            return book
        } finally { stage.deleteRecursively(); source.delete() }
    }

    private fun editFile(book:Book)=AtomicFile(BookPaths.resolve(File(context.filesDir,"page-edits"),book.id+".json"))

    private fun withEdits(doc:Document):Document {
        if(doc.readingPages.isNotEmpty()) {
            val saved=try { editFile(doc.book).openRead().bufferedReader().use { it.readText() } }
                catch(_:java.io.FileNotFoundException){null}
            if(saved!=null)runCatching { doc.edits.load(doc,JSONObject(saved)) }
            repairs.attach(doc)
            runCatching{repairs.loadLayout(doc)}
        }
        return doc
    }

    internal fun organize(doc:Document,plan:LayoutPlan,version:Int,active:()->Unit)=synchronized(bundledInstallLock){
        require(doc.layout==null && doc.edits.navigationVersion.value==version)
        repairs.setLayout(doc,plan,active)
        searches.remove(doc.book.id)
        cache.put(doc.book.id,doc)
    }
    internal fun undoOrganization(doc:Document)=synchronized(bundledInstallLock){
        repairs.undoLayout(doc)
        searches.remove(doc.book.id)
        cache.put(doc.book.id,doc)
    }
    internal fun beginRepairs(doc:Document)=synchronized(bundledInstallLock) {
        require(doc.layout==null)
        checkNotNull(repairs.attach(doc,true))
    }
    internal fun recordRepair(doc:Document,page:ReadingPage,result:PageResult,values:Map<String,String>?)=synchronized(bundledInstallLock){
        check(doc.science?.compact!=true)
        check(doc.edits.stored?.status(page.id)?.done!=true)
        if(values!=null)require(PageImprovement(doc,page).valid(values))
        if(values!=null)repairs.clearLayout(doc)
        val count=repairs.write(doc,page,result,values)
        if(result==PageResult.EDITED){
            searches.remove(doc.book.id)
            cache.put(doc.book.id,doc)
            doc.edits.autoSaved.tryEmit(page.id)
        }
        count
    }

    fun savePage(doc:Document,page:ReadingPage,correction:Map<String,String>?) = synchronized(bundledInstallLock) {
        check(doc.science?.compact!=true)
        require(doc.layout==null)
        require(page in doc.readingPages)
        repairs.clearLayout(doc)
        val request=PageImprovement(doc,page)
        if(doc.edits.stored!=null && !doc.edits.local(page)){
            if(correction!=null)require(request.valid(correction))
            repairs.write(doc,page,if(correction==null)null else PageResult.EDITED,correction)
            searches.remove(doc.book.id)
            cache.put(doc.book.id,doc)
            return@synchronized
        }
        val target=editFile(doc.book)
        val data=try { target.openRead().bufferedReader().use { JSONObject(it.readText()) } }
            catch(_:java.io.FileNotFoundException){JSONObject()}
        if(correction==null)data.remove(page.id) else {
            require(request.valid(correction))
            data.put(page.id,JSONObject().put("source",request.fingerprint).put("text",JSONObject(correction)))
        }
        val output=target.startWrite()
        try {
            output.write(data.toString().toByteArray())
            target.finishWrite(output)
        } catch(e:Exception) {
            target.failWrite(output)
            throw e
        }
        doc.edits.replace(page,correction)
        PortableLibrary.changed(doc.book.id)
        if(doc.edits.stored!=null)repairs.write(doc,page,if(correction==null)null else PageResult.KEPT,null)
        searches.remove(doc.book.id)
        cache.put(doc.book.id,doc)
    }

    fun load(book: Book): Document = synchronized(bundledInstallLock) {
        if(isScience(book.id)) {
            cache[book.id]?.let{return@synchronized it}
            val source=scienceSource(book)
            val doc=if(source.science?.compact==true)source.also{repairs.loadLayout(it)} else withEdits(source)
            cache.put(book.id,doc)
            return@synchronized doc
        }
        catalog[book.id]?.let{installBundled(book.id,it.getString("asset"),it.getInt("revision"))}
        cache[book.id]?.let{return@synchronized it}
        val doc=when(book.format) {
            "Qbook" -> parseStructured(folder(book), book.id).copy(book = book)
            "EPUB" -> parseEpub(folder(book), book.id).copy(book = book)
            else -> Document(book, listOf(Chapter("text", book.title, "text.md")))
        }
        if(book.id !in catalog)File(folder(book),"navigation.json").writeText(BookNavigation.from(doc).json().toString())
        withEdits(doc)
        cache.put(book.id,doc)
        doc
    }

    private fun parseStructured(dir: File, id: String): Document {
        val j = JSONObject(File(dir,"book.json").readText())
        require(j.getInt("schemaVersion") == 1) { "Unsupported Qbook version" }
        val rows = j.getJSONArray("units").objects()
        val units = rows.associate { u ->
            val kind = u.optString("kind", "prose")
            val number = u.optString("number")
            val title = u.optString("title").takeIf { it.isNotBlank() }
                ?: if(kind == "question" || kind == "answer") "${kind.replaceFirstChar { it.uppercase() }} $number" else ""
            val answer = u.optString("answerId").takeUnless { it.isBlank() || it == "null" }
            val item = UnitContent(u.getString("id"), title, u.getString("sectionId"), u.getString("markdown"),
                kind, answer, u.optJSONArray("footnoteIds")?.strings().orEmpty(), u.optJSONArray("contextIds")?.strings().orEmpty())
            item.id to item
        }
        require(units.size == rows.size) { "Duplicate content identifiers" }
        val order = j.getJSONArray("readingOrder").strings()
        require(order.isNotEmpty() && order.toSet() == units.keys && order.size == units.size) { "Invalid reading order" }
        val questions = (j.optJSONArray("pageOrder") ?: j.optJSONArray("questionOrder"))?.strings().orEmpty()
        require(questions.distinct().size == questions.size && questions.all { units[it]?.kind in listOf("question", "case") }) { "Invalid page order" }
        require(units.values.all { it.answerId == null || units[it.answerId]?.kind == "answer" }) { "Invalid answer link" }
        require(units.values.all { u -> u.contextIds.all { it != u.id && units[it]?.kind in listOf("prose", "question", "case") } }) { "Invalid question context" }
        val chapters = j.getJSONArray("sections").objects().map { s ->
            val section = s.getString("id")
            val ids = order.filter { units[it]?.section == section }
            val heading = ids.firstOrNull()?.let { units[it]?.markdown }?.lineSequence()
                ?.filter { it.startsWith('#') }?.map { it.trimStart('#', ' ') }?.toList().orEmpty()
            val title = if(heading.size > 1 && s.getString("title").startsWith("Chapter")) "${s.getString("title")} · ${heading[1]}" else s.getString("title")
            val subsections = s.optJSONArray("subsections")?.objects().orEmpty().map { row ->
                val first = row.getString("firstQuestion")
                require(first in questions && units[first]?.section == section) { "Invalid subsection target" }
                ChapterSection(row.getString("title"), first)
            }
            Chapter(section, title, unitIds = ids, subsections = subsections)
        }.filter { it.unitIds.isNotEmpty() }
        require(chapters.flatMap { it.unitIds }.toSet() == units.keys) { "Some content has no chapter" }
        val pages=j.optJSONArray("readingPages")?.objects()?.map { row ->
            val ids=row.getJSONArray("unitIds").strings()
            val chapterId=row.getString("sectionId")
            require(ids.isNotEmpty() && ids.all{units[it]?.section==chapterId}) { "Invalid reading page content" }
            ReadingPage(row.getString("id"),row.getString("title"),chapterId,ids)
        }.orEmpty()
        if(pages.isNotEmpty()) {
            require(pages.map{it.id}.distinct().size==pages.size) { "Duplicate reading page identifiers" }
            require(pages.flatMap{it.unitIds}==order) { "Reading pages must partition the reading order" }
        }
        val notes = j.optJSONArray("footnotes")?.objects()?.associate { it.getString("id") to "${it.getString("number")}. ${it.getString("markdown")}" }.orEmpty()
        require(units.values.all { notes.keys.containsAll(it.noteIds) }) { "Invalid footnote link" }
        val cover = j.optString("cover").takeIf { it.isNotBlank() && it != "null" }
        require(cover == null || BookPaths.resolve(dir, cover).isFile) { "Book cover is missing" }
        val equations=j.optJSONArray("equations")?.objects()?.map { row ->
            EquationReference(row.getString("id"),row.getString("number"),row.getString("unitId"))
        }.orEmpty()
        require(equations.map{it.id}.distinct().size==equations.size && equations.all{
            it.id.matches(Regex("eq-[A-Za-z0-9-]+")) && it.unitId in units
        }) { "Invalid equation reference" }
        val images=BookImages(dir)
        val seenNotes=hashSetOf<String>()
        for(key in order){
            val unit=units.getValue(key)
            images.markdown(unit.markdown,key)
            unit.noteIds.filter{seenNotes.add(it)}.forEach{images.markdown(notes.getValue(it),key)}
        }
        return Document(Book(id, j.getString("title"), j.optString("author", "Unknown author"), "Qbook", cover = cover,
            chapterCount = chapters.size, questionCount = questions.size, series = (j.opt("series") as? String).orEmpty().trim()), chapters, units, questions, notes,
            defaultQuestionMode = j.optString("defaultReadingMode") != "book", readingPages=pages, equations=equations.associateBy{it.id},
            imagePaths=images.paths(),imageOwners=images.owners())
    }

    private fun parseEpub(dir: File, id: String): Document {
        require(!File(dir,"META-INF/encryption.xml").exists()) { "Encrypted EPUBs are not supported. Please choose a DRM-free EPUB." }
        val container = Jsoup.parse(File(dir,"META-INF/container.xml").readText(), "", Parser.xmlParser())
        val opfPath = container.getElementsByTag("rootfile").firstOrNull()?.attr("full-path") ?: error("EPUB has no package document")
        val opf = Jsoup.parse(BookPaths.resolve(dir, opfPath).readText(), "", Parser.xmlParser())
        val title = opf.getElementsByTag("dc:title").firstOrNull()?.text()?.takeIf { it.isNotBlank() } ?: "Untitled book"
        val author = opf.getElementsByTag("dc:creator").joinToString(", ") { it.text() }.ifBlank { "Unknown author" }
        val manifest = opf.getElementsByTag("item").associateBy { it.attr("id") }
        val tocTitles = mutableMapOf<String,String>()
        manifest.values.firstOrNull { "nav" in it.attr("properties").split(' ') }?.let { nav ->
            val path = BookPaths.reference(opfPath, nav.attr("href"))
            val navDoc = Jsoup.parse(BookPaths.resolve(dir,path).readText())
            navDoc.select("nav a[href]").forEach { a ->
                runCatching { BookPaths.reference(path,a.attr("href")) }.getOrNull()?.let { tocTitles.putIfAbsent(it, a.text()) }
            }
        }
        manifest.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }?.let { ncx ->
            val path = BookPaths.reference(opfPath,ncx.attr("href"))
            Jsoup.parse(BookPaths.resolve(dir,path).readText(),"",Parser.xmlParser()).getElementsByTag("navPoint").forEach { p ->
                p.getElementsByTag("content").firstOrNull()?.attr("src")?.let { src ->
                    runCatching { BookPaths.reference(path,src) }.getOrNull()?.let { tocTitles.putIfAbsent(it,p.getElementsByTag("navLabel").text()) }
                }
            }
        }
        val images=BookImages(dir)
        val chapters = opf.getElementsByTag("itemref").filter { it.attr("linear") != "no" }.mapIndexed { i, ref ->
            val item = manifest[ref.attr("idref")] ?: error("EPUB references a missing chapter")
            val path = BookPaths.reference(opfPath,item.attr("href"))
            val file = BookPaths.resolve(dir,path)
            require(file.isFile) { "EPUB chapter is missing" }
            val html = Jsoup.parse(file.readText())
            html.body().select("img[src]").forEach{images.epub(path,it,ref.attr("idref"))}
            val label = tocTitles[path]?.takeIf { it.isNotBlank() }
                ?: html.selectFirst("h1,h2,title")?.text()?.takeIf { it.isNotBlank() } ?: "Chapter ${i+1}"
            Chapter(ref.attr("idref"), label, path)
        }
        require(chapters.isNotEmpty()) { "EPUB has no readable chapters" }
        val coverId = opf.select("meta[name=cover]").attr("content")
        val coverItem = manifest.values.firstOrNull { "cover-image" in it.attr("properties").split(' ') } ?: manifest[coverId]
        val cover = coverItem?.let { runCatching { BookPaths.reference(opfPath,it.attr("href")) }.getOrNull() }
        return Document(Book(id,title,author,"EPUB",cover = cover,chapterCount = chapters.size,series = epubSeries(opf)),
            chapters,imagePaths=images.paths(),imageOwners=images.owners(),epubCaptions=images.epubCaptions())
    }

    fun position(id: String): Position {
        val raw=prefs.getString("position-$id",null) ?: return Position()
        return runCatching { Position.from(JSONObject(raw)) }.getOrDefault(Position())
    }
    fun introduceQuestionFeed(id: String): Boolean {
        val key = "question-feed-introduced-$id"
        if(prefs.getBoolean(key,false)) return false
        prefs.edit().putBoolean(key,true).apply()
        return true
    }
    fun savePosition(id: String, position: Position) {
        val edit=prefs.edit().putString("position-$id",position.copy(updated = System.currentTimeMillis()).json().toString())
        val doc=cache[id]
        if(doc?.science!=null) {
            val index=doc.readingPages.indexOfFirst{it.id==position.readingPageId}
            if(index>=0)edit.putFloat("science-progress-$id",(index+position.fraction)/doc.readingPages.size)
        }
        edit.apply()
    }
    fun bookmarks(): List<Bookmark> = runCatching { JSONArray(prefs.getString("bookmarks","[]")).objects().map(Bookmark::from) }.getOrDefault(emptyList())
    fun toggleBookmark(book: Book, label: String, p: Position,document:Document?=null) {
        val all = bookmarks().toMutableList()
        val doc=document ?: load(book)
        val match = all.indexOfFirst { it.bookId == book.id && samePlace(doc.readingPosition(it.position),p) }
        if(match >= 0) all.removeAt(match) else all.add(Bookmark(UUID.randomUUID().toString(),book.id,label,doc.persisted(p)))
        prefs.edit().putString("bookmarks",JSONArray(all.map { it.json() }).toString()).apply()
    }
    fun removeBookmark(id: String) { prefs.edit().putString("bookmarks", JSONArray(bookmarks().filter { it.id != id }.map { it.json() }).toString()).apply() }
    fun style() = ReadingStyle(prefs.getString("theme","Paper")!!,prefs.getInt("fontSize",20),prefs.getFloat("lineHeight",1.75f),prefs.getInt("margin",24),prefs.getBoolean("serif",true))
    fun saveStyle(s: ReadingStyle) { prefs.edit().putString("theme",s.theme).putInt("fontSize",s.fontSize).putFloat("lineHeight",s.lineHeight).putInt("margin",s.margin).putBoolean("serif",s.serif).apply() }
    fun remove(book: Book) {
        repairs.remove(book.id)
        repairHistoryDir(context.noBackupFilesDir,book.id).deleteRecursively()
        assignments.edit { remove(book.id) }
        editFile(book).delete()
        PortableLibrary.changed(book.id)
        folder(book).deleteRecursively(); cache.remove(book.id);searches.remove(book.id)
        if(book.id in catalog || book.id in additional)prefs.edit().putBoolean("bundled-removed-${book.id}",true).apply()
        prefs.edit().remove("science-progress-"+book.id).remove("position-"+book.id).putString("bookmarks",JSONArray(bookmarks().filter { it.bookId != book.id }.map { it.json() }).toString()).apply()
    }
}
fun samePlace(a: Position, b: Position) = a.questionMode == b.questionMode && if(a.questionMode) a.questionId == b.questionId else a.chapterId == b.chapterId && a.readingPageId == b.readingPageId && kotlin.math.abs(a.fraction-b.fraction) < .03f
