/*
 * Copyright (c) 2010 Arc90 Inc
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Changed from the original: this is a Kotlin port, onto jsoup, of Mozilla's Readability.js 0.6.0
 * (https://github.com/mozilla/readability), the version the PWA runs. Options, logging, class
 * clean-up, text direction, site name and published time are left out, because Extraction uses none.
 */
package dev.nocfer.edicola.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

class ReadableArticle(val title: String, val byline: String?, val excerpt: String?, val content: Element)

/** Finds the prose of a page. It takes [doc] apart, and one instance reads one page. */
class Readability(private val doc: Document) {
    private var stripUnlikely = true
    private var weightClasses = true
    private var cleanConditionally = true
    private val scores = HashMap<Element, Double>()
    private val dataTables = HashSet<Element>()
    private var title = ""
    private var metaByline: String? = null
    private var pageByline: String? = null

    fun parse(): ReadableArticle? {
        unwrapNoscriptImages()
        val jsonLd = jsonLd()
        removeAll(doc.all("script", "noscript"))
        removeAll(doc.all("style"))
        replaceBrs(doc.body())
        doc.all("font").forEach { it.tagName("span") }

        val meta = metaValues()
        fun first(vararg names: String) = names.firstNotNullOfOrNull { meta[it]?.ifEmpty { null } }
        title = unescape(
            jsonLd.title?.ifEmpty { null } ?: first(
                "dc:title", "dcterm:title", "og:title", "weibo:article:title", "weibo:webpage:title",
                "title", "twitter:title", "parsely-title",
            ) ?: articleTitle(),
        )
        metaByline = (
            jsonLd.byline?.ifEmpty { null } ?: first("dc:creator", "dcterm:creator", "author", "parsely-author")
                ?: first("article:author")?.takeUnless { URL_SCHEME.containsMatchIn(it) }
            )?.let(::unescape)
        val excerpt = (
            jsonLd.excerpt?.ifEmpty { null } ?: first(
                "dc:description", "dcterm:description", "og:description", "weibo:article:description",
                "weibo:webpage:description", "description", "twitter:description",
            )
            )?.let(::unescape)

        val content = grabArticle(doc.body()) ?: return null
        unwrapScriptLinks(content)
        simplifyNestedElements(content)
        return ReadableArticle(
            title = title,
            byline = metaByline ?: pageByline,
            excerpt = excerpt ?: content.all("p").firstOrNull()?.textContent()?.strip(),
            content = content,
        )
    }

    // ---- Preparing the page ----

    private fun removeAll(nodes: List<Element>, filter: (Element) -> Boolean = { true }) {
        for (node in nodes.asReversed()) if (node.parent() != null && filter(node)) node.remove()
    }

    /** Swaps a lazy placeholder for the real image its `<noscript>` neighbour holds. */
    private fun unwrapNoscriptImages() {
        for (img in doc.all("img")) {
            val useful = img.attributes().any {
                it.key in IMAGE_ATTRIBUTES || IMAGE_FILE.containsMatchIn(it.value)
            }
            if (!useful) img.remove()
        }
        for (noscript in doc.all("noscript")) {
            if (!isSingleImage(noscript)) continue
            val previous = noscript.previousElementSibling() ?: continue
            if (!isSingleImage(previous)) continue
            val replacement = noscript.child(0).clone()
            val newImg = if (replacement.nameIs("img")) replacement else replacement.all("img").first()
            val oldImg = if (previous.nameIs("img")) previous else previous.all("img").first()
            for (attr in oldImg.attributes().asList()) {
                if (attr.value.isEmpty()) continue
                if (attr.key != "src" && attr.key != "srcset" && !IMAGE_FILE.containsMatchIn(attr.value)) continue
                if (newImg.attr(attr.key) == attr.value) continue
                newImg.attr(if (newImg.hasAttr(attr.key)) "data-old-" + attr.key else attr.key, attr.value)
            }
            previous.replaceWith(replacement)
        }
    }

    private fun isSingleImage(element: Element): Boolean {
        var node = element
        while (true) {
            if (node.nameIs("img")) return true
            if (node.childrenSize() != 1 || node.textContent().strip().isNotEmpty()) return false
            node = node.child(0)
        }
    }

