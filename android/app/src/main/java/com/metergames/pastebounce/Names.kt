package com.metergames.pastebounce

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The name comes from the network, so it can never pick a folder or disguise what kind of file it is. */
fun cleanName(name: String): String {
    var clean = name.substringAfterLast('/').substringAfterLast('\\')
        .map { if (it < ' ' || it == '\u007F' || it in "<>:\"|?*" || it in FLIPS_DIRECTION) '_' else it }
        .joinToString("")
        .trim().trimStart('.').trimEnd('.', ' ')
    if (clean.all { it in "._ " }) clean = "file"

    // Android's limit is 255 bytes, and " (1)" or the time may still have to fit.
    val extension = extensionOf(clean)
    var stem = clean.removeSuffix(extension)
    while ((stem + extension).toByteArray().size > MAX_BYTES) stem = stem.dropLast(if (stem.last().isLowSurrogate()) 2 else 1)
    return stem + extension
}

/** "photo.jpg" becomes "photo 2026-12-31 18.30.05.123.jpg". */
fun withTime(name: String, time: LocalDateTime): String {
    val extension = extensionOf(name)
    return name.removeSuffix(extension) + time.format(DateTimeFormatter.ofPattern(" yyyy-MM-dd HH.mm.ss.SSS", Locale.ROOT)) + extension
}

private fun extensionOf(name: String) = name.substringAfterLast('.', "").takeIf { it.length in 1..20 }?.let { ".$it" }.orEmpty()

private const val MAX_BYTES = 200
private val FLIPS_DIRECTION = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')
