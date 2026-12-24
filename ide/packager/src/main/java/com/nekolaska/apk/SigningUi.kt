package com.nekolaska.apk

import android.content.res.ColorStateList
import android.net.Uri
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Passwords live for one operation. Only the encrypted archive survives the SAF save dialog. */
internal class SigningUi(private val screen: NeLuaPackActivity) {
    private var prompt: AlertDialog? = null
    private var archive: ByteArray? = null
    private var picking = false
    private val select = screen.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!picking) return@registerForActivityResult
        picking = false
        if (uri != null && screen.activeResult) {
            if (uri.scheme == "content") credentials(uri) else screen.notice("请选择系统文档中的 PKCS12 文件")
        }
    }
    private val backup = screen.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-pkcs12")
    ) { uri ->
        val bytes = archive ?: return@registerForActivityResult
        archive = null
        if (uri == null) {
            bytes.fill(0)
            screen.notice("已取消备份，新密钥已丢弃。原 APK 未变。")
            return@registerForActivityResult
        }
        val accepted = screen.action("正在备份并回读密钥…", "备份未通过验证，请勿使用该文件。原 APK 未变。") {
            try {
                val handoff = withContext(Dispatchers.IO) {
                    val job = coroutineContext
                    screen.requireDocument(uri)
                    val resolver = screen.contentResolver
                    val expected = DocumentHandoff(bytes.size.toLong(),
                        MessageDigest.getInstance("SHA-256").digest(bytes).hexString())
                    if (expected.backup(bytes, { job.ensureActive() }, { resolver.openInputStream(uri) },
                            { resolver.openOutputStream(uri, "wt") })) expected else null
                }
                if (handoff == null) {
                    screen.notice("目标已有内容或无法确认是空文件，未写入新密钥。请重新生成并选择新文件。")
                    return@action
                }
                screen.notice("备份已验证。请保管好密钥和密码。")
                if (!screen.isFinishing) credentials(uri, handoff)
            } finally {
                bytes.fill(0)
            }
        }
        if (!accepted) bytes.fill(0)
    }

    fun open() {
        // Providers often identify .p12 and .pfx as generic binary files.
        picking = true
        try { select.launch(arrayOf("*/*")) }
        catch (_: Exception) { picking = false; screen.notice("无法打开系统文件选择器") }
    }

    fun generate() = credentials(null)

    fun close() {
        prompt?.dismiss()
        archive?.fill(0)
        archive = null
    }

    private fun credentials(uri: Uri?, backupProof: DocumentHandoff? = null) {
        val create = uri == null
        val verified = backupProof != null
        val pad = (24 * screen.resources.displayMetrics.density).toInt()
        val palette = PackColors(screen)
        val builder = MaterialAlertDialogBuilder(screen)
        val context = builder.context
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        form.addView(MaterialTextView(context).apply {
            setTextColor(palette.subtle)
            textSize = 14f
            text = when {
                create -> "请输入 8 至 1024 位密码。请将备份保存在安全位置，遗失密钥或密码将无法继续更新应用。"
                verified -> "已核对备份文件。重新输入密码即可为当前 APK 签名，也可取消后再导入。"
                else -> "选择含私钥的 PKCS12 文件，最大 2 MiB。仅一个私钥时可留空别名。密码只用于本次签名。"
            }
        })
        fun field(label: String, secret: Boolean, hidden: Boolean = false): TextInputLayout {
            val box = TextInputLayout(context).apply {
                hint = label
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                isSaveEnabled = false
                defaultHintTextColor = ColorStateList.valueOf(palette.subtle)
                hintTextColor = ColorStateList.valueOf(palette.primary)
                boxStrokeColor = palette.primary
                setErrorTextColor(ColorStateList.valueOf(palette.error))
                if (hidden) visibility = View.GONE
            }
            box.addView(TextInputEditText(box.context).apply {
                setTextColor(palette.ink)
                isSaveEnabled = false
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
                if (secret) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }, -1, -2)
            form.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad * 2 / 3 })
            return box
        }
        val aliasBox = field("私钥别名", false, verified)
        val passwordBox = field("密钥库密码", true)
        val secondBox = field(if (create) "再次输入密码" else "私钥密码（与密钥库相同可留空）", true, verified)
        val alias = requireNotNull(aliasBox.editText)
        val password = requireNotNull(passwordBox.editText)
        val second = requireNotNull(secondBox.editText)
        if (create) alias.setText("release")
        (builder.background as? MaterialShapeDrawable)?.fillColor = ColorStateList.valueOf(palette.paper)
        val dialog = builder
            .setCustomTitle(MaterialTextView(context).apply {
                text = if (create) "生成 PKCS12" else "使用 PKCS12 签名"
                textSize = 22f
                setTextColor(palette.ink)
                setPadding(pad, pad, pad, 0)
            })
            .setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton(if (create) "生成并备份" else "重新签名", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        prompt = dialog
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            @Suppress("DEPRECATION")
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener {
            password.text.clear()
            second.text.clear()
            if (prompt === dialog) prompt = null
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(palette.primary)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(palette.primary)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            aliasBox.error = null
            passwordBox.error = null
            secondBox.error = null
            // A store can contain both "release" and " release". Only an empty field means automatic.
            val name = alias.text.toString()
            if (create && !name.matches(Regex("[A-Za-z0-9._-]{1,64}"))) {
                aliasBox.error = "请使用 1 至 64 个英文字母、数字或 . _ -"
                alias.requestFocus()
                return@setOnClickListener
            }
            if (password.length() > 1024 || create && password.length() < 8) {
                passwordBox.error = if (create) "请输入 8 至 1024 位密码" else "密码最多 1024 位"
                password.requestFocus()
                return@setOnClickListener
            }
            if (second.length() > 1024) {
                secondBox.error = "密码最多 1024 位"
                second.requestFocus()
                return@setOnClickListener
            }
            fun chars(box: EditText) = CharArray(box.length()) { box.text[it] }
            val pass = chars(password)
            val keyPass = chars(second)
            if (create && !pass.contentEquals(keyPass)) {
                pass.fill('\u0000')
                keyPass.fill('\u0000')
                secondBox.error = "两次密码不同"
                second.requestFocus()
                return@setOnClickListener
            }
            password.text.clear()
            second.text.clear()
            dialog.dismiss()
            val accepted = screen.action(
                if (create) "正在生成签名密钥…" else "正在签名并验证 APK…",
                if (create) "无法生成或保存新密钥。原 APK 未变。" else "签名失败，请检查文件、别名、密码及 APK。原 APK 未变。"
            ) {
                try {
                    if (uri == null) {
                        generateBackup(name, pass)
                    } else {
                        val key = withContext(Dispatchers.IO) {
                            screen.requireDocument(uri)
                            requireNotNull(screen.contentResolver.openInputStream(uri)).use { input ->
                                fun load(stream: java.io.InputStream) =
                                    PhoneSigning.open(stream, name, pass, if (keyPass.isEmpty()) pass else keyPass)
                                if (backupProof == null) load(input) else backupProof.consume(input, ::load)
                            }
                        }
                        screen.resign(key)
                    }
                } finally {
                    pass.fill('\u0000')
                    keyPass.fill('\u0000')
                }
            }
            if (!accepted) {
                pass.fill('\u0000')
                keyPass.fill('\u0000')
            }
        }
    }

    private suspend fun generateBackup(alias: String, pass: CharArray) {
        var pending: ByteArray? = null
        try {
            withContext(Dispatchers.IO) { pending = PhoneSigning.generate(alias, pass) }
            archive = pending
            backup.launch("$alias.p12")
            pending = null
            screen.notice("请选择新密钥的备份位置")
        } finally {
            if (pending != null) {
                pending?.fill(0)
                archive = null
            }
        }
    }
}