    /** Turns two or more `<br>` in a row into one paragraph. */
    private fun replaceBrs(root: Element) {
        for (br in root.all("br")) {
            // An earlier chain may already have taken this one out.
            if (br.parent() == null) continue
            var next = nextContent(br.nextSibling())
            var replaced = false
            while (next != null && next.nameIs("br")) {
                replaced = true
                val after = next.nextSibling()
                next.remove()
                next = nextContent(after)
            }
            if (!replaced) continue

            val p = Element("p")
            br.replaceWith(p)
            next = p.nextSibling()
            while (next != null) {
                if (next.nameIs("br") && nextContent(next.nextSibling())?.nameIs("br") == true) break
                if (!isPhrasing(next)) break
                val sibling = next.nextSibling()
                p.appendChild(next)
                next = sibling
            }
            trimEnd(p)
            p.parent()?.let { if (it.nameIs("p")) it.tagName("div") }
        }
    }

    private fun nextContent(node: Node?): Node? {
        var next = node
        while (next != null && next !is Element && next.textContent().strip().isEmpty()) next = next.nextSibling()
        return next
    }

    private fun trimEnd(p: Element) {
        while (true) {
            val last = p.childNodes().lastOrNull() ?: return
            if (!isBlankNode(last)) return
            last.remove()
        }
    }

    // ---- Metadata ----

    private class JsonLd(val title: String? = null, val byline: String? = null, val excerpt: String? = null)

    private fun jsonLd(): JsonLd {
        for (script in doc.all("script")) {
            if (script.attr("type") != "application/ld+json") continue
            runCatching { readJsonLd(script.textContent()) }.getOrNull()?.let { return it }
        }
        return JsonLd()
    }

