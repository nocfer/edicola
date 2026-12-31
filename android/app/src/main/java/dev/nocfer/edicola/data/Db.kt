package dev.nocfer.edicola.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import dev.nocfer.edicola.domain.Failure
import kotlinx.coroutines.flow.Flow

/** A row exists once the reader has touched the Publication; `mergeCatalog` adds the rest of the Catalog. */
@Entity(tableName = "publications")
data class Publication(
    @PrimaryKey val id: String,
    val name: String,
    /** The Nation, as ISO 3166-1 alpha-2. */
    val country: String,
    val language: String,
    val category: String,
    val feedUrl: String,
    val siteUrl: String,
    val logoUrl: String? = null,
    val truncated: Boolean = true,
    val custom: Boolean = false,
    val enabled: Boolean = false,
    val lastSyncedAt: Long? = null,
    val lastError: Failure? = null,
    /** What the site said about the last Feed it sent, to ask next time for changes only. */
    val etag: String? = null,
    val lastModified: String? = null,
)

@Entity(tableName = "items", indices = [Index("publicationId", "publishedAt"), Index("saved")])
data class Item(
    /** `publicationId:feedItemId`: a Feed's ids are unique only in that Feed. */
    @PrimaryKey val id: String,
    val publicationId: String,
    val feedItemId: String,
    val title: String,
    val link: String?,
    val publishedAt: Long,
    val summaryHtml: String,
    val summaryText: String,
    val thumbnailUrl: String?,
    val fetchedAt: Long,
    // The reader's own. A Sync never writes these.
    val read: Boolean = false,
    val seen: Boolean = false,
    val saved: Boolean = false,
    val savedAt: Long? = null,
    val readingPosition: Float = 0f,
    // The Article
    val hasArticle: Boolean = false,
    /** Why there is no Article, once it was tried. */
    val failure: Failure? = null,
    /** Tries a Sync has spent on the Article. */
    val attempts: Int = 0,
) {
    val summaryOnly: Boolean get() = failure != null
}

@Entity(
    tableName = "articles",
    foreignKeys = [ForeignKey(Item::class, ["id"], ["itemId"], onDelete = ForeignKey.CASCADE)],
)
data class Article(
    @PrimaryKey val itemId: String,
    val title: String,
    val byline: String?,
    /** Sanitized. */
    val html: String,
    val wordCount: Int,
    val bytes: Long,
    val extractedAt: Long,
)

