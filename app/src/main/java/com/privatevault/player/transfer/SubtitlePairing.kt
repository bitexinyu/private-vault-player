package com.privatevault.player.transfer

/** 一个参与字幕配对的条目：目录键（null=目录未知）+ 不含扩展名的主文件名。 */
data class SubtitlePairingInput(
    val dirKey: String?,
    val baseName: String,
)

data class SubtitlePairingResult(
    /** 媒体下标 -> 按顺序配对的字幕下标。 */
    val mediaSubtitles: Map<Int, List<Int>>,
    val skippedSubtitleCount: Int,
)

/**
 * 字幕按“同目录键 + 同主文件名（大小写不敏感）”配对。
 * 任何歧义（同目录多个同名媒体；目录未知的多个同名媒体）一律不配对并计入跳过，
 * 避免把字幕串配到别的目录/别的媒体。
 */
object SubtitlePairing {
    fun pair(
        media: List<SubtitlePairingInput>,
        subtitles: List<SubtitlePairingInput>,
    ): SubtitlePairingResult {
        val mediaByDirAndBase = HashMap<Pair<String, String>, MutableList<Int>>()
        val mediaByBase = HashMap<String, MutableList<Int>>()
        media.forEachIndexed { index, item ->
            val base = item.baseName.lowercase()
            mediaByBase.getOrPut(base) { ArrayList() }.add(index)
            val dir = item.dirKey ?: return@forEachIndexed
            mediaByDirAndBase.getOrPut(dir.lowercase() to base) { ArrayList() }.add(index)
        }

        val paired = LinkedHashMap<Int, MutableList<Int>>()
        var skipped = 0
        subtitles.forEachIndexed { sIndex, subtitle ->
            val base = subtitle.baseName.lowercase()
            val dir = subtitle.dirKey
            val candidates = if (dir != null) {
                mediaByDirAndBase[dir.lowercase() to base].orEmpty()
            } else {
                // 目录未知时只有“全批次唯一同名媒体”才允许配对。
                mediaByBase[base].orEmpty()
            }
            if (candidates.size == 1) {
                paired.getOrPut(candidates[0]) { ArrayList() }.add(sIndex)
            } else {
                skipped += 1
            }
        }
        return SubtitlePairingResult(
            mediaSubtitles = paired.mapValues { it.value.toList() },
            skippedSubtitleCount = skipped,
        )
    }
}
