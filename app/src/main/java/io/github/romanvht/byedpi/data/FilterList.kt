package io.github.romanvht.byedpi.data

/**
 * DNS blocklist. The content lives in `files/dns/lists/<id>.txt` (one domain per line),
 * this class only describes it.
 */
data class FilterList(
    val id: String,
    val name: String,
    val url: String,
    val category: String = "",
    val isActive: Boolean = false,
    val isBuiltIn: Boolean = false,
    val updatedAt: Long = 0L,
    val count: Int = 0,
    val etag: String? = null,
    val error: String? = null,
)