/** An image an Article uses. The bytes are in a file named after the URL, which Articles share. */
@Entity(
    tableName = "images",
    primaryKeys = ["itemId", "url"],
    foreignKeys = [ForeignKey(Item::class, ["id"], ["itemId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("url")],
)
data class ArticleImage(val itemId: String, val url: String, val bytes: Long)

data class ItemBytes(val itemId: String, val bytes: Long)

data class UnreadCount(val publicationId: String, val unread: Int)

data class StorageUsage(
    val items: Int,
    val savedItems: Int,
    val articles: Int,
    val articleBytes: Long,
    val images: Int,
    val imageBytes: Long,
)

@Dao
abstract class Db {
    @Query("SELECT * FROM publications")
    abstract fun publications(): Flow<List<Publication>>

    @Query("SELECT * FROM publications")
    abstract suspend fun publicationRows(): List<Publication>

    @Query("SELECT * FROM publications WHERE id = :id")
    abstract suspend fun publication(id: String): Publication?

    @Upsert
    abstract suspend fun putPublication(publication: Publication)

    @Query("DELETE FROM publications WHERE id = :id AND custom = 1")
    abstract suspend fun deleteCustomPublication(id: String): Int

    @Query("DELETE FROM publications")
    abstract suspend fun deletePublications()

    @Query("UPDATE publications SET lastSyncedAt = :at, lastError = :error WHERE id = :id")
    abstract suspend fun setSyncFailed(id: String, at: Long, error: Failure)

    @Query(
        "UPDATE publications SET lastSyncedAt = :at, lastError = NULL, feedUrl = :feedUrl, etag = :etag, " +
            "lastModified = :lastModified WHERE id = :id",
    )
    abstract suspend fun setSynced(id: String, at: Long, feedUrl: String, etag: String?, lastModified: String?)

    @Query("UPDATE publications SET etag = NULL, lastModified = NULL")
    abstract suspend fun forgetFeedVersions()

    @Query("UPDATE publications SET lastSyncedAt = NULL, lastError = NULL, etag = NULL, lastModified = NULL")
    abstract suspend fun forgetSyncs()

    @Query("SELECT * FROM items")
    abstract fun items(): Flow<List<Item>>

    @Query("SELECT * FROM items")
    abstract suspend fun itemRows(): List<Item>

    @Query("SELECT * FROM items WHERE saved = 1 ORDER BY savedAt DESC, id")
    abstract fun savedItems(): Flow<List<Item>>

    @Query("SELECT * FROM items WHERE id = :id")
    abstract fun item(id: String): Flow<Item?>

    @Query("SELECT * FROM items WHERE publicationId = :publicationId")
    abstract suspend fun itemsOf(publicationId: String): List<Item>

    @Query("SELECT publicationId, COUNT(*) AS unread FROM items WHERE read = 0 GROUP BY publicationId")
    abstract fun unreadCounts(): Flow<List<UnreadCount>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertItem(item: Item): Long

    /** Without a [publishedAt] the Item keeps the date it has, or an undated one would always be new. */
    @Query(
        "UPDATE items SET title = :title, link = :link, publishedAt = COALESCE(:publishedAt, publishedAt), " +
            "summaryHtml = :summaryHtml, summaryText = :summaryText, thumbnailUrl = :thumbnailUrl WHERE id = :id",
    )
    protected abstract suspend fun updateFeedFields(
        id: String,
        title: String,
        link: String?,
        publishedAt: Long?,
        summaryHtml: String,
        summaryText: String,
        thumbnailUrl: String?,
    )

    /** [dates] are what the Feed says, with null for an undated Item. */
    @Transaction
    open suspend fun putItems(items: List<Item>, dates: List<Long?>) {
        items.forEachIndexed { i, item ->
            if (insertItem(item) != -1L) return@forEachIndexed
            updateFeedFields(
                item.id, item.title, item.link, dates[i], item.summaryHtml, item.summaryText, item.thumbnailUrl,
            )
        }
    }

    @Query("DELETE FROM items WHERE id IN (:ids)")
    abstract suspend fun deleteItems(ids: List<String>)

    @Query("DELETE FROM items")
    protected abstract suspend fun deleteAllItems()

    @Transaction
    open suspend fun clearContent() {
        deleteAllItems()
        forgetSyncs()
    }

    @Query("UPDATE items SET read = 1 WHERE id = :id")
    abstract suspend fun markRead(id: String)

    @Query("UPDATE items SET seen = 1 WHERE id = :id")
    abstract suspend fun markSeen(id: String)

    @Query("SELECT id FROM items WHERE read = 0 AND (:publicationId IS NULL OR publicationId = :publicationId)")
    protected abstract suspend fun unreadIds(publicationId: String?): List<String>

    @Query("UPDATE items SET read = :read WHERE id IN (:ids)")
    protected abstract suspend fun setRead(ids: List<String>, read: Boolean)

    /** Of one Publication, or of all. Returns the Items it changed, which is what undoing it needs. */
    @Transaction
    open suspend fun markAllRead(publicationId: String?): List<String> =
        unreadIds(publicationId).also { ids -> ids.chunked(500).forEach { setRead(it, true) } }

    @Transaction
    open suspend fun markUnread(ids: List<String>) = ids.chunked(500).forEach { setRead(it, false) }

    @Query("UPDATE items SET saved = :saved, savedAt = :savedAt WHERE id = :id")
    abstract suspend fun setSaved(id: String, saved: Boolean, savedAt: Long?)

    @Query("UPDATE items SET readingPosition = :position WHERE id = :id")
    abstract suspend fun setReadingPosition(id: String, position: Float)

    @Query("UPDATE items SET hasArticle = 0, failure = :failure, attempts = attempts + :spent WHERE id = :id")
    abstract suspend fun setFailure(id: String, failure: Failure, spent: Int)

    @Query("UPDATE items SET hasArticle = 1, failure = NULL WHERE id = :id")
    protected abstract suspend fun setHasArticle(id: String): Int

    @Query("SELECT * FROM articles WHERE itemId = :itemId")
    abstract fun article(itemId: String): Flow<Article?>

    @Upsert
    protected abstract suspend fun putArticleRow(article: Article)

    @Query("DELETE FROM images WHERE itemId = :itemId")
    protected abstract suspend fun deleteImagesOf(itemId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertImages(images: List<ArticleImage>)

    /** False when the Item is gone, which can happen while its Article was on the way. */
    @Transaction
    open suspend fun putArticle(article: Article, images: List<ArticleImage>): Boolean {
        if (setHasArticle(article.itemId) == 0) return false
        putArticleRow(article)
        deleteImagesOf(article.itemId)
        insertImages(images)
        return true
    }

    @Query("SELECT DISTINCT url FROM images")
    abstract suspend fun imageUrls(): List<String>

    @Query("SELECT DISTINCT url FROM images WHERE itemId IN (:ids)")
    abstract suspend fun imageUrlsOf(ids: List<String>): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM images WHERE url = :url)")
    abstract suspend fun isImageUsed(url: String): Boolean

    @Query(
        "SELECT itemId, SUM(bytes) AS bytes FROM (SELECT itemId, bytes FROM articles UNION ALL " +
            "SELECT itemId, bytes FROM images) GROUP BY itemId",
    )
    abstract suspend fun bytesByItem(): List<ItemBytes>

    @Query(
        "SELECT (SELECT COUNT(*) FROM items) AS items, (SELECT COUNT(*) FROM items WHERE saved = 1) AS savedItems, " +
            "(SELECT COUNT(*) FROM articles) AS articles, " +
            "(SELECT COALESCE(SUM(bytes), 0) FROM articles) AS articleBytes, " +
            "(SELECT COUNT(DISTINCT url) FROM images) AS images, " +
            "(SELECT COALESCE(SUM(bytes), 0) FROM (SELECT bytes FROM images GROUP BY url)) AS imageBytes",
    )
    abstract fun usage(): Flow<StorageUsage>
}

/** Migrations only ever add (ADR-0008): the exported schemas are in `app/schemas`. */
const val SCHEMA_VERSION = 1

@Database(entities = [Publication::class, Item::class, Article::class, ArticleImage::class], version = SCHEMA_VERSION)
abstract class EdicolaDatabase : RoomDatabase() {
    abstract fun db(): Db
}
