package com.nx.android.game.input

/**
 * Button style for the virtual controller.
 *
 * Bundled: theme texture bundled with the data package (the game-specific set, or its own default package).
 * Default: the app's default theme package (ergo, the light-blue translucent one—used for experimental ports and games without a dedicated theme).
 *
 * The style only changes "what is drawn," not "where it is, how big it is, or what it hits"—hit detection comes from the host-provided layout and is independent of the texture,
 * so changing the style does not alter input semantics.
 */
enum class PadStyle(val key: String) {
    /** Theme texture bundled with the data package */
    PACK("pack"),
    /** Default theme package in the app (ergo) */
    DEFAULT("default");

    companion object {
        /** Preference key prefix followed by the title ID (stored separately for each game) */
        const val KEY_PREFIX = "pad.style"

        /** Per-game preference key: the same game remembers its selected style */
        fun key(titleId: String?): String =
            if (titleId.isNullOrEmpty()) KEY_PREFIX else "$KEY_PREFIX.$titleId"

        /** Value stored in preferences → style; unrecognized values (unset or corrupt) fall back to bundled */
        fun of(value: String?): PadStyle = entries.firstOrNull { it.key == value } ?: PACK
    }
}
