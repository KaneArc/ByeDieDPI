package io.github.romanvht.byedpi.utility

import android.content.Context
import java.io.File

/**
 * Locations of DNS engine data. Everything lives in the app private files directory,
 * which is shared by the UI process and the native process.
 */
object DnsStorage {
    fun dir(context: Context): File = File(context.filesDir, "dns").apply { mkdirs() }

    fun listsDir(context: Context): File = File(dir(context), "lists").apply { mkdirs() }

    fun listFile(context: Context, id: String): File = File(listsDir(context), "${id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }}.txt")

    fun hostsFile(context: Context): File = File(dir(context), "hosts.txt")

    fun indexFile(context: Context): File = File(dir(context), "lists.json")

    /** Changes whenever lists, their activation flags or custom rules change. */
    fun stamp(context: Context): Long {
        var stamp = 17L
        val files = listOf(hostsFile(context), indexFile(context)) + (listsDir(context).listFiles()?.sortedBy { it.name } ?: emptyList())
        for (file in files) {
            stamp = stamp * 31 + file.lastModified()
            stamp = stamp * 31 + file.length()
        }
        return stamp
    }

    /** Writes through a temporary file so readers never see a half written file. */
    fun writeAtomic(target: File, write: (File) -> Unit) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            write(temp)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) throw java.io.IOException("Cannot replace ${target.name}")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
