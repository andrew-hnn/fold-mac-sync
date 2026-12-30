package io.github.andrewhnn.agent.assistant

import android.app.assist.AssistStructure.ViewNode
import android.content.Context
import android.service.voice.VoiceInteractionSession.AssistState
import android.text.InputType
import android.view.View
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.page.Page
import io.github.andrewhnn.agent.recall.Private
import io.github.andrewhnn.agent.task.Guard

/** Whether it was taken before the last card closed. Null when it's empty, which can be a late one too. Asking can wait for the other app too. */
internal fun AssistState.stale(since: Long) = assistStructure?.let { it.acquisitionStartTime in 1L..since }

/** Even asking how many windows there are can wait for the other app. */
internal fun AssistState.read(ctx: Context): Pair<Page?, Boolean> {
    val structure = assistStructure ?: return null to false
    if (structure.isHomeActivity) return null to true
    val windows = List(structure.windowNodeCount) { structure.getWindowNodeAt(it) }
    val app = structure.activityComponent?.packageName ?: windows.firstNotNullOfOrNull { it.rootViewNode.idPackage?.takeUnless { name -> name == "android" } }
        ?: windows.firstNotNullOfOrNull { it.title?.toString()?.takeIf { name -> '/' in name }?.substringBefore('/') } ?: return null to false
    if (Private.system(app) || app == ctx.packageName) return null to app.contains("launcher")
    val pm = ctx.packageManager
    val label = runCatching { pm.getApplicationInfo(app, 0).loadLabel(pm).toString() }.getOrDefault(app)
    // Not even its text is looked at.
    if (Private.app(app, label)) return Page.read(app, label, listOf(label), secret = true) to false
    // Android gives no text of a window that forbids screenshots, such as a private tab.
    if (windows.isEmpty() || windows.any { it.rootViewNode.isAssistBlocked }) return Page.read(app, label, listOf(label), secret = true) to false
    var address = assistContent?.webUri?.toString().orEmpty()
    var secret = false
    var account = false
    var heading: String? = null
    val lines = mutableListOf<String>()
    // An app can show a page of another site inside its own.
    val sites = mutableSetOf<String>()
    fun visit(node: ViewNode, parents: Set<String>) {
        if (node.visibility != View.VISIBLE || node.alpha <= 0f) return
        if (node.isAssistBlocked) secret = true
        val type = node.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        if (type in passwords || node.autofillHints?.any { it.contains("password", true) } == true ||
            node.htmlInfo?.attributes?.any { it.first.equals("type", true) && it.second.equals("password", true) } == true) {
            secret = true
            return
        }
        if (node.autofillHints?.any { it.contains("username", true) } == true || Page.account(node.hint.orEmpty()) ||
            node.htmlInfo?.attributes?.any { it.first?.lowercase() in setOf("name", "id", "autocomplete", "placeholder") && Page.account(it.second.orEmpty()) } == true) account = true
        if (Guard.check(node.hint.orEmpty(), true)) secret = true
        // Even without text of its own: a parent can hold the text of a site inside it.
        node.webDomain?.takeIf { it.isNotBlank() }?.let { sites += it }
        if (address.isBlank()) node.webDomain?.let { address = (node.webScheme ?: "https") + "://" + it }
        // The description often repeats the text. A line that the text itself repeats counts each time.
        val own = listOfNotNull(node.text, node.contentDescription).map { it.lines().map(String::trim).filter(String::isNotBlank) }.fold(emptyList<String>()) { all, next -> all + (next - all.toSet()) }
        if (heading == null && node.htmlInfo?.tag.equals("h1", ignoreCase = true)) heading = own.firstOrNull()
        // Page.read takes the first address for the one in the address bar.
        if (bar.containsMatchIn(node.idEntry.orEmpty())) lines.addAll(0, own) else lines.addAll(own - parents)
        val seen = if (own.isEmpty()) parents else parents + own
        repeat(node.childCount) { visit(node.getChildAt(it), seen) }
    }
    windows.forEach { visit(it.rootViewNode, emptySet()) }
    val titles = windows.mapNotNull { it.title?.toString() }
    val title = heading ?: titles.firstOrNull().orEmpty()
    return Page.read(app, label, lines, address, title, Actions.personal(ctx, app), Actions.browser(ctx, app), secret, account, sites, inspect = true, windows = titles) to false
}

/** What Chrome, Samsung Internet and Firefox call their address bar. */
private val bar = Regex("url_bar|location_bar|toolbar_url|address_bar")

private val passwords = setOf(
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
)
