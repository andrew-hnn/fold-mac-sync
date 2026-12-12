package io.github.andrewhnn.foldsync.shizuku

import android.app.ActivityManager
import android.content.AttributionSource
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.database.Cursor
import android.os.Bundle
import android.provider.OpenableColumns

/** Opens the URI granted to shell by ClipboardService. A Shizuku app_process is not registered as an
 * app with ActivityManager, so acquire the provider the same way as Android's shell content command. */
internal object ShellClipboardImage {
    private val managerInterface by lazy { Class.forName("android.app.IActivityManager") }
    private val manager by lazy { ActivityManager::class.java.getMethod("getService").invoke(null) }
    private val acquire by lazy {
        managerInterface.getMethod("getContentProviderExternal",
            String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
    }
    private val release by lazy {
        managerInterface.getMethod("removeContentProviderExternalAsUser",
            String::class.java, IBinder::class.java, Int::class.javaPrimitiveType)
    }
    private val open by lazy {
        Class.forName("android.content.IContentProvider").getMethod("openFile",
            AttributionSource::class.java, Uri::class.java, String::class.java,
            Class.forName("android.os.ICancellationSignal"))
    }
    private val query by lazy {
        Class.forName("android.content.IContentProvider").methods.firstOrNull { method ->
            method.name == "query" && method.parameterTypes.any { it == Uri::class.java } &&
                method.parameterTypes.any { it == Array<String>::class.java }
        }
    }

    fun read(uri: Uri, userId: Int): ParcelFileDescriptor? {
        val authority = uri.authority ?: return null
        val providerUser = authority.substringBefore('@').toIntOrNull() ?: userId
        val providerName = authority.substringAfter('@')
        val token = Binder()
        val holder = acquire.invoke(manager, providerName, providerUser, token, "FoldSync clipboard") ?: return null
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val attribution = AttributionSource.Builder(Process.myUid())
                .setPackageName("com.android.shell").build()
            return open.invoke(provider, attribution, uri, "r", null) as? ParcelFileDescriptor
        } finally {
            runCatching { release.invoke(manager, providerName, token, providerUser) }
        }
    }

    fun displayName(uri: Uri, userId: Int): String? = runCatching {
        val authority = uri.authority ?: return null
        val providerUser = authority.substringBefore('@').toIntOrNull() ?: userId
        val providerName = authority.substringAfter('@')
        val token = Binder()
        val holder = acquire.invoke(manager, providerName, providerUser, token, "FoldSync clipboard")
            ?: return null
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val method = query ?: return null
            val attribution = AttributionSource.Builder(Process.myUid())
                .setPackageName("com.android.shell").build()
            val arguments = method.parameterTypes.map { type ->
                when (type) {
                    AttributionSource::class.java -> attribution
                    String::class.java -> "com.android.shell"
                    Uri::class.java -> uri
                    Array<String>::class.java -> arrayOf(OpenableColumns.DISPLAY_NAME)
                    Bundle::class.java -> Bundle.EMPTY
                    else -> null
                }
            }.toTypedArray()
            (method.invoke(provider, *arguments) as? Cursor)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } finally {
            runCatching { release.invoke(manager, providerName, token, providerUser) }
        }
    }.getOrNull()
}
