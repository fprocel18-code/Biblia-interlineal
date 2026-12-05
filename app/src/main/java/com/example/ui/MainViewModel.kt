package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppTab
import com.example.data.BatchData
import com.example.data.BibleBookMeta
import com.example.data.BookCorpus
import com.example.data.CompactVerse
import com.example.data.CorpusRepository
import com.example.data.LemmaConcordanceEntry
import com.example.data.NtTextFilterMode
import com.example.data.RandomVerseSample
import com.example.data.RawCcatWord
import com.example.data.TbesgAll
import com.example.data.WordData
import com.example.utils.BookLemmaOccurrence
import com.example.utils.CcatParser
import com.example.utils.ParsedMlxxVersePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class InterlinearMode {
    BATCH1,
    CORPUS
}

data class SampleMeta(
    val bookId: String,
    val chapterKey: String,
    val verseKey: String,
    val sample: RandomVerseSample
)

data class ImageHotspot(
    val id: String,
    val xFraction: Float,
    val yFraction: Float,
    val wordId: String,
    val greekForm: String,
    val verseRef: String
)

data class MainUiState(
    val activeTab: AppTab = AppTab.HOME,
    val interlinearMode: InterlinearMode = InterlinearMode.BATCH1,
    val activeBookId: String = "lxx_gen",
    val activeChapterKey: String = "1",
    val activeVerseKey: String = "1",
    val learnModule: Int = 1,
    val darkMode: Boolean = false,
    val batch1: BatchData? = null,
    val catalog: List<BibleBookMeta> = emptyList(),
    val activeBook: BookCorpus? = null,
    val activeCorpusWords: List<WordData> = emptyList(),
    val loadingBook: Boolean = true,
    val tbesgAll: TbesgAll? = null,
    val lemmaIndex: List<LemmaConcordanceEntry>? = null,
    val corpusError: String? = null,
    val selectedWord: WordData? = null,
    val selectedVerseRef: String = "Gn 1:1 (1:1)",
    val showInspectorSheet: Boolean = false,
    val resolvedTflsjKey: String? = null,
    val resolvedTflsjText: String? = null,
    val samples: List<SampleMeta> = emptyList(),
    val sampleSourceName: String = "Génesis (CCAT lxxmorph)",
    val uploadedMlxxName: String = "",
    val uploadedMlxxPreview: List<ParsedMlxxVersePreview>? = null,
    val manuscriptImageUri: Uri? = null,
    val manuscriptHotspots: List<ImageHotspot> = emptyList(),
    val ntTextFilterMode: NtTextFilterMode = NtTextFilterMode.NA28
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = CorpusRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var pendingJump: Triple<String, String, String>? = null
    private var verseBuildJob: Job? = null
    private var cachedBookOccurrences: Pair<String, Map<String, BookLemmaOccurrence>>? = null

    init {
        loadInitialDataStaged()
    }

    private fun loadInitialDataStaged() {
        // Staged sequential loading keeps peak 32-bit ART heap low on devices like Samsung Galaxy A03 (ARMv7-A)
        viewModelScope.launch {
            try {
                // Stage 1: Immediate UI (Batch 1 + 86-book catalog)
                val batch1 = repository.loadBatch1()
                val catalog = repository.loadCatalog()
                val firstWord = batch1.verses.firstOrNull()?.words?.firstOrNull()
                val firstRef = batch1.verses.firstOrNull()?.refDisplay ?: "Gn 1:1 (1:1)"

                _uiState.update {
                    it.copy(
                        batch1 = batch1,
                        catalog = catalog,
                        selectedWord = it.selectedWord ?: firstWord,
                        selectedVerseRef = if (it.selectedWord == null) firstRef else it.selectedVerseRef
                    )
                }
                if (firstWord != null && _uiState.value.resolvedTflsjKey == null) {
                    resolveTflsj(firstWord)
                }

                // Stage 2: TBESG lexicon
                val tbesg = repository.loadTbesgAll()
                _uiState.update { it.copy(tbesgAll = tbesg) }

                // Stage 3: Default book (Genesis) if user hasn't already picked another book
                if (_uiState.value.activeBook == null) {
                    loadBookInternal(_uiState.value.activeBookId)
                } else {
                    rebuildCurrentCorpusWords()
                }

                // Stage 4: Global lemma index & 20-verse sample (background)
                val lemmaIndex = repository.loadLemmaIndex()
                _uiState.update { it.copy(lemmaIndex = lemmaIndex) }

                val random20 = repository.loadInitialRandom20()
                val initialSamples = withContext(Dispatchers.Default) {
                    random20.map { s ->
                        val m = Regex("Gn\\s+(\\d+):(\\d+)").find(s.refGreek)
                        SampleMeta(
                            bookId = "lxx_gen",
                            chapterKey = m?.groupValues?.getOrNull(1) ?: "1",
                            verseKey = m?.groupValues?.getOrNull(2) ?: "1",
                            sample = s
                        )
                    }
                }
                _uiState.update { state ->
                    if (state.samples.isEmpty()) state.copy(samples = initialSamples) else state
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(corpusError = e.message ?: "Error al cargar los índices del corpus.")
                }
            }
        }
    }

    private fun loadBook(bookId: String) {
        viewModelScope.launch {
            loadBookInternal(bookId)
        }
    }

    private suspend fun loadBookInternal(bookId: String) {
        _uiState.update { it.copy(loadingBook = true) }
        try {
            val mode = _uiState.value.ntTextFilterMode
            val bookData = repository.loadBook(bookId, mode)
            val occIndex = repository.getOrBuildBookOccurrences(bookData)
            cachedBookOccurrences = bookData.id to occIndex

            val pending = pendingJump?.takeIf { it.first == bookId }
            val newChapter: String
            val newVerse: String
            if (pending != null) {
                newChapter = pending.second
                newVerse = pending.third
                pendingJump = null
            } else {
                val currentCh = _uiState.value.activeChapterKey
                val currentV = _uiState.value.activeVerseKey
                val firstCh = bookData.chapters.firstOrNull()
                val firstV = firstCh?.vs?.firstOrNull()
                if (bookData.chapters.any { it.c == currentCh } &&
                    bookData.chapters.any { ch -> ch.vs.any { it.v == currentV } } &&
                    bookId == _uiState.value.activeBookId
                ) {
                    newChapter = currentCh
                    newVerse = currentV
                } else {
                    newChapter = firstCh?.c ?: "1"
                    newVerse = firstV?.v ?: "1"
                }
            }
            _uiState.update {
                it.copy(
                    activeBook = bookData,
                    activeBookId = bookId,
                    activeChapterKey = newChapter,
                    activeVerseKey = newVerse,
                    loadingBook = false,
                    corpusError = null
                )
            }
            rebuildCurrentCorpusWords()
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    loadingBook = false,
                    corpusError = e.message ?: "Error al cargar el libro seleccionado."
                )
            }
        }
    }

    fun setNtFilterMode(mode: NtTextFilterMode) {
        _uiState.update { it.copy(ntTextFilterMode = mode) }
        loadBook(_uiState.value.activeBookId)
    }

    private fun rebuildCurrentCorpusWords() {
        val stateSnapshot = _uiState.value
        val book = stateSnapshot.activeBook ?: return
        val chKey = stateSnapshot.activeChapterKey
        val vKey = stateSnapshot.activeVerseKey
        val tbesg = stateSnapshot.tbesgAll

        verseBuildJob?.cancel()
        verseBuildJob = viewModelScope.launch(Dispatchers.Default) {
            val chapters = book.chapters
            val chObj = chapters.firstOrNull { it.c == chKey } ?: chapters.firstOrNull() ?: return@launch
            val vsObj = chObj.vs.firstOrNull { it.v == vKey } ?: chObj.vs.firstOrNull() ?: return@launch
            val occ = cachedBookOccurrences?.takeIf { it.first == book.id }?.second
                ?: repository.getOrBuildBookOccurrences(book).also { cachedBookOccurrences = book.id to it }

            val words = CcatParser.buildVerseWordDataList(
                book = book,
                chapterKey = chObj.c,
                verse = vsObj,
                tbesgAll = tbesg,
                occurrenceIndex = occ
            )
            _uiState.update { current ->
                if (current.activeBook?.id == book.id &&
                    current.activeChapterKey == chKey &&
                    current.activeVerseKey == vKey
                ) {
                    current.copy(activeCorpusWords = words)
                } else {
                    current
                }
            }
        }
    }

    suspend fun loadBatch1JsonText(): String = repository.loadBatch1JsonText()

    fun setActiveTab(tab: AppTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setInterlinearMode(mode: InterlinearMode) {
        _uiState.update { it.copy(interlinearMode = mode) }
    }

    fun toggleDarkMode() {
        _uiState.update { it.copy(darkMode = !it.darkMode) }
    }

    fun setLearnModule(moduleNum: Int) {
        _uiState.update { it.copy(learnModule = moduleNum) }
    }

    fun selectBook(bookId: String) {
        pendingJump = null
        if (bookId == _uiState.value.activeBookId && _uiState.value.activeBook != null) return
        _uiState.update { it.copy(activeBookId = bookId, activeCorpusWords = emptyList()) }
        loadBook(bookId)
    }

    fun navigateInBook(chapterKey: String, verseKey: String) {
        _uiState.update { it.copy(activeChapterKey = chapterKey, activeVerseKey = verseKey) }
        rebuildCurrentCorpusWords()
    }

    fun jumpToBookVerse(bookId: String, chapterKey: String, verseKey: String) {
        val targetMode = if (bookId == "lxx_gen" && chapterKey == "1" && verseKey in listOf("1", "2", "3", "4", "5")) {
            InterlinearMode.BATCH1
        } else {
            InterlinearMode.CORPUS
        }

        if (bookId != _uiState.value.activeBookId || _uiState.value.activeBook == null) {
            pendingJump = Triple(bookId, chapterKey, verseKey)
            _uiState.update {
                it.copy(
                    activeBookId = bookId,
                    activeCorpusWords = emptyList(),
                    interlinearMode = targetMode,
                    activeTab = AppTab.INTERLINEAR,
                    showInspectorSheet = false
                )
            }
            loadBook(bookId)
        } else {
            _uiState.update {
                it.copy(
                    activeChapterKey = chapterKey,
                    activeVerseKey = verseKey,
                    interlinearMode = targetMode,
                    activeTab = AppTab.INTERLINEAR,
                    showInspectorSheet = false
                )
            }
            rebuildCurrentCorpusWords()
        }
    }

    fun jumpFromRefString(refString: String) {
        val match = Regex("(Prolog|\\d+):([0-9]+[a-z]?)(?:\\s*\\(|$)").find(refString) ?: return
        val chapterKey = match.groupValues[1]
        val verseKey = match.groupValues[2]
        val targetBook = if (refString.startsWith("Gn ")) "lxx_gen" else _uiState.value.activeBookId
        jumpToBookVerse(targetBook, chapterKey, verseKey)
    }

    fun openLearnModule(moduleNum: Int) {
        _uiState.update {
            it.copy(
                learnModule = moduleNum,
                activeTab = AppTab.LEARN,
                showInspectorSheet = false
            )
        }
    }

    fun selectWord(word: WordData, verseRef: String, openSheet: Boolean = true) {
        _uiState.update {
            it.copy(
                selectedWord = word,
                selectedVerseRef = verseRef,
                showInspectorSheet = openSheet
            )
        }
        resolveTflsj(word)
    }

    fun dismissInspectorSheet() {
        _uiState.update { it.copy(showInspectorSheet = false) }
    }

    fun clearSelectedWord() {
        _uiState.update { it.copy(selectedWord = null, showInspectorSheet = false) }
    }

    private fun resolveTflsj(word: WordData) {
        if (!word.lexiconTFLSJ.entry.startsWith("Cargando")) {
            _uiState.update {
                it.copy(resolvedTflsjKey = word.id, resolvedTflsjText = word.lexiconTFLSJ.entry)
            }
            return
        }

        val match = Regex("^G0*(\\d+)", RegexOption.IGNORE_CASE).find(word.strongsId)
        if (match == null) {
            _uiState.update {
                it.copy(
                    resolvedTflsjKey = word.id,
                    resolvedTflsjText = "sin dato en TFLSJ (código Strong no disponible para este lema)"
                )
            }
            return
        }

        val num = match.groupValues[1].toIntOrNull() ?: 0
        val shardId = num % 20
        val cleanStrongs = "G${num.toString().padStart(4, '0')}"
        val exactId = word.strongsId
        val targetWordId = word.id

        viewModelScope.launch {
            try {
                val shard = repository.loadTflsjShard(shardId)
                val hit = shard[exactId] ?: shard[cleanStrongs]
                val text = if (hit != null) {
                    buildString {
                        if (hit.g.isNotEmpty()) append("${hit.g} — ")
                        if (hit.gl.isNotEmpty()) append("[${hit.gl}]\n\n")
                        append(hit.d)
                    }
                } else {
                    "sin dato en TFLSJ para $exactId"
                }
                _uiState.update {
                    if (it.selectedWord?.id == targetWordId) {
                        it.copy(resolvedTflsjKey = targetWordId, resolvedTflsjText = text)
                    } else it
                }
            } catch (_: Exception) {
                _uiState.update {
                    if (it.selectedWord?.id == targetWordId) {
                        it.copy(resolvedTflsjKey = targetWordId, resolvedTflsjText = "sin dato (error de carga TFLSJ)")
                    } else it
                }
            }
        }
    }

    fun resample20() {
        val book = _uiState.value.activeBook ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val pool = mutableListOf<Triple<Int, Int, Pair<String, CompactVerse>>>()
            book.chapters.forEachIndexed { cIdx, ch ->
                ch.vs.forEachIndexed { vIdx, vs ->
                    if (book.id == "lxx_gen" && ch.c == "1" && vs.v in listOf("1", "2", "3", "4", "5")) {
                        return@forEachIndexed
                    }
                    pool.add(Triple(cIdx, vIdx, ch.c to vs))
                }
            }
            val picked = pool.shuffled().take(20).sortedWith(compareBy({ it.first }, { it.second }))
            val newSamples = picked.map { (_, _, chAndVs) ->
                val (c, vs) = chAndVs
                SampleMeta(
                    bookId = book.id,
                    chapterKey = c,
                    verseKey = vs.v,
                    sample = RandomVerseSample(
                        refGreek = "${book.nameEs} ${vs.gr}",
                        refSpanish = "${book.nameEs} ${vs.sp}",
                        tvtmsNote = vs.tv,
                        greekText = vs.w.joinToString(" ") { it.f },
                        wordCount = vs.w.size,
                        words = vs.w.map { w ->
                            RawCcatWord(
                                form = w.f,
                                beta = w.b ?: "",
                                translit = w.t,
                                lemma = w.l,
                                ccatRoot = w.r ?: w.l,
                                ccatPrefix = w.p ?: "",
                                prefixReconstructed = !w.p.isNullOrEmpty(),
                                morph = w.m
                            )
                        }
                    )
                )
            }
            _uiState.update {
                it.copy(
                    sampleSourceName = "${book.nameEs} (${book.source})",
                    samples = newSamples
                )
            }
        }
    }

    fun loadUploadedMlxx(fileName: String, content: String) {
        viewModelScope.launch(Dispatchers.Default) {
            val preview = CcatParser.parseUploadedMlxxPreview(content, 25)
            _uiState.update {
                it.copy(
                    uploadedMlxxName = fileName,
                    uploadedMlxxPreview = preview
                )
            }
        }
    }

    fun setManuscriptImage(uri: Uri?) {
        _uiState.update {
            it.copy(
                manuscriptImageUri = uri,
                manuscriptHotspots = emptyList()
            )
        }
    }

    fun addOrMoveHotspot(word: WordData, verseRef: String, xFraction: Float, yFraction: Float) {
        val clampedX = xFraction.coerceIn(0.05f, 0.95f)
        val clampedY = yFraction.coerceIn(0.05f, 0.95f)
        _uiState.update { state ->
            val filtered = state.manuscriptHotspots.filterNot { it.wordId == word.id }
            state.copy(
                manuscriptHotspots = filtered + ImageHotspot(
                    id = "hs-${word.id}",
                    xFraction = clampedX,
                    yFraction = clampedY,
                    wordId = word.id,
                    greekForm = word.greekForm,
                    verseRef = verseRef
                )
            )
        }
    }
}
