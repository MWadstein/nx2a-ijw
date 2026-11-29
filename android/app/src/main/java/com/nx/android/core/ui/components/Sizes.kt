package com.nx.android.core.ui.components

/**
 * A human-readable size: bytes → a format such as "3.2 GB".
 *
 * Both the library and Settings need to display sizes, so there is a single implementation here.
 */
fun sizeText(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
