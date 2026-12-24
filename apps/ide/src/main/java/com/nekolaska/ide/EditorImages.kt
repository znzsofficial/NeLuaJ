package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.config.ProjectBitmap
import com.nekolaska.editor.ProjectSettingsDraft
import com.nekolaska.layout.ImageAsset
import com.nekolaska.layout.PhotoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Images are picked with a temporary grant. The decoded preview, disk path and
 * reversible JSON edit have separate lifetimes and never replace another asset. */
internal class EditorImages(private val screen: EditorActivity) {
    private val session get() = screen.session
    private var pending: Uri? = null
    private val pick = screen.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        pending = it
        receive()
    }

    fun browse() = screen.manageResources(ResourceIndex.Kind.IMAGE)

    fun importImage() {
        try { pick.launch(arrayOf("image/png", "image/jpeg", "image/webp")) }
        catch (e: Exception) { screen.message("无法选择图片", e.summary()) }
    }

    fun open(path: String) = screen.operation("预览图片") {
        val image = session.images { read(path) }.await()
        val picture = withContext(Dispatchers.Default) { decode(image.bytes) }
        preview(picture, image)
    }

    private fun decode(bytes: ByteArray) = ProjectBitmap.decode(bytes, ImageAsset.PHOTO_PIXELS)

    // A recreated Activity may get its result while the project is still opening.
    fun receive() {
        val uri = pending ?: return
        if (!screen.ready()) return
        pending = null
        val resolver = screen.contentResolver
        screen.operation("读取图片") {
            require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
                uri.authority != screen.packageName + ".fileprovider") { "请选择文档提供方中的图片" }
            val (bytes, picture) = withContext(Dispatchers.IO) {
                val data = requireNotNull(resolver.openInputStream(uri)) { "无法读取所选图片" }.use { input ->
                    val out = ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val size = input.read(chunk)
                        if (size < 0) break
                        require(size > 0 && out.size() + size <= ImageAsset.MAX_BYTES) { "图片为空或超过 4 MiB" }
                        out.write(chunk, 0, size)
                    }
                    out.toByteArray()
                }
                coroutineContext.ensureActive()
                data to decode(data)
            }
            Form(screen, "导入图片", "保存到 assets", "${details(picture)}\n只需填写文件名，后缀自动添加。已有文件不会被替换。",
                listOf(Input("名称", if (picture.canBeIcon()) "icon" else "picture"))) { form, fields ->
                if (!screen.ready()) return@Form
                form.busy(true)
                val name = ProjectImages.importName(fields.single(), picture.extension)
                screen.operation("导入图片", failure = { form.error(it.summary()) }) {
                    val image = session.images { add(name, bytes) }.await()
                    form.close()
                    preview(picture, image)
                }
            }
        }
    }

    private fun details(info: ProjectBitmap) =
        "${info.extension.uppercase()} 图片（${info.width} × ${info.height}）"

    private fun preview(info: ProjectBitmap, image: ProjectImages.Image) {
        val content = screen.stack().apply {
            pad(18, 8)
            place(PhotoView(context).apply {
                setImageBitmap(info.bitmap)
                contentDescription = image.path
            }, FILL, screen.dp(246))
            val canSet = info.canBeIcon() && image.path.endsWith(".png", ignoreCase = true)
            val rule = if (canSet) "" else "\n图标需为不超过 2048 × 2048 的 PNG。"
            place(screen.label(details(info) + rule, 13, github.znzsofficial.neluaj.R.color.subtle).apply {
                pad(0, 10)
            })
        }
        val dialog = MaterialAlertDialogBuilder(screen).setTitle(image.path).setView(content)
            .setNeutralButton("复制路径") { _, _ ->
                screen.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("asset", image.path))
                screen.note("已复制图片路径")
            }.setNegativeButton("关闭", null)
        if (info.canBeIcon() && image.path.endsWith(".png", ignoreCase = true))
            dialog.setPositiveButton("设为图标") { _, _ -> applyIcon(image) }
        dialog.show()
    }

    private fun applyIcon(image: ProjectImages.Image) {
        val config = screen.root.resolve("nelua.json")
        screen.open(config) {
            screen.pane.post {
                if (!screen.ready() || screen.file != config) return@post
                val before = screen.buffer()
                val id = screen.revision
                screen.operation("选择图标") {
                    val edit = session.images {
                        check(current(image)) { "图片已变更，请重新打开预览" }
                        val draft = ProjectSettingsDraft(before.text)
                        draft.edit(draft.initial.copy(icon = image.path))
                    }.await()
                    if (!screen.current(id)) return@operation
                    if (edit == null) screen.note("当前正在使用这张图标")
                    else if (screen.pane.replaceOffsets(edit.start, edit.start + edit.length, edit.replacement)) {
                        screen.pane.selectOffsets(edit.start, edit.start)
                        screen.note("已修改图标路径，请保存 nelua.json")
                    }
                }
            }
        }
    }
}
