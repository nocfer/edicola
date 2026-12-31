package dev.nocfer.edicola.data

import dev.nocfer.edicola.domain.Catalog
import dev.nocfer.edicola.domain.CatalogEntry
import dev.nocfer.edicola.domain.DAY_MS
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.FeedItem
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.clampPosition
import dev.nocfer.edicola.domain.customPublicationId
import dev.nocfer.edicola.domain.isAtEnd
import dev.nocfer.edicola.domain.mergeCatalog
import dev.nocfer.edicola.domain.originOf
import dev.nocfer.edicola.domain.planEviction
import dev.nocfer.edicola.domain.planItemTrim
import dev.nocfer.edicola.domain.sanitizeSummary
import dev.nocfer.edicola.domain.toPlainText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val EVICTION_BATCH = 50

class ImageBytes(val url: String, val bytes: ByteArray)

/** All content on the device: rows in Room, and the images of Articles as files in [imageDir]. */
class Store(database: EdicolaDatabase, private val imageDir: File, private val catalog: Catalog) {
    private val db = database.db()

    // ---- Publications ----

    /** The Catalog and the Custom Publications, with what the reader and Sync did to each. */
    val publications: Flow<List<CatalogEntry>> =
        db.publications().map { mergeCatalog(catalog, it) }.distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun enabledPublications(): List<Publication> =
        mergeCatalog(catalog, db.publicationRows()).map { it.publication }.filter { it.enabled }

    suspend fun setEnabled(entry: CatalogEntry, enabled: Boolean) {
        // The row may have been synced since the screen read this entry.
        val current = db.publication(entry.publication.id)
        val sameFeed = current?.feedUrl == entry.publication.feedUrl
        db.putPublication(
            entry.publication.copy(
                enabled = enabled,
                lastSyncedAt = current?.lastSyncedAt,
                lastError = current?.lastError,
                etag = if (sameFeed) current.etag else null,
                lastModified = if (sameFeed) current.lastModified else null,
            ),
        )
    }

    /** Adds the Feed and enables it. The same Feed added again updates its one row. */
    suspend fun addCustomPublication(
        feedUrl: String,
        name: String,
        country: String,
        language: String,
        siteUrl: String?,
        truncated: Boolean,
    ): Publication {
        val address = feedUrl.trim()
        val origin = originOf(address) ?: throw EdicolaException(Failure.INVALID_ADDRESS, "Not a web address: $address")
        val current = db.publication(customPublicationId(address))
        val publication = Publication(
            id = customPublicationId(address),
            name = name.trim().ifEmpty { origin.substringAfter("://").removePrefix("www.") },
            country = country.uppercase(),
            language = language.lowercase(),
            category = "news",
            feedUrl = address,
            siteUrl = siteUrl ?: origin,
            truncated = truncated,
            custom = true,
            enabled = true,
            lastSyncedAt = current?.lastSyncedAt,
            lastError = current?.lastError,
            etag = current?.etag,
            lastModified = current?.lastModified,
        )
        db.putPublication(publication)
        return publication
    }

    /** Forgets a Custom Publication. One of the Catalog can only be switched off. */
    suspend fun removeCustomPublication(id: String): Boolean = db.deleteCustomPublication(id) > 0

    suspend fun feedFailed(publication: Publication, at: Long, failure: Failure) =
        db.setSyncFailed(publication.id, at, failure)

    suspend fun feedSynced(publication: Publication, at: Long, etag: String?, lastModified: String?) =
        db.setSynced(publication.id, at, publication.feedUrl, etag, lastModified)

    /** Makes the next Sync read every Feed in full, for Items that Retention let go and now wants back. */
    suspend fun forgetFeedVersions() = db.forgetFeedVersions()

    // ---- Items ----

    val items: Flow<List<Item>> = db.items()

    /** Most recently Saved first. */
    val savedItems: Flow<List<Item>> = db.savedItems()

    /** By Publication id. One with nothing Unread is not in it. */
    val unreadCounts: Flow<Map<String, Int>> =
        db.unreadCounts().map { counts -> counts.associate { it.publicationId to it.unread } }

    fun item(id: String): Flow<Item?> = db.item(id)

    fun article(itemId: String): Flow<Article?> = db.article(itemId)

    suspend fun itemsOf(publicationId: String): List<Item> = db.itemsOf(publicationId)

    /**
     * Stores what a Feed lists now. Of an Item already here only the Feed's own fields change, so
     * Read, Seen, Saved, the Reading Position and the Article stay as they are.
     */
    suspend fun putFeedItems(publicationId: String, feedItems: List<FeedItem>, now: Long): List<Item> {
        val items = feedItems.map { feedItem ->
            val summary = sanitizeSummary(feedItem.summaryHtml ?: feedItem.contentHtml ?: "")
            Item(
                id = itemId(publicationId, feedItem),
                publicationId = publicationId,
                feedItemId = feedItem.id,
                title = feedItem.title,
                link = feedItem.link,
                publishedAt = feedItem.publishedAt ?: now,
                summaryHtml = summary,
                summaryText = toPlainText(summary),
                thumbnailUrl = feedItem.thumbnailUrl,
                fetchedAt = now,
            )
        }
        db.putItems(items, feedItems.map { it.publishedAt })
        return items
    }

