package com.wallpaperhub.analysis

import com.wallpaperhub.data.db.MediaAnalysisEntity
import com.wallpaperhub.data.db.WallpaperEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Visual duplicate discovery over cached media_analysis fingerprints. */
class VisualDuplicateScanner(
    private val extractor: MediaSignalExtractor,
) {
    data class Group(
        val fingerprint: String,
        val kind: DuplicateKind,
        val wallpaperIds: List<String>,
        val similarity: Double,
        val totalBytes: Long,
    )

    data class ScanResult(
        val groups: List<Group>,
        val analysisRows: List<MediaAnalysisEntity>,
        val analyzed: Int,
        val reused: Int,
        val failed: Int,
    )

    suspend fun scan(
        wallpapers: List<WallpaperEntity>,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> },
    ): ScanResult = withContext(Dispatchers.Default) {
        val analysis = extractor.scan(wallpapers, requireVisualFingerprint = true, onProgress = onProgress)
        val rowsById = analysis.rows.associateBy { it.wallpaperId }
        val members = wallpapers.mapNotNull { entity ->
            val row = rowsById[entity.id] ?: return@mapNotNull null
            if (row.status != com.wallpaperhub.data.db.MediaAnalysisStatus.READY) return@mapNotNull null
            val hashes = MediaDigest.decodeHashSequence(row.visualHashSequence)
            if (hashes.isEmpty()) return@mapNotNull null
            DuplicateMember(
                wallpaperId = entity.id,
                sha256 = row.sha256,
                visualHashes = hashes,
                width = row.width ?: entity.width,
                height = row.height ?: entity.height,
                durationMs = row.durationMs ?: entity.duration,
                qualityScore = row.qualityScore,
                fileSizeBytes = row.sourceSizeBytes.coerceAtLeast(0L),
                inPlaylist = entity.inPlaylist,
                isFavorite = entity.isFavorite,
                cropRevision = entity.cropRevision,
                addedAt = entity.addedAt,
            )
        }
        if (members.size < 2) {
            return@withContext ScanResult(emptyList(), analysis.rows, analysis.analyzed, analysis.reused, analysis.failed)
        }

        val index = VisualPairIndex.group(members) { ensureActive() }
        val groups = mutableListOf<Group>()
        fun addCluster(cluster: VisualPairIndex.Cluster, kind: DuplicateKind, tag: String) {
            val ids = cluster.indices.map { members[it].wallpaperId }.sorted()
            groups += Group(
                fingerprint = tag + Integer.toHexString(ids.joinToString("|").hashCode()),
                kind = kind,
                wallpaperIds = ids,
                similarity = cluster.minimum,
                totalBytes = ids.sumOf { rowsById[it]?.sourceSizeBytes?.coerceAtLeast(0L) ?: 0L },
            )
        }
        index.high.forEach { addCluster(it, DuplicateKind.VISUAL_HIGH, "visual-high-") }
        index.possible.forEach { addCluster(it, DuplicateKind.VISUAL_POSSIBLE, "visual-possible-") }

        ScanResult(
            groups = groups
                .distinctBy { it.kind to it.wallpaperIds }
                .sortedWith(compareBy<Group> { if (it.kind == DuplicateKind.VISUAL_HIGH) 0 else 1 }.thenByDescending { it.similarity }.thenByDescending { it.totalBytes }),
            analysisRows = analysis.rows,
            analyzed = analysis.analyzed,
            reused = analysis.reused,
            failed = analysis.failed,
        )
    }
}
