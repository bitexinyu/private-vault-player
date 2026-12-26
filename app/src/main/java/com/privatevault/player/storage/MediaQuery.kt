package com.privatevault.player.storage

data class MediaFilter(
    val search: String = "",
    val folderId: String? = null,
    val tagId: String? = null,
    val favoritesOnly: Boolean = false,
    /** null=全部；MediaType.IMAGE / MediaType.VIDEO。 */
    val kind: String? = null,
)

enum class MediaSortField(val sqlColumn: String) {
    IMPORTED("m.createdAt"),
    NAME("m.displayName COLLATE NOCASE"),
    SIZE("m.sizeBytes"),
    DURATION("m.durationMs"),
}

data class MediaSort(
    val field: MediaSortField = MediaSortField.IMPORTED,
    val descending: Boolean = true,
) {
    fun encode(): String = "${field.name}:${if (descending) "desc" else "asc"}"

    companion object {
        fun decode(value: String?): MediaSort {
            if (value.isNullOrBlank()) return MediaSort()
            val parts = value.split(":", limit = 2)
            if (parts.size != 2) return MediaSort()
            val field = MediaSortField.entries.firstOrNull { it.name == parts[0] } ?: return MediaSort()
            val descending = when (parts[1]) {
                "asc" -> false
                "desc" -> true
                else -> return MediaSort()
            }
            return MediaSort(field, descending)
        }
    }
}

data class MediaQuerySql(
    val sql: String,
    val args: Array<Any?>,
)

/**
 * 生成“未删除媒体”的分页查询。排序字段只来自 [MediaSortField] 白名单，
 * 搜索、文件夹、标签、收藏全部使用绑定参数，避免 SQL 注入。
 */
object MediaQueryBuilder {
    fun build(filter: MediaFilter, sort: MediaSort, limit: Int): MediaQuerySql {
        require(limit >= 1) { "limit must be positive" }
        val where = StringBuilder("m.deletedAt IS NULL")
        val args = ArrayList<Any?>()

        filter.folderId?.let {
            where.append(" AND m.folderId = ?")
            args.add(it)
        }
        filter.tagId?.let {
            where.append(
                " AND EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tagId = ?)",
            )
            args.add(it)
        }
        filter.kind?.let {
            where.append(" AND m.type = ?")
            args.add(it)
        }
        if (filter.favoritesOnly) {
            where.append(" AND m.isFavorite = 1")
        }
        val keyword = filter.search.trim()
        if (keyword.isNotEmpty()) {
            val pattern = "%${escapeLike(keyword)}%"
            where.append(
                " AND (m.displayName LIKE ? ESCAPE '\\' OR EXISTS (" +
                    "SELECT 1 FROM media_tag mt2 JOIN tags t ON t.id = mt2.tagId " +
                    "WHERE mt2.mediaId = m.id AND t.name LIKE ? ESCAPE '\\'))",
            )
            args.add(pattern)
            args.add(pattern)
        }

        val direction = if (sort.descending) "DESC" else "ASC"
        val orderBy = "${sort.field.sqlColumn} $direction, m.id ASC"
        args.add(limit)
        val sql = "SELECT m.* FROM media m WHERE $where ORDER BY $orderBy LIMIT ?"
        return MediaQuerySql(sql = sql, args = args.toTypedArray())
    }

    internal fun escapeLike(input: String): String = buildString {
        for (ch in input) {
            when (ch) {
                '\\' -> append("\\\\")
                '%' -> append("\\%")
                '_' -> append("\\_")
                else -> append(ch)
            }
        }
    }
}
