package org.luaj.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import com.androlua.LuaActivity
import org.luaj.LuaFunction
import org.luaj.LuaString
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.Varargs
import org.luaj.lib.VarArgFunction
import java.io.ByteArrayOutputStream
import java.io.InputStream
import androidx.core.net.toUri
import com.nekolaska.ktx.byteLength
import com.nekolaska.ktx.bytes
import com.nekolaska.ktx.offset
import com.nekolaska.ktx.toLuaInstance
import org.luaj.lib.OneArgFunction

class saf(private val context: LuaActivity) {
    private fun LuaFunction.safeCall(arg: LuaValue): LuaValue {
        return try {
            this.call(arg)
        } catch (e: Exception) {
            context.sendError("saf callback", e)
            LuaValue.NIL
        }
    }

    private var rootUri: Uri? = null
    private val PREF_KEY = "_DOCUMENT_TREE"

    // 回调持有者
    private var onSelectCallback: LuaFunction? = null
    // 打开和创建文档的启动器共用宿主的待处理结果槽。
    private var pendingDocumentResult: ((Uri?) -> Unit)? = null

    // 注册 Launcher (必须在 Activity 初始化阶段完成)
    private val treeLauncher: ActivityResultLauncher<Intent>
    private val docLauncher: ActivityResultLauncher<Intent>
    private val createLauncher: ActivityResultLauncher<Intent>

