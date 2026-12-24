package com.nekolaska.editor

import android.app.Activity
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.RuntimeProfile
import com.nekolaska.layout.LayoutTheme
import com.nekolaska.layout.LayoutRenderer
import com.nekolaska.layout.ImageAsset
import com.nekolaska.layout.LayoutImages
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.LayoutConfiguration
import com.nekolaska.layout.ResourceCatalog

/** Interpret a literal layout, never load project modules or invoke their callbacks. */
object NeLuaLayoutPreview {
    internal fun image(root: File, path: String): ByteArray {
        require(ProjectResources.imageAllowed(path))
        val base = root.toPath()
        val target = base.resolve(path)
        require(base.isAbsolute && base.normalize() == base && !Files.isSymbolicLink(base))
        require(generateSequence(target) { it.parent }.takeWhile { it != base }.none(Files::isSymbolicLink))
        require(target.toRealPath() == base.toRealPath().resolve(path))
        return requireNotNull(FileMutationEngine.inspect(target.toString(), null,
            ImageAsset.MAX_BYTES, allowDirectory = false).bytes)
    }

    class Plan internal constructor(internal val root: LayoutSpec.Node?, internal val project: String?,
                                    internal val problem: String?, val offset: Int? = null, val line: Int = 1,
                                    internal val model: LayoutEdits.Model? = null, internal val night: Boolean = false,
                                    internal val profile: RuntimeProfile = RuntimeProfile.LITE,
                                    internal val syncUi: Boolean = false) {
        internal val profileName get() = when (profile) {
            RuntimeProfile.LITE -> "Lite"
            RuntimeProfile.ANDROIDX -> "AndroidX"
            RuntimeProfile.MATERIAL -> "Material"
        }
    }

    internal class Problem(val offset: Int, val line: Int, detail: String) :
        IllegalArgumentException("第 $line 行：$detail")

    internal fun prepare(text: String, project: String?, config: android.content.res.Configuration,
                         overlays: Map<File, String> = emptyMap()): Plan = try {
        val catalog = if (project.isNullOrBlank()) ResourceCatalog.parse(emptyMap())
                      else ProjectResources.load(File(project), overlays = overlays)
        val settings = project?.takeIf { it.isNotBlank() }?.let { settings(File(it), overlays) }
        build(parse(text, catalog), project, LayoutConfiguration.capture(config, catalog),
            settings?.runtime ?: RuntimeProfile.LITE, settings?.experimentalSyncUi == true)
    } catch (failure: Problem) {
        Plan(null, project, failure.message?.take(300), failure.offset, failure.line)
    } catch (failure: Exception) {
        Plan(null, project, failure.message?.take(300) ?: "无法预览此布局")
    } catch (_: StackOverflowError) {
        Plan(null, project, "布局嵌套过深")
    }

    internal fun settings(root: File, overlays: Map<File, String>): ProjectConfig? {
        val file = root.resolve("nelua.json")
        if (file !in overlays && Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null
        val source = requireNotNull(LuaDefinitions.read(file, ProjectConfig.MAX_BYTES, overlays)) {
            "无法读取工程配置 nelua.json"
        }
        return ProjectConfig.parse(source.text)
    }

    internal fun build(text: String, project: String?, resources: LayoutSpec.Resources,
                       profile: RuntimeProfile = RuntimeProfile.LITE): Plan =
        build(parse(text, resources.catalog), project, resources, profile)

    /** Resolve only catalogued SDK and library classes. IDE dependencies alone
     * must never make a widget appear available in a smaller exported Runtime. */
    internal fun build(model: LayoutEdits.Model, project: String?, resources: LayoutSpec.Resources,
                       profile: RuntimeProfile, syncUi: Boolean = false): Plan {
        for (node in model.nodes) {
            val widget = node.widget ?: continue
            if (LayoutClass.resolve(widget.name) == null)
                throw Problem(node.start, node.line, "布局预览不加载工程自定义类 ${widget.name}")
            if (!profile.allowsClass(widget.name)) {
                val minimum = RuntimeProfile.values().first { it.allowsClass(widget.name) }
                throw Problem(node.start, node.line, "${widget.name} 不在 ${profile.id} 底包中，请在工程依赖中选择 ${minimum.id} 或更高档位")
            }
        }
        return Plan(LayoutSpec.parse(model.table, resources), project, null, model = model, night = resources.night,
            profile = profile, syncUi = syncUi)
    }

    /** The dialog shell follows the IDE. The rendered page gets the same theme
     * as the exported Activity and its own configuration for day/night preview. */
    internal fun page(activity: Activity, plan: Plan): ContextThemeWrapper {
        val config = Configuration(activity.resources.configuration)
        val mode = if (plan.night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        val base = activity.applicationContext.createConfigurationContext(config)
        val style = plan.profile.themeName()?.let { name ->
            base.resources.getIdentifier(name, "style", base.packageName).also {
                require(it != 0) { "Runtime 缺少主题 $name" }
            }
        } ?: if (plan.night) android.R.style.Theme_Material_NoActionBar
            else android.R.style.Theme_Material_Light_NoActionBar
        return ContextThemeWrapper(base, style)
    }

    @JvmStatic fun show(activity: Activity, plan: Plan): String? = show(activity, plan, null)

    fun show(activity: Activity, plan: Plan, onPick: ((Int) -> Unit)?): String? {
        if (activity.isFinishing || activity.isDestroyed) return "页面已关闭"
        val root = plan.root ?: return plan.problem
        val project = plan.project
        val images = LayoutImages()
        return try {
            val dialog = MaterialAlertDialogBuilder(activity)
            val content = LayoutRenderer.render(page(activity, plan), root, linkedMapOf(), images, LayoutTheme(plan.night))
            var selected: Int? = null
            val preview = dialog.setPositiveButton(android.R.string.ok, null).setOnDismissListener {
                images.close()
                if (!activity.isFinishing && !activity.isDestroyed) selected?.let { onPick?.invoke(it) }
            }.create()
            val view = if (onPick == null || plan.model == null) content else {
                LayoutPreviewPicker(content, plan.model) {
                    if (preview.isShowing) {
                        selected = it
                        preview.dismiss()
                    }
                }
            }
            preview.setTitle(if (view === content) "${plan.profileName} 布局预览"
                else "${plan.profileName} 预览，点按控件编辑")
            preview.setView(view)
            preview.show()
            if (!project.isNullOrBlank()) images.start { image(File(project), it) }
            null
        } catch (failure: RuntimeException) {
            images.close()
            failure.message?.take(300) ?: "无法预览此布局"
        }
    }

    internal fun read(text: String, catalog: ResourceCatalog? = null): Map<Any, Any> = parse(text, catalog).table

    private fun parse(text: String, catalog: ResourceCatalog?): LayoutEdits.Model = try {
        LayoutEdits.parse(text, catalog)
    } catch (issue: LayoutEdits.Problem) {
        throw Problem(issue.offset, issue.line, issue.detail)
    }
}
