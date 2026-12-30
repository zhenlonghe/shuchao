package dev.zhenlong.reader.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher

/**
 * 书和字体固定放在这两处（用户 2026-12-30：只给自己这台设备用，不再有选目录的设置项）。
 * SAF 的授权必须由人点一次，所以重装后选择器直接停在这里，点「使用此文件夹」即可。
 */
val LIBRARY_FOLDER: Uri = internalStorage("Books")
val FONTS_FOLDER: Uri = internalStorage("Fonts")

private fun internalStorage(path: String): Uri =
    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$path")

/** 有些精简 ROM 没有系统文件选择器（DocumentsUI），SAF 一启动就抛异常：提示一句，别闪退。 */
fun <I> ManagedActivityResultLauncher<I, *>.launchOrToast(context: Context, input: I) {
    try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "这台设备没有系统文件选择器，无法选择文件夹", Toast.LENGTH_LONG).show()
    }
}