    /** Opening an Item in the Reader is what makes it Read; a Story only makes it Seen. */
    suspend fun markRead(itemId: String) = db.markRead(itemId)

    suspend fun markSeen(itemId: String) = db.markSeen(itemId)

    /** Every Item, or those of one Publication. Returns the ones it changed, for [markUnread] to undo it. */
    suspend fun markAllRead(publicationId: String? = null): List<String> = db.markAllRead(publicationId)

    suspend fun markUnread(itemIds: List<String>) = db.markUnread(itemIds)

    suspend fun setSaved(itemId: String, saved: Boolean, now: Long = System.currentTimeMillis()) =
        db.setSaved(itemId, saved, if (saved) now else null)

    /** From 0 to 1. A finished Article goes back to 0, so it opens at the top. */
    suspend fun setReadingPosition(itemId: String, position: Float) =
        db.setReadingPosition(itemId, if (isAtEnd(position)) 0f else clampPosition(position))

    // ---- Articles ----

    /** Files first and rows after, so a row never names an image that is not there. */
    suspend fun putArticle(article: Article, images: List<ImageBytes>): Boolean = withContext(Dispatchers.IO) {
        images.forEach(::writeImage)
        db.putArticle(article, images.map { ArticleImage(article.itemId, it.url, it.bytes.size.toLong()) })
    }

    /** [countAttempt] is for a Sync, which has a budget. The reader may ask as often as they like. */
    suspend fun markSummaryOnly(itemId: String, failure: Failure, countAttempt: Boolean) =
        db.setFailure(itemId, failure, if (countAttempt) 1 else 0)

    /** The stored image of this address, or null when only the network has it. */
    fun imageFile(url: String): File? = fileFor(url).takeIf { it.exists() }

    private fun fileFor(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(imageDir, digest.joinToString("") { "%02x".format(it) })
    }

    private fun writeImage(image: ImageBytes) {
        val file = fileFor(image.url)
        if (file.exists()) return
        imageDir.mkdirs()
        // Renamed at the end, so a file that is there is whole.
        val partial = File.createTempFile("new", ".part", imageDir)
        partial.writeBytes(image.bytes)
        if (!partial.renameTo(file)) {
            partial.delete()
            throw IOException("Could not store an image")
        }
    }

    // ---- Eviction ----

    suspend fun trim(publicationId: String, keep: Int) = delete(planItemTrim(db.itemsOf(publicationId), keep))

    /** Deletes what is outside Retention, and returns how many Items that was. */
    suspend fun evict(limits: Retention, now: Long = System.currentTimeMillis()): Int {
        val items = db.itemRows()
        val saved = items.filter { it.saved }.mapTo(HashSet()) { it.id }
        // The plan leaves Saved Items out already. This is the one promise not to trust to a plan.
        val doomed = planEviction(items, db.bytesByItem().associate { it.itemId to it.bytes }, limits, now) - saved
        delete(doomed)
        return doomed.size
    }

    private suspend fun delete(ids: List<String>) = withContext(Dispatchers.IO) {
        for (batch in ids.chunked(EVICTION_BATCH)) {
            val urls = db.imageUrlsOf(batch)
            db.deleteItems(batch)
            for (url in urls) if (!db.isImageUsed(url)) fileFor(url).delete()
        }
    }

    /** Removes files no Article uses. One less than a day old may still be waiting for its row. */
    suspend fun sweepImages(now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val old = imageDir.listFiles().orEmpty().filter { it.lastModified() < now - DAY_MS }
        if (old.isEmpty()) return@withContext
        val used = db.imageUrls().mapTo(HashSet()) { fileFor(it).name }
        old.filter { it.name !in used }.forEach { it.delete() }
    }

    // ---- The Storage card ----

    val usage: Flow<StorageUsage> = db.usage()

    /** Deletes every Item but the Saved ones, and asks for the Feeds in full next time. */
    suspend fun freeSpace() {
        delete(db.itemRows().filterNot { it.saved }.map { it.id })
        db.forgetSyncs()
    }

    /** Deletes every Item, Saved ones too, and keeps the Publications as the reader set them up. */
    suspend fun clearContent() = withContext(Dispatchers.IO) {
        db.clearContent()
        imageDir.deleteRecursively()
        Unit
    }

    /** Everything goes, Custom Publications included. */
    suspend fun reset() = withContext(Dispatchers.IO) {
        clearContent()
        db.deletePublications()
    }

    companion object {
        fun itemId(publicationId: String, feedItem: FeedItem): String = "$publicationId:${feedItem.id}"
    }
}