    private fun readJsonLd(text: String): JsonLd? {
        var parsed: JsonElement = Json.parseToJsonElement(text.replace(CDATA_MARKERS, ""))
        fun isArticle(it: JsonElement) = (it as? JsonObject)?.string("@type")?.let(ARTICLE_TYPE::containsMatchIn) == true
        if (parsed is JsonArray) parsed = parsed.find(::isArticle) ?: return null
        var article = parsed as? JsonObject ?: return null

        val context = article["@context"]
        val vocabulary = if (context is JsonObject) context.string("@vocab") else article.string("@context")
        if (vocabulary == null || !SCHEMA_ORG.matches(vocabulary)) return null

        val graph = article["@graph"]
        if (article["@type"] == null && graph is JsonArray) article = graph.find(::isArticle) as? JsonObject ?: return null
        if (!isArticle(article)) return null

        val name = article.string("name")
        val headline = article.string("headline")
        // Some sites put their own name in `name` and the title in `headline`: trust whichever is
        // like the page's title.
        val chosen = if (name != null && headline != null && name != headline) {
            val pageTitle = articleTitle()
            if (similarity(headline, pageTitle) > 0.75 && similarity(name, pageTitle) <= 0.75) headline else name
        } else {
            name ?: headline
        }
        val byline = when (val author = article["author"]) {
            is JsonObject -> author.string("name")?.strip()
            is JsonArray -> author.mapNotNull { (it as? JsonObject)?.string("name")?.strip() }
                .takeIf { (author.firstOrNull() as? JsonObject)?.string("name") != null }
                ?.joinToString(", ")
            else -> null
        }
        return JsonLd(chosen?.strip(), byline, article.string("description")?.strip())
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun metaValues(): Map<String, String> {
        val values = HashMap<String, String>()
        for (meta in doc.all("meta")) {
            val content = meta.attr("content")
            if (content.isEmpty()) continue
            val property = META_PROPERTY.find(meta.attr("property"))
            val name = meta.attr("name")
            if (property != null) {
                values[property.value.lowercase().replace(SPACES, "")] = content.strip()
            } else if (META_NAME.containsMatchIn(name)) {
                values[name.lowercase().replace(SPACES, "").replace('.', ':')] = content.strip()
            }
        }
        return values
    }

    private fun articleTitle(): String {
        val original = doc.all("title").firstOrNull { !hasAncestor(it, "svg") }?.textContent()?.squash().orEmpty()
        var current = original
        var hierarchical = false
        fun words(text: String) = text.split(SPACES).size

        if (TITLE_SEPARATOR.containsMatchIn(current)) {
            hierarchical = HIERARCHICAL_SEPARATOR.containsMatchIn(current)
            current = original.substring(0, TITLE_SEPARATOR.findAll(original).last().range.first)
            if (words(current) < 3) current = original.replaceFirst(TITLE_FIRST_PART, "")
        } else if (": " in current) {
            val inHeading = doc.all("h1", "h2").any { it.textContent().strip() == current }
            if (!inHeading) {
                current = original.substring(original.lastIndexOf(':') + 1)
                if (words(current) < 3) {
                    current = original.substring(original.indexOf(':') + 1)
                } else if (words(original.substring(0, original.indexOf(':'))) > 5) {
                    current = original
                }
            }
        } else if (current.length > 150 || current.length < 15) {
            doc.all("h1").singleOrNull()?.let { current = innerText(it) }
        }

        current = current.squash()
        val count = words(current)
        if (count <= 4 && (!hierarchical || count != words(original.replace(SEPARATORS, "")) - 1)) current = original
        return current
    }

    private fun unescape(text: String): String = text
        .replace(NAMED_ENTITY) { ENTITIES.getValue(it.groupValues[1]) }
        .replace(NUMERIC_ENTITY) {
            val (hex, decimal) = it.destructured
            val code = if (hex.isNotEmpty()) hex.toIntOrNull(16) else decimal.toIntOrNull()
            val valid = code != null && code in 1..0x10FFFF && code !in 0xD800..0xDFFF
            String(Character.toChars(if (valid) code else 0xFFFD))
        }

    /** 1 is the same text and 0 a completely different one. */
    private fun similarity(a: String, b: String): Double {
        val tokensA = a.lowercase().split(NOT_A_WORD).filter(String::isNotEmpty).toSet()
        val tokensB = b.lowercase().split(NOT_A_WORD).filter(String::isNotEmpty)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val unique = tokensB.filter { it !in tokensA }
        return 1 - unique.joinToString(" ").length.toDouble() / tokensB.joinToString(" ").length
    }

    // ---- Finding the prose ----

    private fun grabArticle(page: Element): Element? {
        val original = page.html()
        val attempts = ArrayList<Pair<Element, Int>>()
        while (true) {
            scores.clear()
            dataTables.clear()
            val content = attempt(page)
            val length = innerText(content).length
            if (length >= CHAR_THRESHOLD) return content

            // Too little: try again with one rule less, and settle for the longest try.
            page.html(original)
            attempts += content to length
            when {
                stripUnlikely -> stripUnlikely = false
                weightClasses -> weightClasses = false
                cleanConditionally -> cleanConditionally = false
                else -> return attempts.maxBy { it.second }.takeIf { it.second > 0 }?.first
            }
        }
    }

    private fun attempt(page: Element): Element {
        val candidates = score(elementsToScore())
        for (candidate in candidates) scores[candidate] = scores.getValue(candidate) * (1 - linkDensity(candidate))
        // Stable, so the first of two equal candidates stays first.
        val topCandidates = candidates.sortedByDescending { scores.getValue(it) }.take(TOP_CANDIDATES)

        var top = topCandidates.firstOrNull()
        val created = top == null || top.nameIs("body")
        if (top == null || created) {
            top = Element("div")
            for (child in page.childNodes().toList()) top.appendChild(child)
            page.appendChild(top)
            initialize(top)
        } else {
            top = betterCandidate(top, topCandidates)
        }

        val content = Element("div")
        val topScore = scores.getValue(top)
        val threshold = maxOf(10.0, topScore * 0.2)
        for (sibling in top.parent()!!.children().toList()) {
            if (sibling !== top && !belongsWith(sibling, top, topScore, threshold)) continue
            if (sibling.normalName() !in KEPT_CONTAINERS) sibling.tagName("div")
            content.appendChild(sibling)
        }
        prepareArticle(content)
        if (created) {
            top.attr("id", PAGE_ID)
        } else {
            val div = Element("div").attr("id", PAGE_ID)
            for (child in content.childNodes().toList()) div.appendChild(child)
            content.appendChild(div)
        }
        return content
    }

    private fun belongsWith(sibling: Element, top: Element, topScore: Double, threshold: Double): Boolean {
        val sameClass = sibling.attr("class") == top.attr("class") && top.attr("class").isNotEmpty()
        val score = scores[sibling]
        if (score != null && score + (if (sameClass) topScore * 0.2 else 0.0) >= threshold) return true
        if (!sibling.nameIs("p")) return false
        val density = linkDensity(sibling)
        val text = innerText(sibling)
        return (text.length > 80 && density < 0.25) ||
            (text.length in 1..79 && density == 0.0 && SENTENCE_END.containsMatchIn(text))
    }

    private fun betterCandidate(first: Element, topCandidates: List<Element>): Element {
        var top = first
        val firstScore = scores.getValue(first)
        val rivals = topCandidates.drop(1).filter { scores.getValue(it) / firstScore >= 0.75 }.map { it.parents() }
        if (rivals.size >= MIN_TOP_CANDIDATES) {
            var parent = top.parent()
            while (parent != null && !parent.nameIs("body")) {
                val ancestor = parent
                if (rivals.count { list -> list.any { it === ancestor } } >= MIN_TOP_CANDIDATES) {
                    top = ancestor
                    break
                }
                parent = parent.parent()
            }
        }
        if (top !in scores) initialize(top)

        // A score that goes up on the way to the root means more content is waiting higher.
        var parent = top.parent()
        var last = scores.getValue(top)
        val floor = last / 3
        while (parent != null && !parent.nameIs("body")) {
            val score = scores[parent]
            if (score != null) {
                if (score < floor) break
                if (score > last) {
                    top = parent
                    break
                }
                last = score
            }
            parent = parent.parent()
        }

        // An only child hides the siblings of its parent.
        parent = top.parent()
        while (parent != null && parent !is Document && !parent.nameIs("body") && parent.childrenSize() == 1) {
            top = parent
            parent = top.parent()
        }
        if (top !in scores) initialize(top)
        return top
    }

    /** Throws out what is hidden or cannot be prose, and returns what is worth a score. */
    private fun elementsToScore(): List<Element> {
        val found = ArrayList<Element>()
        var titleHeaderPending = true
        var node: Element? = doc.firstElementChild()
        while (node != null) {
            val match = node.attr("class") + " " + node.attr("id")
            val modal = node.attr("aria-modal") == "true" && node.attr("role") == "dialog"
            if (!isVisible(node) || modal) {
                node = removeAndGetNext(node)
                continue
            }
            if (pageByline == null && metaByline == null && isByline(node, match)) {
                val named = node.all().firstOrNull { "name" in it.attr("itemprop") }
                pageByline = (named ?: node).textContent().strip().ifEmpty { null }
                node = removeAndGetNext(node)
                continue
            }
            if (titleHeaderPending && duplicatesTitle(node)) {
                titleHeaderPending = false
                node = removeAndGetNext(node)
                continue
            }
            if (stripUnlikely) {
                val unlikely = UNLIKELY.containsMatchIn(match) && !MAYBE.containsMatchIn(match) &&
                    !hasAncestor(node, "table") && !hasAncestor(node, "code") &&
                    !node.nameIs("body") && !node.nameIs("a")
                if (unlikely || node.attr("role") in UNLIKELY_ROLES) {
                    node = removeAndGetNext(node)
                    continue
                }
            }
            if (node.normalName() in REMOVED_WHEN_EMPTY && isEmpty(node)) {
                node = removeAndGetNext(node)
                continue
            }
            if (node.normalName() in SCORED) found.add(node)

            if (node.nameIs("div")) {
                wrapPhrasing(node)
                if (hasSingleChild(node, "p") && linkDensity(node) < 0.25) {
                    val p = node.child(0)
                    node.replaceWith(p)
                    node = p
                    found.add(p)
                } else if (!hasBlockChild(node)) {
                    node.tagName("p")
                    found.add(node)
                }
            }
            node = nextNode(node)
        }
        return found
    }

    private fun wrapPhrasing(div: Element) {
        var p: Element? = null
        for (child in div.childNodes().toList()) {
            if (isPhrasing(child)) {
                if (p != null) {
                    p.appendChild(child)
                } else if (!isBlankNode(child)) {
                    p = Element("p")
                    child.replaceWith(p)
                    p.appendChild(child)
                }
            } else if (p != null) {
                trimEnd(p)
                p = null
            }
        }
    }

    private fun score(elements: List<Element>): List<Element> {
        val candidates = ArrayList<Element>()
        for (element in elements) {
            val parent = element.parent()
            if (parent == null || parent is Document) continue
            val text = innerText(element)
            if (text.length < 25) continue
            val points = 1 + (text.count { it in COMMAS } + 1) + minOf(text.length / 100, 3)
            var ancestor: Element? = parent
            var level = 0
            while (ancestor != null && level < 5) {
                val above = ancestor.parent()
                if (ancestor !is Document && above != null && above !is Document) {
                    if (ancestor !in scores) {
                        initialize(ancestor)
                        candidates.add(ancestor)
                    }
                    val divider = if (level == 0) 1 else if (level == 1) 2 else level * 3
                    scores[ancestor] = scores.getValue(ancestor) + points.toDouble() / divider
                }
                ancestor = above
                level++
            }
        }
        return candidates
    }

    private fun initialize(node: Element) {
        val base = when (node.normalName()) {
            "div" -> 5
            "pre", "td", "blockquote" -> 3
            "address", "ol", "ul", "dl", "dd", "dt", "li", "form" -> -3
            "h1", "h2", "h3", "h4", "h5", "h6", "th" -> -5
            else -> 0
        }
        scores[node] = (base + classWeight(node)).toDouble()
    }

    // ---- Cleaning what was found ----

    private fun prepareArticle(content: Element) {
        markDataTables(content)
        fixLazyImages(content)
        cleanConditionally(content, "form")
        cleanConditionally(content, "fieldset")
        clean(content, "object", "embed", "footer", "link", "aside")
        for (child in content.children().toList()) cleanShareElements(child)
        clean(content, "iframe", "input", "textarea", "select", "button")
        removeAll(content.all("h1", "h2")) { classWeight(it) < 0 }
        cleanConditionally(content, "table")
        cleanConditionally(content, "ul")
        cleanConditionally(content, "div")
        content.all("h1").forEach { it.tagName("h2") }
        removeAll(content.all("p")) { p ->
            p.all("img", "embed", "object", "iframe").isEmpty() && p.textContent().strip().isEmpty()
        }
        for (br in content.all("br")) if (nextContent(br.nextSibling())?.nameIs("p") == true) br.remove()

        for (table in content.all("table")) {
            val body = if (hasSingleChild(table, "tbody")) table.child(0) else table
            if (!hasSingleChild(body, "tr") || !hasSingleChild(body.child(0), "td")) continue
            val cell = body.child(0).child(0)
            cell.tagName(if (cell.childNodes().all(::isPhrasing)) "p" else "div")
            table.replaceWith(cell)
        }
    }

    private fun clean(content: Element, vararg tags: String) {
        for (tag in tags) {
            removeAll(content.all(tag)) { element -> tag !in EMBEDS || !isVideo(element) }
        }
    }

    private fun isVideo(element: Element) = element.attributes().any { VIDEOS.containsMatchIn(it.value) }

    private fun cleanShareElements(root: Element) {
        val end = nextNode(root, skipChildren = true)
        var next = nextNode(root)
        while (next != null && next !== end) {
            val match = next.attr("class") + " " + next.attr("id")
            val share = SHARE.containsMatchIn(match) && next.textContent().length < CHAR_THRESHOLD
            next = if (share) removeAndGetNext(next) else nextNode(next)
        }
    }

    private fun markDataTables(root: Element) {
        for (table in root.all("table")) {
            if (table.attr("role") == "presentation" || table.attr("datatable") == "0") continue
            val isData = when {
                table.attr("summary").isNotEmpty() -> true
                (table.all("caption").firstOrNull()?.childNodeSize() ?: 0) > 0 -> true
                table.all("col", "colgroup", "tfoot", "thead", "th").isNotEmpty() -> true
                table.all("table").isNotEmpty() -> false
                else -> {
                    val rows = table.all("tr")
                    val rowCount = rows.sumOf { span(it, "rowspan") }
                    val columnCount = rows.maxOfOrNull { row -> row.all("td").sumOf { span(it, "colspan") } } ?: 0
                    if (columnCount == 1 || rowCount == 1) false
                    else rowCount >= 10 || columnCount > 4 || rowCount * columnCount > 10
                }
            }
            if (isData) dataTables.add(table)
        }
    }

    /** Capped, because the page writes this number and it is multiplied. */
    private fun span(cell: Element, name: String): Int =
        cell.attr(name).strip().takeWhile { it in '0'..'9' }.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(1000) ?: 1

    private fun fixLazyImages(root: Element) {
        for (element in root.all("img", "picture", "figure")) {
            val isImg = element.nameIs("img")
            val inline = if (isImg) BASE64_URL.find(element.attr("src")) else null
            if (inline != null) {
                if (inline.groupValues[1] == "image/svg+xml") continue
                // A tiny inline image beside a real address is a placeholder.
                val hasReal = element.attributes().any { it.key != "src" && IMAGE_FILE.containsMatchIn(it.value) }
                if (hasReal && element.attr("src").length - inline.value.length < 133) element.removeAttr("src")
            }
            val hasImage = isImg &&
                (element.attr("src").isNotEmpty() || element.attr("srcset").let { it.isNotEmpty() && it != "null" })
            if (hasImage && "lazy" !in element.attr("class").lowercase()) continue

            for (attr in element.attributes().asList()) {
                if (attr.key == "src" || attr.key == "srcset" || attr.key == "alt") continue
                val target = when {
                    SRCSET_VALUE.containsMatchIn(attr.value) -> "srcset"
                    SRC_VALUE.containsMatchIn(attr.value) -> "src"
                    else -> continue
                }
                if (!element.nameIs("figure")) {
                    element.attr(target, attr.value)
                } else if (element.all("img", "picture").isEmpty()) {
                    element.appendChild(Element("img").attr(target, attr.value))
                }
            }
        }
    }

    private fun cleanConditionally(content: Element, tag: String) {
        if (cleanConditionally) removeAll(content.all(tag)) { looksLikeJunk(it, tag) }
    }

    private fun looksLikeJunk(node: Element, tag: String): Boolean {
        val text = innerText(node)
        val isList = tag == "ul" ||
            (text.isNotEmpty() && node.all("ul", "ol").sumOf { innerText(it).length }.toDouble() / text.length > 0.9)
        if (tag == "table" && node in dataTables) return false
        if (node.parents().any { it in dataTables }) return false
        if (hasAncestor(node, "code")) return false
        if (node.all("table").any { it in dataTables }) return false

        val weight = classWeight(node)
        if (weight < 0) return true
        if (text.count { it == ',' } >= 10) return false

        val p = node.all("p").size
        val img = node.all("img").size
        val li = node.all("li").size
        val input = node.all("input").size
        val embeds = node.all("object", "embed", "iframe")
        if (embeds.any(::isVideo)) return false
        if (AD_WORDS.matches(text) || LOADING_WORDS.matches(text)) return true

        val density = linkDensity(node)
        val inFigure = hasAncestor(node, "figure")
        val remove = (!inFigure && img > 1 && p.toDouble() / img < 0.5) ||
            (!isList && li - 100 > p) ||
            input > p / 3 ||
            (
                !isList && !inFigure && textDensity(node, HEADINGS) < 0.9 && text.length < 25 &&
                    (img == 0 || img > 2) && density > 0
                ) ||
            (!isList && weight < 25 && density > 0.2) ||
            (weight >= 25 && density > 0.5) ||
            (embeds.size == 1 && text.length < 75) || embeds.size > 1 ||
            (img == 0 && textDensity(node, TEXTISH) == 0.0)

        // A list of images, one for each entry, is a gallery.
        if (isList && remove && node.children().none { it.childrenSize() > 1 } && img == li) return false
        return remove
    }

    /** Links that ran a script lead nowhere now, so only what they held stays. */
    private fun unwrapScriptLinks(content: Element) {
        for (link in content.all("a")) if (link.attr("href").startsWith("javascript:")) link.unwrap()
    }

    private fun simplifyNestedElements(content: Element) {
        var node: Element? = content
        while (node != null) {
            if (node.parent() != null && (node.nameIs("div") || node.nameIs("section")) && node.attr("id") != PAGE_ID) {
                if (isEmpty(node)) {
                    node = removeAndGetNext(node)
                    continue
                }
                if (hasSingleChild(node, "div") || hasSingleChild(node, "section")) {
                    val child = node.child(0)
                    for (attr in node.attributes().asList()) child.attr(attr.key, attr.value)
                    node.replaceWith(child)
                    node = child
                    continue
                }
            }
            node = nextNode(node)
        }
    }

    // ---- Questions about one node ----

    private fun nextNode(from: Element, skipChildren: Boolean = false): Element? {
        if (!skipChildren) from.firstElementChild()?.let { return it }
        var node: Element? = from
        while (node != null) {
            node.nextElementSibling()?.let { return it }
            node = node.parent()
        }
        return null
    }

    private fun removeAndGetNext(node: Element): Element? {
        val next = nextNode(node, skipChildren = true)
        node.remove()
        return next
    }

    private fun isByline(node: Element, match: String): Boolean {
        val claims = node.attr("rel") == "author" || "author" in node.attr("itemprop") || BYLINE.containsMatchIn(match)
        return claims && node.textContent().strip().length in 1..99
    }

    private fun duplicatesTitle(node: Element) =
        (node.nameIs("h1") || node.nameIs("h2")) && similarity(title, node.textContent().strip()) > 0.75

    private fun isVisible(node: Element): Boolean {
        if (node.hasAttr("hidden")) return false
        if (node.attr("aria-hidden") == "true" && "fallback-image" !in node.attr("class")) return false
        val style = node.attr("style")
        if (style.isEmpty()) return true
        val rules = style.split(';').associate { rule ->
            rule.substringBefore(':').strip().lowercase() to
                rule.substringAfter(':', "").substringBefore('!').strip().lowercase()
        }
        return rules["display"] != "none" && rules["visibility"] != "hidden"
    }

    private fun hasAncestor(node: Element, tag: String): Boolean {
        var parent = node.parent()
        var depth = 0
        while (parent != null && depth <= 3) {
            if (parent.nameIs(tag)) return true
            parent = parent.parent()
            depth++
        }
        return false
    }

    private fun hasSingleChild(element: Element, tag: String): Boolean =
        element.childrenSize() == 1 && element.child(0).nameIs(tag) &&
            element.childNodes().none { it is TextNode && it.wholeText.lastOrNull()?.isSpace() == false }

    private fun isEmpty(node: Element): Boolean =
        node.textContent().strip().isEmpty() &&
            (node.childrenSize() == 0 || node.childrenSize() == node.all("br", "hr").size)

    private fun hasBlockChild(element: Element): Boolean =
        element.children().any { it.normalName() in BLOCKS || hasBlockChild(it) }

    private fun isPhrasing(node: Node): Boolean = node is TextNode || (
        node is Element && (
            node.normalName() in PHRASING ||
                (node.normalName() in PHRASING_IF_CHILDREN && node.childNodes().all(::isPhrasing))
            )
        )

    private fun isBlankNode(node: Node): Boolean =
        (node is TextNode && node.wholeText.strip().isEmpty()) || node.nameIs("br")

    private fun innerText(element: Element): String = element.textContent().strip().replace(SPACE_RUNS, " ")

    private fun linkDensity(element: Element): Double {
        val length = innerText(element).length
        if (length == 0) return 0.0
        return element.all("a").sumOf { link ->
            val href = link.attr("href")
            innerText(link).length * if (href.length > 1 && href[0] == '#') 0.3 else 1.0
        } / length
    }

    private fun textDensity(element: Element, tags: Array<String>): Double {
        val length = innerText(element).length
        return if (length == 0) 0.0 else element.all(*tags).sumOf { innerText(it).length }.toDouble() / length
    }

    private fun classWeight(element: Element): Int {
        if (!weightClasses) return 0
        var weight = 0
        for (name in listOf(element.attr("class"), element.attr("id"))) {
            if (name.isEmpty()) continue
            if (NEGATIVE.containsMatchIn(name)) weight -= 25
            if (POSITIVE.containsMatchIn(name)) weight += 25
        }
        return weight
    }

    private companion object {
        const val CHAR_THRESHOLD = 500
        const val TOP_CANDIDATES = 5
        const val MIN_TOP_CANDIDATES = 3
        const val PAGE_ID = "readability-page-1"

        val I = RegexOption.IGNORE_CASE
        val SPACES = Regex("[$WS]+")
        val SPACE_RUNS = Regex("[$WS]{2,}")
        val NOT_A_WORD = Regex("[^A-Za-z0-9_]+")
        val URL_SCHEME = Regex("^[$WS]*[a-z][a-z0-9+.\\-]*:", I)
        val SENTENCE_END = Regex("\\.( |$)")
        const val COMMAS = ",\u060C\uFE50\uFE10\uFE11\u2E41\u2E34\u2E32\uFF0C"

        val UNLIKELY = Regex(
            "-ad-|ai2html|banner|breadcrumbs|combx|comment|community|cover-wrap|disqus|extra|footer|gdpr|header|" +
                "legends|menu|related|remark|replies|rss|shoutbox|sidebar|skyscraper|social|sponsor|supplemental|" +
                "ad-break|agegate|pagination|pager|popup|yom-remote",
            I,
        )
        val MAYBE = Regex("and|article|body|column|content|main|shadow", I)
        val POSITIVE = Regex("article|body|content|entry|hentry|h-entry|main|page|pagination|post|text|blog|story", I)
        val NEGATIVE = Regex(
            "-ad-|hidden|^hid$| hid$| hid |^hid |banner|combx|comment|com-|contact|footer|gdpr|masthead|media|meta|" +
                "outbrain|promo|related|scroll|share|shoutbox|sidebar|skyscraper|sponsor|shopping|tags|widget",
            I,
        )
        val BYLINE = Regex("byline|author|dateline|writtenby|p-author", I)
        val SHARE = Regex("(\\b|_)(share|sharedaddy)(\\b|_)", I)
        val VIDEOS = Regex(
            "//(www\\.)?((dailymotion|youtube|youtube-nocookie|player\\.vimeo|v\\.qq)\\.com|" +
                "(archive|upload\\.wikimedia)\\.org|player\\.twitch\\.tv)",
            I,
        )
        val AD_WORDS = Regex("(ad(vertising|vertisement)?|pub(licité)?|werb(ung)?|广告|Реклама|Anuncio)", I)
        val LOADING_WORDS = Regex("((loading|正在加载|Загрузка|chargement|cargando)(…|\\.\\.\\.)?)", I)
        val UNLIKELY_ROLES =
            setOf("menu", "menubar", "complementary", "navigation", "alert", "alertdialog", "dialog")

        val IMAGE_ATTRIBUTES = setOf("src", "srcset", "data-src", "data-srcset")
        val IMAGE_FILE = Regex("\\.(jpg|jpeg|png|webp)", I)
        val SRCSET_VALUE = Regex("\\.(jpg|jpeg|png|webp)[$WS]+[0-9]")
        val SRC_VALUE = Regex("^[$WS]*[^$WS]+\\.(jpg|jpeg|png|webp)[^$WS]*[$WS]*$")
        val BASE64_URL = Regex("^data:[$WS]*([^$WS;,]+)[$WS]*;[$WS]*base64[$WS]*,", I)

        val CDATA_MARKERS = Regex("^[$WS]*<!\\[CDATA\\[|\\]\\]>[$WS]*$")
        val SCHEMA_ORG = Regex("https?://schema\\.org/?")
        val ARTICLE_TYPE = Regex(
            "^Article|AdvertiserContentArticle|NewsArticle|Report|SatiricalArticle|ScholarlyArticle|" +
                "SocialMediaPosting|BlogPosting|DiscussionForumPosting|TechArticle|APIReference$",
        )
        val META_PROPERTY = Regex(
            "[$WS]*(article|dc|dcterm|og|twitter)[$WS]*:[$WS]*" +
                "(author|creator|description|published_time|title|site_name)[$WS]*",
            I,
        )
        val META_NAME = Regex(
            "^[$WS]*(?:(dc|dcterm|og|twitter|parsely|weibo:(article|webpage))[$WS]*[\\-.:][$WS]*)?" +
                "(author|creator|pub-date|description|title|site_name)[$WS]*$",
            I,
        )
        val NAMED_ENTITY = Regex("&(quot|amp|apos|lt|gt);")
        val NUMERIC_ENTITY = Regex("&#(?:x([0-9a-f]+)|([0-9]+));", I)
        val ENTITIES = mapOf("lt" to "<", "gt" to ">", "amp" to "&", "quot" to "\"", "apos" to "'")

        val TITLE_SEPARATOR = Regex(" [|\\-\\\\/>»] ")
        val HIERARCHICAL_SEPARATOR = Regex(" [\\\\/>»] ")
        val TITLE_FIRST_PART = Regex("^[^|\\-\\\\/>»]*[|\\-\\\\/>»]")
        val SEPARATORS = Regex("[|\\-\\\\/>»]+")

        val HEADINGS = arrayOf("h1", "h2", "h3", "h4", "h5", "h6")
        val EMBEDS = setOf("object", "embed", "iframe")
        val SCORED = setOf("section", "h2", "h3", "h4", "h5", "h6", "p", "td", "pre")
        val REMOVED_WHEN_EMPTY = setOf("div", "section", "header", *HEADINGS)
        val KEPT_CONTAINERS = setOf("div", "article", "section", "p", "ol", "ul")
        val BLOCKS = setOf("blockquote", "dl", "div", "img", "ol", "p", "pre", "table", "ul")
        val TEXTISH = arrayOf("span", "li", "td", *BLOCKS.toTypedArray())
        val PHRASING_IF_CHILDREN = setOf("a", "del", "ins")
        val PHRASING = setOf(
            "abbr", "audio", "b", "bdo", "br", "button", "cite", "code", "data", "datalist", "dfn", "em",
            "embed", "i", "img", "input", "kbd", "label", "mark", "math", "meter", "noscript", "object",
            "output", "progress", "q", "ruby", "samp", "script", "select", "small", "span", "strong", "sub",
            "sup", "textarea", "time", "var", "wbr",
        )
    }
}
