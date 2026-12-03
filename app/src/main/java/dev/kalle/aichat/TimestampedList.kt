package dev.kalle.aichat

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal object TimestampedList {
    const val KIND = "timestamped"
    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)

    fun display(item: CheckItem): String = item.timestampDraft ?: item.timestamp?.let {
        format.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
    } ?: " "

    fun edit(item: CheckItem, value: String): CheckItem {
        val parsed = runCatching { LocalDateTime.parse(value, format).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        return item.copy(timestamp = parsed ?: item.timestamp, timestampDraft = value.takeIf { parsed == null })
    }
}

// Selecting the type timestamps existing entries once; switching away keeps their metadata.
internal fun Note.withListKind(kind: String, now: Long = System.currentTimeMillis()): Note = copy(listKind = kind,
    items = if (kind == TimestampedList.KIND) items.map {
        if (!it.section && it.timestamp == null && it.timestampDraft == null) it.copy(timestamp = now) else it
    } else items)
