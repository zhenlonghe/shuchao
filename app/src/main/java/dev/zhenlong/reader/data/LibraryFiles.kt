package dev.zhenlong.reader.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** 书库根目录（SAF 树）里 app 自己写的小文件：划线摘录、备份。写要有写入授权；目录不可用 / 没授权时抛异常或返回 false。 */
internal object LibraryFiles {
    /** 整份写；内容和现有的一样就不写。@return false = 建不出文件 */
    fun write(context: Context, tree: Uri, name: String, mime: String, text: String, legacyName: String? = null): Boolean {
        val resolver = context.contentResolver
        val existing = find(context, tree, name)
            ?: legacyName?.let { find(context, tree, it) }?.let { DocumentsContract.renameDocument(resolver, it, name) }
        if (existing != null && read(context, existing) == text) return true
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val target = existing ?: DocumentsContract.createDocument(resolver, rootDoc, mime, name) ?: return false
        resolver.openOutputStream(target, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return true
    }

    fun read(context: Context, tree: Uri, name: String): String? = find(context, tree, name)?.let { read(context, it) }

    private fun read(context: Context, file: Uri): String? = context.contentResolver.openInputStream(file)?.use { it.readBytes().toString(Charsets.UTF_8) }

    fun find(context: Context, tree: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        return null
    }
}
