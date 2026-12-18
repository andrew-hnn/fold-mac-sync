package io.github.andrewhnn.recap

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream

internal object SnippetStore {
    private val namePattern = Regex("[A-Za-z0-9._-]+\\.wav")
    private val snippetCount = MutableStateFlow(0)
    val count = snippetCount.asStateFlow()

    fun isSnippetName(name: String) = namePattern.matches(name)

    fun receive(context: Context, name: String, input: InputStream) {
        val dir = directory(context) ?: throw IOException("Snippet storage unavailable")
        dir.mkdirs()
        val temp = File.createTempFile("snippet-", ".part", dir)
        try {
            temp.outputStream().use { input.copyTo(it) }
            synchronized(this) {
                if (!temp.renameTo(File(dir, name))) throw IOException("Could not publish $name")
                files(dir).sortedByDescending { it.name }.drop(40).forEach { it.delete() }
                snippetCount.value = files(dir).size
            }
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun refresh(context: Context) {
        snippetCount.value = files(directory(context)).size
    }

    @Synchronized
    fun clear(context: Context) {
        val dir = directory(context)
        files(dir).forEach { it.delete() }
        snippetCount.value = files(dir).size
    }

    private fun directory(context: Context) =
        context.getExternalFilesDir(null)?.let { File(it, "Recap/snippets") }

    private fun files(dir: File?) =
        dir?.listFiles { file -> file.isFile && isSnippetName(file.name) }.orEmpty()
}
