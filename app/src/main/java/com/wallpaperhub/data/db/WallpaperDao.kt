package com.wallpaperhub.data.db

import androidx.room.Transaction
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.wallpaperhub.data.model.WallpaperType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

/** Only these columns can change while updating a queue; never rewrite a stale media row. */
data class OrderPatch(val id: String, val inPlaylist: Boolean, val playlistOrder: Long)

data class CopyRecord(val id: String, val uri: String, val name: String, val isFavorite: Boolean, val inPlaylist: Boolean)

data class PlaylistUri(val id: String, val uri: String, val playlistOrder: Long)

/** Wallpaper table DAO. */
@Dao
interface WallpaperDao {

    /**
     * Observe a tiny scalar instead of materializing the entire library through one CursorWindow.
     * Room invalidates this query on every wallpapers-table mutation, even when the count itself is
     * unchanged (favorite/crop/playlist updates). Each signal is then expanded with bounded pages.
     */
    @Query("SELECT COUNT(*) FROM wallpapers")
    fun observeAllInvalidationSignal(): Flow<Int>

    fun observeAll(): Flow<List<WallpaperEntity>> =
        observeAllInvalidationSignal()
            .map { allSnapshot() }
            .retryWhen { cause, attempt ->
                if (cause is IllegalStateException) {
                    // A transient CursorWindow/SQLite read must never take down the app process and,
                    // with it, the live-wallpaper service. Restart from a fresh invalidation query.
                    delay(minOf(250L, 25L * (attempt + 1L)))
                    true
                } else {
                    false
                }
            }

