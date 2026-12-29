package me.zephrynis.sprout

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebChromeClient.FileChooserParams
import android.widget.Toast

/** Has Android download a file, and show how far it is. */
fun download(context: Context, server: String, url: String, userAgent: String?, disposition: String?, type: String?) {
    val address = Uri.parse(url)
    if (address.scheme != "http" && address.scheme != "https") return
    val name = Links.fileName(url, disposition, type)
    val request = DownloadManager.Request(address)
        .setTitle(name)
        .setMimeType(type)
        .addRequestHeader("User-Agent", userAgent)
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
    // Whoever has the cookie is signed in, so nobody else gets it.
    if (Server.owns(server, address)) {
        CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
    }
    // The name becomes part of an address, where # and % mean something.
    val path = Uri.encode(name)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, path)
    } else {
        // The shared folder would need a permission there. The notification opens the file from here too.
        request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, path)
    }
    context.getSystemService(DownloadManager::class.java).enqueue(request)
    Toast.makeText(context, context.getString(R.string.downloading, name), Toast.LENGTH_SHORT).show()
}

/** Opens Android's own way to choose what a page asks for. */
fun chooserFor(wanted: FileChooserParams): Intent {
    val types = wanted.acceptTypes.filter { it.contains('/') }
    return Intent(Intent.ACTION_GET_CONTENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(types.singleOrNull() ?: "*/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, wanted.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
        .apply { if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray()) }
}

/** What people chose, or null if they went back. */
fun chosenFrom(answer: Intent?): Array<Uri>? {
    val several = answer?.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } }
    return (several ?: listOf(answer?.data))
        // A file:// address could make the app hand over files of its own.
        .filter { it?.scheme == "content" }
        .filterNotNull()
        .toTypedArray()
        .ifEmpty { null }
}
