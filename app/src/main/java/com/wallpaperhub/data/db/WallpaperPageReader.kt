package com.wallpaperhub.data.db

/**
 * Reassembles large logical result sets from bounded SQLite reads.
 *
 * WallpaperHub libraries can contain many thousands of rows. Reading the complete 18-column
 * WallpaperEntity set through one Android CursorWindow has crashed on-device at a window boundary.
 * Keeping every physical query small avoids coupling library size to CursorWindow capacity while
 * preserving the same logical ordering supplied by the DAO page query.
 */
internal object WallpaperPageReader {
    const val DEFAULT_PAGE_SIZE = 256

    /**
     * Seek instead of discarding all previous pages for every read. SQLite 3.9 on API 24
     * cannot compare tuples. Drain the tie at the boundary, then advance the primary key.
     * Comparisons stay in SQLite (binary order need not equal UTF-16 string comparison).
     * The caller must hold the same transaction for all three queries.
     */
    suspend fun <T> seek(
        pageSize: Int = DEFAULT_PAGE_SIZE,
        first: suspend (Int) -> List<T>,
        tied: suspend (T, Int) -> List<T>,
        beyond: suspend (T, Int) -> List<T>,
    ): List<T> {
        require(pageSize > 0)
        val rows = ArrayList<T>()
        var page = first(pageSize)
        while (true) {
            check(page.size <= pageSize)
            rows.addAll(page)
            if (page.size < pageSize) return rows
            val last = page.last()
            val tail = tied(last, pageSize)
            check(tail.size <= pageSize)
            if (tail.size == pageSize) {
                page = tail
                continue
            }
            rows.addAll(tail)
            page = beyond(last, pageSize)
        }
    }

    suspend fun <T> readAll(
        pageSize: Int = DEFAULT_PAGE_SIZE,
        loadPage: suspend (limit: Int, offset: Int) -> List<T>,
    ): List<T> {
        require(pageSize > 0) { "pageSize must be positive" }
        val result = ArrayList<T>()
        var offset = 0

        while (true) {
            val page = loadPage(pageSize, offset)
            check(page.size <= pageSize) { "Page loader returned more rows than requested" }
            result.addAll(page)
            if (page.size < pageSize) return result
            offset += page.size
        }
    }
}
