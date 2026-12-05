package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.example.data.BibleBookMeta
import com.example.data.BookCorpus
import com.example.data.LemmaConcordanceEntry
import com.example.data.TbesgAll
import com.example.ui.components.BookPickerDialog
import com.example.ui.components.ScholarCard
import com.example.ui.components.SegmentedTabs
import com.example.ui.theme.GentiumPlusFamily
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.utils.CcatParser
import com.example.utils.StrongEsEntry
import com.example.utils.StrongEsDictionary
import java.text.NumberFormat
import java.util.Locale

private enum class SearchScope { GLOBAL, BOOK, STRONG_ES }
private enum class BookSearchMode { LEMMA, FORM, MORPH }

private data class GlobalHit(
    val entry: LemmaConcordanceEntry,
    val glossEn: String,
    val total: Int
)

private data class BookHit(
    val chapterKey: String,
    val verseKey: String,
    val gr: String,
    val sp: String,
    val matchedForm: String,
    val matchedLemma: String,
    val matchedMorph: String,
    val verseText: String,
    val glossDisplay: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    catalog: List<BibleBookMeta>,
    activeBook: BookCorpus?,
    activeBookId: String,
    tbesgAll: TbesgAll?,
    lemmaIndex: List<LemmaConcordanceEntry>?,
    onSelectBook: (String) -> Unit,
    onJumpToBookVerse: (String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var scope by remember { mutableStateOf(SearchScope.GLOBAL) }
    var query by remember { mutableStateOf("") }
    var bookSearchMode by remember { mutableStateOf(BookSearchMode.LEMMA) }
    var showBookDialog by remember { mutableStateOf(false) }

    val bookMetaMap = remember(catalog) { catalog.associateBy { it.id } }

    var globalResults by remember { mutableStateOf<List<GlobalHit>>(emptyList()) }
    var bookResults by remember { mutableStateOf<List<BookHit>>(emptyList()) }

    LaunchedEffect(scope, lemmaIndex, tbesgAll, query) {
        val q = query.trim()
        if (scope != SearchScope.GLOBAL || lemmaIndex == null || q.length < 2) {
            globalResults = emptyList()
            return@LaunchedEffect
        }
        delay(120)
        globalResults = withContext(Dispatchers.Default) {
            val qNorm = CcatParser.stripGreekDiacritics(q)
            val qUpper = q.uppercase()
            val hits = mutableListOf<GlobalHit>()
            for (entry in lemmaIndex) {
                val matchLemma = CcatParser.stripGreekDiacritics(entry.l).contains(qNorm)
                val matchStrongs = entry.s.isNotEmpty() && entry.s.uppercase().contains(qUpper)
                if (matchLemma || matchStrongs) {
                    val cleanS = entry.s.replace(Regex("[A-Za-z]+$"), "")
                    val tEntry = tbesgAll?.byStrongs?.get(entry.s) ?: tbesgAll?.byStrongs?.get(cleanS)
                    hits.add(
                        GlobalHit(
                            entry = entry,
                            glossEn = tEntry?.gl ?: "sin dato",
                            total = entry.lxx + entry.nt
                        )
                    )
                    if (hits.size >= 50) break
                }
            }
            hits
        }
    }

    LaunchedEffect(scope, activeBook, tbesgAll, query, bookSearchMode) {
        val q = query.trim()
        if (scope != SearchScope.BOOK || activeBook == null || q.length < 2) {
            bookResults = emptyList()
            return@LaunchedEffect
        }
        delay(120)
        bookResults = withContext(Dispatchers.Default) {
            val qNorm = CcatParser.stripGreekDiacritics(q)
            val qUpper = q.uppercase()
            val qLower = q.lowercase()
            val matches = mutableListOf<BookHit>()

            outer@ for (ch in activeBook.chapters) {
                for (vs in ch.vs) {
                    for (w in vs.w) {
                        val isHit = when (bookSearchMode) {
                            BookSearchMode.LEMMA ->
                                CcatParser.stripGreekDiacritics(w.l).contains(qNorm) ||
                                    w.t.lowercase().contains(qLower)
                            BookSearchMode.FORM ->
                                CcatParser.stripGreekDiacritics(w.f).contains(qNorm) ||
                                    (w.b?.uppercase()?.contains(qUpper) == true) ||
                                    w.t.lowercase().contains(qLower)
                            BookSearchMode.MORPH ->
                                w.m.uppercase().contains(qUpper)
                        }
                        if (isHit) {
                            val strongs = w.s?.takeIf { it.isNotEmpty() }
                                ?: tbesgAll?.lemmaToStrongs?.get(w.l)
                                ?: tbesgAll?.looseToStrongs?.get(CcatParser.stripGreekDiacritics(w.l))
                                ?: ""
                            val cleanS = strongs.replace(Regex("[A-Za-z]+$"), "")
                            val tb = if (strongs.isNotEmpty()) {
                                tbesgAll?.byStrongs?.get(strongs) ?: tbesgAll?.byStrongs?.get(cleanS)
                            } else null
                            matches.add(
                                BookHit(
                                    chapterKey = ch.c,
                                    verseKey = vs.v,
                                    gr = vs.gr,
                                    sp = vs.sp,
                                    matchedForm = w.f,
                                    matchedLemma = w.l,
                                    matchedMorph = w.m,
                                    verseText = vs.w.joinToString(" ") { it.f },
                                    glossDisplay = w.g?.takeIf { it.isNotEmpty() } ?: tb?.let { "TBESG: ${it.gl}" } ?: "sin dato"
                                )
                            )
                            break
                        }
                    }
                    if (matches.size >= 60) break@outer
                }
            }
            matches
        }
    }

    val quickExamples = remember(scope, bookSearchMode) {
        when {
            scope == SearchScope.GLOBAL -> listOf("πνεῦμα", "δικαιοσύνη", "διαθήκη", "χριστός", "G3056")
            bookSearchMode == BookSearchMode.LEMMA -> listOf("πνεῦμα", "γίγνομαι", "λόγος", "κύριος")
            bookSearchMode == BookSearchMode.FORM -> listOf("ἐποίησεν", "ἐγένετο", "E)POI/HSEN", "λόγος")
            else -> listOf("AMI3S", "V-AAI-3S", "N3", "A1B")
        }
    }

    if (showBookDialog) {
        BookPickerDialog(
            books = catalog,
            selectedBookId = activeBookId,
            onSelectBook = { bId, chNum ->
                onSelectBook(bId)
                onJumpToBookVerse(bId, chNum, "1")
            },
            onDismiss = { showBookDialog = false }
        )
    }

    val nf = remember { NumberFormat.getIntegerInstance(Locale("es", "ES")) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Search Header Card
        item(key = "search_header") {
            ScholarCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Búsqueda y concordancia bíblica completa",
                        fontFamily = GentiumPlusFamily,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Consulta los ${lemmaIndex?.let { nf.format(it.size) } ?: "16.056"} lemas de toda la Biblia griega (59 libros LXX + 27 NT) o busca versículo a versículo en cualquier libro.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    SegmentedTabs(
                        items = listOf(
                            SearchScope.GLOBAL to "Toda la Biblia (86)",
                            SearchScope.BOOK to "En un libro"
                        ),
                        selected = scope,
                        onSelect = { scope = it },
                        tagPrefix = "search_scope"
                    )

                    if (scope == SearchScope.BOOK) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showBookDialog = true },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(painter = painterResource(R.drawable.ic_book), contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(bookMetaMap[activeBookId]?.nameEs ?: activeBookId)
                                Icon(Icons.Default.ArrowDropDown, contentDescription = "Cambiar libro")
                            }

                            SegmentedTabs(
                                items = listOf(
                                    BookSearchMode.LEMMA to "Por lema",
                                    BookSearchMode.FORM to "Por forma",
                                    BookSearchMode.MORPH to "Morfología"
                                ),
                                selected = bookSearchMode,
                                onSelect = { bookSearchMode = it },
                                tagPrefix = "book_search_mode"
                            )
                        }
                    }

                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("search_query_input"),
                        singleLine = true,
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null)
                        },
                        placeholder = {
                            Text(
                                text = when {
                                    scope == SearchScope.GLOBAL -> "Lema griego (con o sin tildes) o Strong (ej. πνεῦμα, G3056)…"
                                    bookSearchMode == BookSearchMode.LEMMA -> "Ej.: πνεῦμα, πνευμα, pneuma, λόγος…"
                                    bookSearchMode == BookSearchMode.FORM -> "Ej.: ἐπεφέρετο, γενηθήτω, E)POI/HSEN…"
                                    else -> "Ej.: AMI3S, V-AAI-3S, N3M, A1B…"
                                },
                                maxLines = 1
                            )
                        },
                        shape = RoundedCornerShape(12.dp)
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Ejemplos:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                        quickExamples.forEach { ex ->
                            Surface(
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { query = ex }
                                    .testTag("search_example_$ex"),
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = ex,
                                    fontFamily = GentiumPlusFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Results: Global Concordance
        if (scope == SearchScope.GLOBAL) {
            when {
                lemmaIndex == null -> {
                    item(key = "global_loading") {
                        ScholarCard {
                            Text(
                                text = "Cargando concordancia global de 86 libros…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                query.trim().length < 2 -> {
                    item(key = "global_prompt") {
                        ScholarCard {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_public),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Introduce al menos 2 caracteres para buscar en los 16.056 lemas de toda la Septuaginta y el Nuevo Testamento.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                globalResults.isEmpty() -> {
                    item(key = "global_empty") {
                        ScholarCard {
                            Text(
                                text = "Sin coincidencias globales para «$query».",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    item(key = "global_count") {
                        Text(
                            text = "Mostrando ${globalResults.size} lemas${if (globalResults.size == 50) " (límite 50)" else ""} ordenados por frecuencia bíblica total",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                    items(globalResults, key = { "${it.entry.l}-${it.entry.s}" }) { hit ->
                        ScholarCard {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = hit.entry.l,
                                            fontFamily = GentiumPlusFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 20.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        if (hit.entry.s.isNotEmpty()) {
                                            Text(
                                                text = hit.entry.s,
                                                fontFamily = JetBrainsMonoFamily,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = "TBESG: ${hit.glossEn}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Text(
                                        text = "Total: ${nf.format(hit.total)} (LXX ${hit.entry.lxx} · NT ${hit.entry.nt})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                if (hit.entry.books.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "Ver versículos en:",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.align(Alignment.CenterVertically)
                                        )
                                        hit.entry.books.forEach { bId ->
                                            val meta = bookMetaMap[bId]
                                            Surface(
                                                modifier = Modifier
                                                    .heightIn(min = 36.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        onSelectBook(bId)
                                                        query = hit.entry.l
                                                        bookSearchMode = BookSearchMode.LEMMA
                                                        scope = SearchScope.BOOK
                                                    },
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Text(
                                                        text = meta?.nameEs ?: bId,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_call_made),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(12.dp),
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Results: Inside Active Book
        if (scope == SearchScope.BOOK) {
            when {
                activeBook == null -> {
                    item(key = "book_loading") {
                        ScholarCard {
                            Text(
                                text = "Cargando texto de ${bookMetaMap[activeBookId]?.nameEs ?: activeBookId}…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                query.trim().length < 2 -> {
                    item(key = "book_prompt") {
                        ScholarCard {
                            Text(
                                text = "Introduce al menos 2 caracteres para buscar dentro de ${activeBook.nameEs}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                bookResults.isEmpty() -> {
                    item(key = "book_empty") {
                        ScholarCard {
                            Text(
                                text = "Sin coincidencias en ${activeBook.nameEs} para «$query».",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    item(key = "book_count") {
                        Text(
                            text = "Mostrando ${bookResults.size} versículos${if (bookResults.size == 60) " (límite 60)" else ""} en ${activeBook.nameEs}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                    items(bookResults, key = { "${it.chapterKey}:${it.verseKey}" }) { hit ->
                        ScholarCard {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        val refLabel = "${activeBook.nameEs} ${hit.gr}${if (hit.sp.isNotEmpty() && hit.sp != hit.gr) " (${hit.sp})" else ""}"
                                        Text(
                                            text = refLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                        Text(
                                            text = hit.matchedForm,
                                            fontFamily = GentiumPlusFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                        Text(
                                            text = "lema ${hit.matchedLemma}",
                                            fontFamily = GentiumPlusFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                        Text(
                                            text = hit.matchedMorph,
                                            fontFamily = JetBrainsMonoFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onJumpToBookVerse(activeBook.id, hit.chapterKey, hit.verseKey)
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.heightIn(min = 40.dp)
                                    ) {
                                        Text("Abrir", style = MaterialTheme.typography.labelMedium)
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Icon(painter = painterResource(R.drawable.ic_call_made), contentDescription = null, modifier = Modifier.size(14.dp))
                                    }
                                }
                                Text(
                                    text = hit.verseText,
                                    fontFamily = GentiumPlusFamily,
                                    fontSize = 17.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${CcatParser.decodeCcatMorphToSpanish(hit.matchedMorph)} · ${hit.glossDisplay}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
