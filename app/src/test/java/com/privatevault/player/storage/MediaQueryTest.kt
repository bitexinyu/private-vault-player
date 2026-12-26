package com.privatevault.player.storage

import com.privatevault.player.storage.db.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaQueryTest {

    @Test
    fun emptyFilter_usesWhitelistedColumnsAndLimitArgument() {
        val query = MediaQueryBuilder.build(
            filter = MediaFilter(),
            sort = MediaSort(MediaSortField.IMPORTED, descending = true),
            limit = 61,
        )
        assertTrue(query.sql.startsWith("SELECT m.* FROM media m WHERE m.deletedAt IS NULL ORDER BY m.createdAt DESC, m.id ASC LIMIT ?"))
        assertEquals(1, query.args.size)
        assertEquals(61, query.args[0])
    }

    @Test
    fun allFilters_areBoundAsParameters_notInterpolated() {
        val query = MediaQueryBuilder.build(
            filter = MediaFilter(
                search = "旅行照片",
                folderId = "folder-1",
                tagId = "tag-2",
                favoritesOnly = true,
            ),
            sort = MediaSort(MediaSortField.NAME, descending = false),
            limit = 10,
        )
        assertTrue(query.sql.contains("m.folderId = ?"))
        assertTrue(query.sql.contains("mt.tagId = ?"))
        assertTrue(query.sql.contains("m.isFavorite = 1"))
        assertTrue(query.sql.contains("LIKE ? ESCAPE '\\'"))
        assertTrue(query.sql.contains("ORDER BY m.displayName COLLATE NOCASE ASC, m.id ASC LIMIT ?"))
        // 用户输入不得进入 SQL 文本
        assertFalse(query.sql.contains("旅行照片"))
        assertFalse(query.sql.contains("folder-1"))
        assertFalse(query.sql.contains("tag-2"))
        assertEquals(5, query.args.size)
        assertEquals("folder-1", query.args[0])
        assertEquals("tag-2", query.args[1])
        assertEquals("%旅行照片%", query.args[2])
        assertEquals("%旅行照片%", query.args[3])
        assertEquals(10, query.args[4])
    }

    @Test
    fun searchWildcardsAndBackslash_areEscaped() {
        val query = MediaQueryBuilder.build(
            MediaFilter(search = "50%_\\x"),
            MediaSort(MediaSortField.SIZE, descending = true),
            limit = 5,
        )
        assertEquals("%50\\%\\_\\\\x%", query.args[0])
        assertEquals("%50\\%\\_\\\\x%", query.args[1])
        assertEquals("m.sizeBytes DESC", query.sql.substringAfter("ORDER BY ").substringBefore(", m.id"))
    }

    @Test
    fun searchIgnoresBlankInput() {
        val query = MediaQueryBuilder.build(MediaFilter(search = "   "), MediaSort(), 20)
        assertFalse(query.sql.contains("LIKE"))
        assertEquals(1, query.args.size)
    }

    @Test
    fun allSortFields_mapToWhitelistedColumnsOnly() {
        val expected = mapOf(
            MediaSortField.IMPORTED to "m.createdAt",
            MediaSortField.NAME to "m.displayName COLLATE NOCASE",
            MediaSortField.SIZE to "m.sizeBytes",
            MediaSortField.DURATION to "m.durationMs",
        )
        for ((field, column) in expected) {
            val query = MediaQueryBuilder.build(MediaFilter(), MediaSort(field, descending = false), 3)
            assertTrue(query.sql.contains("ORDER BY $column ASC, m.id ASC LIMIT ?"))
        }
        assertEquals(4, MediaSortField.entries.size)
    }

    @Test
    fun sortEncoding_roundTripsAndRejectsUnknownValues() {
        for (field in MediaSortField.entries) {
            for (desc in listOf(true, false)) {
                val sort = MediaSort(field, desc)
                assertEquals(sort, MediaSort.decode(sort.encode()))
            }
        }
        assertEquals(MediaSort(), MediaSort.decode(null))
        assertEquals(MediaSort(), MediaSort.decode("garbage"))
        assertEquals(MediaSort(), MediaSort.decode("NAME; DROP TABLE media"))
        assertEquals(MediaSort(), MediaSort.decode("NAME:sideways"))
    }

    @Test
    fun limitMustBePositive() {
        var thrown = false
        try {
            MediaQueryBuilder.build(MediaFilter(), MediaSort(), 0)
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun kindFilter_bindsImageOrVideoTypeAsParameter() {
        val imageQuery = MediaQueryBuilder.build(
            filter = MediaFilter(kind = MediaType.IMAGE),
            sort = MediaSort(),
            limit = 10,
        )
        assertTrue(imageQuery.sql.contains("m.type = ?"))
        assertTrue(imageQuery.args.contains(MediaType.IMAGE))
        assertFalse(imageQuery.sql.contains(MediaType.IMAGE))

        val videoQuery = MediaQueryBuilder.build(
            filter = MediaFilter(kind = MediaType.VIDEO, favoritesOnly = true),
            sort = MediaSort(),
            limit = 10,
        )
        assertTrue(videoQuery.sql.contains("m.type = ?"))
        assertTrue(videoQuery.sql.contains("m.isFavorite = 1"))
        assertTrue(videoQuery.args.contains(MediaType.VIDEO))
        assertEquals(2, videoQuery.args.size)
    }

    @Test
    fun folderOrTagFilter_canBeCombinedWithFavorite() {
        val query = MediaQueryBuilder.build(
            MediaFilter(folderId = "f", favoritesOnly = true),
            MediaSort(MediaSortField.DURATION, descending = true),
            limit = 100,
        )
        assertTrue(query.sql.contains("m.folderId = ?"))
        assertTrue(query.sql.contains("m.isFavorite = 1"))
        assertTrue(query.args.contains("f"))
        assertEquals(2, query.args.size)
    }
}
