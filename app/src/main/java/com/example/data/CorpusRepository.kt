package com.example.data

import android.content.Context
import android.util.LruCache
import com.example.utils.BookLemmaOccurrence
import com.example.utils.CcatParser
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStreamReader

class CorpusRepository(private val context: Context) {
    private val gson = Gson()

    // Bounded caches to avoid OOM on 32-bit ARMv7-A devices (e.g., Samsung Galaxy A03)
    private val bookCache = LruCache<String, BookCorpus>(3)
    private val bookOccurrenceCache = LruCache<String, Map<String, BookLemmaOccurrence>>(3)
    private val tflsjShardCache = LruCache<Int, Map<String, TflsjEntry>>(4)

    private val bookMutex = Mutex()
    private val occurrenceMutex = Mutex()
    private val tflsjMutex = Mutex()

    suspend fun loadBatch1(): BatchData = withContext(Dispatchers.IO) {
        context.assets.open("data/genesis_1_1_5.json").use { stream ->
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, BatchData::class.java)
            }
        }
    }

    suspend fun loadBatch1JsonText(): String = withContext(Dispatchers.IO) {
        context.assets.open("data/genesis_1_1_5.json").use { stream ->
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }

    suspend fun loadInitialRandom20(): List<RandomVerseSample> = withContext(Dispatchers.IO) {
        context.assets.open("data/genesis_random_20.json").use { stream ->
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                val type = object : TypeToken<List<RandomVerseSample>>() {}.type
                gson.fromJson(reader, type)
            }
        }
    }

    suspend fun loadCatalog(): List<BibleBookMeta> = withContext(Dispatchers.IO) {
        context.assets.open("data/bible_catalog.json").use { stream ->
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                val type = object : TypeToken<List<BibleBookMeta>>() {}.type
                gson.fromJson(reader, type)
            }
        }
    }

    suspend fun loadTbesgAll(): TbesgAll = withContext(Dispatchers.IO) {
        context.assets.open("data/tbesg_all.json").use { stream ->
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, TbesgAll::class.java)
            }
        }
    }

    suspend fun loadLemmaIndex(): List<LemmaConcordanceEntry> = withContext(Dispatchers.IO) {
        context.assets.open("data/lemma_index.json").use { stream ->
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                val type = object : TypeToken<List<LemmaConcordanceEntry>>() {}.type
                gson.fromJson(reader, type)
            }
        }
    }

    suspend fun loadBook(bookId: String): BookCorpus = withContext(Dispatchers.IO) {
        synchronized(bookCache) { bookCache.get(bookId) }?.let { return@withContext it }
        bookMutex.withLock {
            synchronized(bookCache) { bookCache.get(bookId) }?.let { return@withContext it }
            val book = context.assets.open("data/books/$bookId.json").use { stream ->
                InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                    gson.fromJson(reader, BookCorpus::class.java)
                }
            }
            synchronized(bookCache) {
                bookCache.put(bookId, book)
            }
            book
        }
    }

    suspend fun getOrBuildBookOccurrences(book: BookCorpus): Map<String, BookLemmaOccurrence> =
        withContext(Dispatchers.Default) {
            synchronized(bookOccurrenceCache) { bookOccurrenceCache.get(book.id) }
                ?.let { return@withContext it }
            occurrenceMutex.withLock {
                synchronized(bookOccurrenceCache) { bookOccurrenceCache.get(book.id) }
                    ?.let { return@withContext it }
                val built = CcatParser.buildBookOccurrenceIndex(book)
                synchronized(bookOccurrenceCache) {
                    bookOccurrenceCache.put(book.id, built)
                }
                built
            }
        }

    suspend fun loadTflsjShard(shardId: Int): Map<String, TflsjEntry> = withContext(Dispatchers.IO) {
        synchronized(tflsjShardCache) { tflsjShardCache.get(shardId) }?.let { return@withContext it }
        tflsjMutex.withLock {
            synchronized(tflsjShardCache) { tflsjShardCache.get(shardId) }?.let { return@withContext it }
            val shard = context.assets.open("data/tflsj/shard_$shardId.json").use { stream ->
                InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                    val type = object : TypeToken<Map<String, TflsjEntry>>() {}.type
                    gson.fromJson<Map<String, TflsjEntry>>(reader, type)
                }
            }
            synchronized(tflsjShardCache) {
                tflsjShardCache.put(shardId, shard)
            }
            shard
        }
    }
}