    @Query("SELECT * FROM wallpapers ORDER BY addedAt DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun allPage(limit: Int, offset: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE addedAt = :point AND id < :id ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun allTied(point: Long, id: String, limit: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE addedAt < :point ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun allBeyond(point: Long, limit: Int): List<WallpaperEntity>

    @Transaction
    suspend fun allSnapshot(): List<WallpaperEntity> =
        WallpaperPageReader.seek(
            first = { allPage(it, 0) },
            tied = { last, n -> allTied(last.addedAt, last.id, n) },
            beyond = { last, n -> allBeyond(last.addedAt, n) },
        )

    @Query("SELECT * FROM wallpapers WHERE type = :type ORDER BY addedAt DESC, id DESC")
    fun observeByType(type: WallpaperType): Flow<List<WallpaperEntity>>

    @Query("SELECT * FROM wallpapers WHERE isFavorite = 1 ORDER BY addedAt DESC, id DESC")
    fun observeFavorites(): Flow<List<WallpaperEntity>>

    /** Unique membership projection; occurrence slots are in playlist_blocks. */
    fun observePlaylist(): Flow<List<WallpaperEntity>> =
        observeAllInvalidationSignal().map { playlistSnapshot() }

    @Query("SELECT uri FROM wallpapers WHERE inPlaylist = 1 ORDER BY playlistOrder ASC, id ASC")
    fun observePlaylistUris(): Flow<List<String>>

    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 ORDER BY playlistOrder ASC, id ASC LIMIT :limit OFFSET :offset")
    suspend fun playlistPage(limit: Int, offset: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 AND playlistOrder = :point AND id > :id ORDER BY playlistOrder ASC, id ASC LIMIT :limit")
    suspend fun playlistTied(point: Long, id: String, limit: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 AND playlistOrder > :point ORDER BY playlistOrder ASC, id ASC LIMIT :limit")
    suspend fun playlistBeyond(point: Long, limit: Int): List<WallpaperEntity>

    @Transaction
    suspend fun playlistSnapshot(): List<WallpaperEntity> =
        WallpaperPageReader.seek(
            first = { playlistPage(it, 0) },
            tied = { last, n -> playlistTied(last.playlistOrder, last.id, n) },
            beyond = { last, n -> playlistBeyond(last.playlistOrder, n) },
        )

    @Query("SELECT id, uri, playlistOrder FROM wallpapers WHERE inPlaylist=1 ORDER BY playlistOrder,id LIMIT :n")
    suspend fun firstUris(n: Int): List<PlaylistUri>

    @Query("SELECT id, uri, playlistOrder FROM wallpapers WHERE inPlaylist=1 AND playlistOrder=:k AND id>:id ORDER BY playlistOrder,id LIMIT :n")
    suspend fun tiedUris(k: Long, id: String, n: Int): List<PlaylistUri>

    @Query("SELECT id, uri, playlistOrder FROM wallpapers WHERE inPlaylist=1 AND playlistOrder>:k ORDER BY playlistOrder,id LIMIT :n")
    suspend fun laterUris(k: Long, n: Int): List<PlaylistUri>

    @Transaction
    suspend fun playlistUriSnapshot(): List<String> = WallpaperPageReader.seek(
        first = { firstUris(it) },
        tied = { last, n -> tiedUris(last.playlistOrder, last.id, n) },
        beyond = { last, n -> laterUris(last.playlistOrder, n) },
    ).map { it.uri }

    @Query("SELECT id FROM wallpapers WHERE inPlaylist=1")
    suspend fun activeIds(): List<String>

    @Query("SELECT * FROM wallpapers WHERE id IN (:ids)")
    suspend fun findByIdBatch(ids: List<String>): List<WallpaperEntity>

    @Transaction
    suspend fun findByIds(ids: List<String>): List<WallpaperEntity> =
        ids.distinct().chunked(256).flatMap { findByIdBatch(it) }

    /**
     * Canonical membership order is always import time newest -> oldest. playlistOrder is a runtime
     * plan and playlistBaseOrder is retained only for database/backward compatibility.
     */
    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 ORDER BY addedAt DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun canonicalPage(limit: Int, offset: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 AND addedAt = :point AND id < :id ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun canonicalTied(point: Long, id: String, limit: Int): List<WallpaperEntity>

    @Query("SELECT * FROM wallpapers WHERE inPlaylist = 1 AND addedAt < :point ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun canonicalBeyond(point: Long, limit: Int): List<WallpaperEntity>

    @Transaction
    suspend fun canonicalPlaylistSnapshot(): List<WallpaperEntity> =
        WallpaperPageReader.seek(
            first = { canonicalPage(it, 0) },
            tied = { last, n -> canonicalTied(last.addedAt, last.id, n) },
            beyond = { last, n -> canonicalBeyond(last.addedAt, n) },
        )

    @Query("SELECT * FROM wallpapers WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): WallpaperEntity?

    @Query("SELECT * FROM wallpapers WHERE uri = :uri LIMIT 1")
    suspend fun findByUri(uri: String): WallpaperEntity?

    @Query("SELECT * FROM wallpapers WHERE uri IN (:uris)")
    suspend fun findByUriBatch(uris: List<String>): List<WallpaperEntity>

    @Transaction
    suspend fun findByUris(uris: List<String>): List<WallpaperEntity> =
        uris.distinct().chunked(800).flatMap { findByUriBatch(it) }

    @Query("UPDATE wallpapers SET isFavorite = NOT isFavorite WHERE id IN (:ids)")
    suspend fun flipFavoriteBatch(ids: List<String>)

    @Update(entity = WallpaperEntity::class)
    suspend fun setOrder(batch: List<OrderPatch>): Int

    @Query("UPDATE wallpapers SET inPlaylist = 0, playlistOrder = 0 WHERE inPlaylist = 1")
    suspend fun clearMembership()

    @Query("UPDATE wallpapers SET groupTag = :tag WHERE id IN (:ids)")
    suspend fun assignGroup(ids: List<String>, tag: String?)

    @Query("UPDATE wallpapers SET uri=:newUri, width=COALESCE(width,:w), height=COALESCE(height,:h), " +
        "duration=COALESCE(duration,:durationMs) WHERE id=:id AND uri=:oldUri")
    suspend fun replaceSource(id: String, oldUri: String, newUri: String,
        w: Int? = null, h: Int? = null, durationMs: Long? = null): Int

    @Query("UPDATE wallpapers SET name = :name WHERE id = :id")
    suspend fun renameOnly(id: String, name: String)

    @Query("UPDATE wallpapers SET cropScale=:scale, cropOffsetX=:x, cropOffsetY=:y, " +
        "cropScaleMode=:mode, cropRevision=cropRevision+1 WHERE id=:id")
    suspend fun updateTransform(id: String, scale: Float, x: Float, y: Float, mode: String)


    @Query("SELECT id, uri, name, isFavorite, inPlaylist FROM wallpapers ORDER BY id LIMIT :n")
    suspend fun firstCopyRecords(n: Int): List<CopyRecord>

    @Query("SELECT id, uri, name, isFavorite, inPlaylist FROM wallpapers WHERE id > :id ORDER BY id LIMIT :n")
    suspend fun moreCopyRecords(id: String, n: Int): List<CopyRecord>

    @Transaction
    suspend fun copyRecords(): List<CopyRecord> = WallpaperPageReader.seek(
        first = { firstCopyRecords(it) },
        tied = { _, _ -> emptyList() },
        beyond = { last, n -> moreCopyRecords(last.id, n) },
    )

    @Query("SELECT uri FROM wallpapers ORDER BY uri LIMIT :n")
    suspend fun firstLibraryUris(n: Int): List<String>

    @Query("SELECT uri FROM wallpapers WHERE uri > :after ORDER BY uri LIMIT :n")
    suspend fun nextUris(after: String, n: Int): List<String>

    @Transaction
    suspend fun allUris(): List<String> = WallpaperPageReader.seek(
        first = { firstLibraryUris(it) },
        tied = { _, _ -> emptyList() }, // UNIQUE index
        beyond = { last, n -> nextUris(last, n) },
    )

    // Limit the cold-start migration to records under the old app-owned URI prefix.
    // Real path ownership and symlink checks are still mandatory at the point of use.
    @Query("SELECT * FROM wallpapers WHERE uri >= :lower AND uri < :upper AND uri > :after ORDER BY uri LIMIT :n")
    suspend fun bySourceRange(lower: String, upper: String, after: String, n: Int): List<WallpaperEntity>

    @Transaction
    suspend fun inDirectory(prefix: String): List<WallpaperEntity> {
        require(prefix.endsWith('/'))
        val upper = prefix.dropLast(1) + '0' // '/' = U+002F, '0' = U+0030
        return WallpaperPageReader.seek(
            first = { bySourceRange(prefix, upper, "", it) },
            tied = { _, _ -> emptyList() },
            beyond = { last, n -> bySourceRange(prefix, upper, last.uri, n) },
        )
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: WallpaperEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entities: List<WallpaperEntity>): List<Long>

    @Update
    suspend fun update(entity: WallpaperEntity)

    @Update
    suspend fun updateAll(entities: List<WallpaperEntity>)

    @Query("DELETE FROM wallpapers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM wallpapers WHERE id IN (:ids)")
    suspend fun deleteIdBatch(ids: List<String>): Int

    @Transaction
    suspend fun deleteByIds(ids: List<String>): Int =
        ids.chunked(800).sumOf { deleteIdBatch(it) }

    @Query("SELECT COUNT(*) FROM wallpapers")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderPermission(entity: FolderPermissionEntity)

    @Query("DELETE FROM folder_permissions WHERE uri = :uri")
    suspend fun deleteFolderPermission(uri: String)

    @Query("SELECT * FROM folder_permissions ORDER BY lastAccessedAt ASC")
    suspend fun getOldestFolderPermissions(): List<FolderPermissionEntity>

    @Query("SELECT * FROM folder_permissions")
    suspend fun allFolderPermissions(): List<FolderPermissionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeatherInfo(entity: WeatherInfoEntity)

    @Query("SELECT * FROM weather_info WHERE id = :id LIMIT 1")
    suspend fun getWeatherInfo(id: String = "current"): WeatherInfoEntity?
}