    init {
        // 1. 恢复之前保存的 URI
        val savedUriStr = context.getSharedData(PREF_KEY, null) as? String
        if (!savedUriStr.isNullOrEmpty()) {
            try {
                rootUri = savedUriStr.toUri()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // 2. 注册选择目录的回调 (使用 LuaActivity.resultLauncher)
        treeLauncher = context.resultLauncher(object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                val result = args.arg1().checkuserdata(ActivityResult::class.java) as ActivityResult
                handleTreeResult(result)
                return NIL
            }
        })

        // 3. 注册打开与创建文件的共用回调
        val documentResultCallback = object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                val result = args.arg1().checkuserdata(ActivityResult::class.java) as ActivityResult
                handleDocumentResult(result)
                return NIL
            }
        }
        docLauncher = context.resultLauncher(documentResultCallback)
        createLauncher = context.resultLauncher(documentResultCallback)
    }

    // --- 核心功能实现 ---

    fun get(): Uri? = rootUri

    /**
     * 选择目录
     */
    fun select(callback: LuaFunction) {
        this.onSelectCallback = callback
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        treeLauncher.launch(intent)
    }

    private fun handleTreeResult(result: ActivityResult) {
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri != null) {
                val takeFlags =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                try {
                    context.contentResolver.takePersistableUriPermission(uri, takeFlags)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                rootUri = uri
                context.setSharedData(PREF_KEY, uri.toString())
                onSelectCallback?.safeCall(uri.toLuaInstance())
            } else {
                onSelectCallback?.safeCall(LuaValue.NIL)
            }
        } else {
            onSelectCallback?.safeCall(LuaValue.NIL)
        }
        onSelectCallback = null
    }

    /**
     * 列出文件 (无需 Launcher，直接查询 ContentProvider)
     */
    fun list(callback: LuaFunction) {
        val uri = rootUri
        if (uri == null) {
            // 没权限时先请求权限
            select(object : OneArgFunction() {
                override fun call(arg: LuaValue): LuaValue {
                    if (!arg.isnil()) list(callback)
                    return NIL
                }
            })
            return
        }

        try {
            // 必须使用 getTreeDocumentId 获取根目录 ID
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(uri, docId)

            val fileList = LuaTable()
            var index = 1

            val cursor = context.contentResolver.query(
                childrenUri,
                arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_SIZE
                ),
                null, null, null
            )

            cursor?.use {
                while (it.moveToNext()) {
                    val childDocId = it.getString(0) // 获取子文件的 ID
                    val name = it.getString(1)
                    val mime = it.getString(2)
                    val size = it.getLong(3)

                    // 构建子文件的完整 URI
                    val fileUri = DocumentsContract.buildDocumentUriUsingTree(uri, childDocId)

                    val fileInfo = LuaTable().apply {
                        set("name", name)
                        set("uri", fileUri.toString())
                        set("mime", mime)
                        set("size", LuaValue.valueOf(size.toDouble()))
                        set("isDirectory", LuaValue.valueOf(mime == Document.MIME_TYPE_DIR))
                    }
                    fileList.set(index++, fileInfo)
                }
            }
            callback.safeCall(fileList)

        } catch (e: Exception) {
            e.printStackTrace()
            // 调试用：打印具体错误
            // android.util.Log.e("SAF", "List error: " + e.message)
            callback.safeCall(LuaValue.NIL)
        }
    }

    /**
     * 读取 Tree 内的文件
     */
    fun read(fileName: String): LuaValue {
        val uri = rootUri ?: return LuaValue.NIL
        val targetUri = findFileUri(uri, fileName) ?: return LuaValue.NIL
        return readFileFromUri(targetUri)
    }

    /**
     * 调用系统选择器读取文件
     */
    fun read(callback: LuaFunction) {
        launchOpenDocument("*/*") { uri ->
            callback.safeCall(uri?.let(::readFileFromUri) ?: LuaValue.NIL)
        }
    }

    /**
     * 调用系统选择器获取文档 URI，不读取文件内容
     */
    fun pickDocument(mimeType: String, callback: LuaFunction) {
        launchOpenDocument(mimeType, documentUriCallback(callback))
    }

    /**
     * 保存内容到 Tree 内的文件
     */
    fun save(fileName: String, content: LuaString): LuaValue {
        val uri = rootUri
        if (uri == null) {
            // 如果没有权限，引导用户去授权
            select(object : OneArgFunction() {
                override fun call(arg: LuaValue): LuaValue {
                    if (!arg.isnil()) save(fileName, content)
                    return NIL
                }
            })
            return LuaValue.FALSE
        }

        try {
            // 1. 尝试查找现有文件
            var targetUri = findFileUri(uri, fileName)

            // 2. 如果文件不存在，则创建
            if (targetUri == null) {
                // [关键修复]：必须将 TreeUri 转换为 DocumentUri 才能作为父目录使用
                val docId = DocumentsContract.getTreeDocumentId(uri)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)

                // 根据文件名后缀猜测 MIME 类型，默认为 text/plain
                val mimeType = getMimeType(fileName)

                targetUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri, // 这里传入转换后的 DocumentUri
                    mimeType,
                    fileName
                )
            }

            // 3. 写入内容
            if (targetUri != null) {
                return LuaValue.valueOf(writeFileToUri(targetUri, content))
            }
        } catch (e: Exception) {
            e.printStackTrace()
            // 可以在这里加个 Log 或者 Toast 方便调试
            // android.util.Log.e("Saf", "Save error: " + e.message)
        }
        return LuaValue.FALSE
    }

    // --- 辅助方法 ---

    /**
     * 简单的 MIME 类型推断
     */
    /**
     * 根据文件名后缀自动获取 MimeType
     * 默认为 "application/octet-stream" (二进制流)，比 "text/plain" 更安全
     */
    private fun getMimeType(fileName: String): String {
        val extension = MimeTypeMap.getFileExtensionFromUrl(fileName)
        if (extension != null) {
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
            if (type != null) {
                return type
            }
        }
        // 如果是 .lua 文件，系统可能不识别，手动指定一下
        if (fileName.endsWith(".lua", true)) return "text/plain"

        // 默认返回二进制流，这样系统通常允许保存为任意类型
        return "application/octet-stream"
    }

    /**
     * 调用系统创建文件界面保存
     */
    fun save(fileName: String, content: LuaString, callback: LuaFunction) {
        launchCreateDocument(fileName, getMimeType(fileName)) { uri ->
            if (uri != null) {
                try {
                    callback.safeCall(LuaValue.valueOf(writeFileToUri(uri, content)))
                } catch (e: Exception) {
                    e.printStackTrace()
                    callback.safeCall(LuaValue.FALSE)
                }
            } else {
                callback.safeCall(LuaValue.FALSE)
            }
        }
    }

    /**
     * 调用系统选择器创建文档，返回 URI，不写入文件内容
     */
    fun createDocument(fileName: String, mimeType: String, callback: LuaFunction) {
        launchCreateDocument(fileName, mimeType, documentUriCallback(callback))
    }

    // --- 内部工具 ---

    private fun launchOpenDocument(mimeType: String, onResult: (Uri?) -> Unit) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
        }
        launchDocument(docLauncher, intent, onResult)
    }

    private fun launchCreateDocument(fileName: String, mimeType: String, onResult: (Uri?) -> Unit) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        launchDocument(createLauncher, intent, onResult)
    }

    private fun launchDocument(
        launcher: ActivityResultLauncher<Intent>,
        intent: Intent,
        onResult: (Uri?) -> Unit
    ) {
        check(pendingDocumentResult == null) { "Previous activity result is still pending" }
        pendingDocumentResult = onResult
        try {
            launcher.launch(intent)
        } catch (e: Throwable) {
            if (pendingDocumentResult === onResult) pendingDocumentResult = null
            throw e
        }
    }

    private fun handleDocumentResult(result: ActivityResult) {
        val onResult = pendingDocumentResult ?: return
        pendingDocumentResult = null
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        onResult(uri)
    }

    private fun documentUriCallback(callback: LuaFunction): (Uri?) -> Unit = { uri ->
        val contentUri = uri?.takeIf { it.scheme == "content" }
        callback.safeCall(contentUri?.toLuaInstance() ?: LuaValue.NIL)
    }

    private fun writeFileToUri(uri: Uri, content: LuaString): Boolean {
        val stream = context.contentResolver.openOutputStream(uri, "wt") ?: return false
        stream.use { it.write(content.bytes, content.offset, content.byteLength) }
        return true
    }

    private fun readFileFromUri(uri: Uri): LuaValue {
        return try {
            context.contentResolver.openInputStream(uri)?.use {
                LuaString.valueOf(readAllBytes(it))
            } ?: LuaValue.NIL
        } catch (e: Exception) {
            e.printStackTrace()
            LuaValue.NIL
        }
    }

    fun exists(fileName: String): Boolean {
        val uri = rootUri ?: return false
        return findFileUri(uri, fileName) != null
    }

    fun mkdir(dirName: String): Boolean {
        val uri = rootUri ?: return false
        if (exists(dirName)) return false // 已存在

        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)

            DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                Document.MIME_TYPE_DIR, // 关键：指定 MIME 类型为文件夹
                dirName
            ) != null
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun delete(fileName: String): Boolean {
        val uri = rootUri ?: return false
        val targetUri = findFileUri(uri, fileName) ?: return false

        return try {
            DocumentsContract.deleteDocument(context.contentResolver, targetUri)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun type(fileName: String): LuaValue {
        val uri = rootUri ?: return LuaValue.NIL
        val targetUri = findFileUri(uri, fileName) ?: return LuaValue.NIL

        return try {
            val cursor = context.contentResolver.query(
                targetUri,
                arrayOf(Document.COLUMN_MIME_TYPE),
                null, null, null
            )
            var type = "file"
            cursor?.use {
                if (it.moveToFirst()) {
                    val mime = it.getString(0)
                    if (mime == Document.MIME_TYPE_DIR) {
                        type = "directory"
                    }
                }
            }
            LuaValue.valueOf(type)
        } catch (_: Exception) {
            LuaValue.NIL
        }
    }

    fun rename(oldName: String, newName: String): Boolean {
        val uri = rootUri ?: return false
        val targetUri = findFileUri(uri, oldName) ?: return false

        return try {
            // 注意：renameDocument 实际上是重命名 Display Name
            DocumentsContract.renameDocument(context.contentResolver, targetUri, newName) != null
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun findFileUri(treeUri: Uri, displayName: String): Uri? {
        // 使用正确的 ID 构建查询子文件的 URI
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)

        val cursor = context.contentResolver.query(
            childrenUri,
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )
        cursor?.use {
            while (it.moveToNext()) {
                val name = it.getString(1)
                if (name == displayName) {
                    val fileId = it.getString(0)
                    // 构建找到的文件的 URI
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, fileId)
                }
            }
        }
        return null
    }

    private fun readAllBytes(inputStream: InputStream): ByteArray {
        val buffer = ByteArrayOutputStream()
        val data = ByteArray(4096)
        var nRead: Int
        while (inputStream.read(data, 0, data.size).also { nRead = it } != -1) {
            buffer.write(data, 0, nRead)
        }
        return buffer.toByteArray()
    }
}
