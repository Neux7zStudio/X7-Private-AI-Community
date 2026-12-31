package com.x7.privateai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Splits a Qwen3 answer into reasoning and visible parts. */
object Reasoning {
    fun split(answer: String): Pair<String, String> {
        val parts = Engine.splitReasoning(answer)
        return parts[0] to parts[1]
    }
}

/** Markdown renderer for chat answers: inline spans while streaming, block views once finished. */
object Markdown {

    private sealed class Block {
        class Para(val text: String) : Block()
        class Heading(val level: Int, val text: String) : Block()
        class Code(val lang: String, val body: String) : Block()
        class Quote(val text: String) : Block()
        class ListBlock(val items: List<Item>) : Block()
        class Rule : Block()
    }

    class Item(val indent: Int, val marker: String, val text: String)

    private enum class Style { CODE, BOLD, ITALIC, STRIKE, LINK }

    private val INLINE = Regex("""(`+)([^`]+?)\1|\*\*([^*\n]+?)\*\*|\*([^*\n]+?)\*|~~([^~\n]+?)~~|\[([^\]\n]+?)\]\(([^)\s]+?)\)""")
    private val HEADING = Regex("^(#{1,4})\\s+(.+)$")
    private val LIST_ITEM = Regex("^(?:([-*])|(\\d{1,3})[.)])\\s+(.*)$")
    private val RULE = Regex("(-{3,}|\\*{3,}|_{3,})")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    /** Lightweight rendering for the streaming TextView. */
    fun inline(source: String): CharSequence {
        val out = SpannableStringBuilder()
        var pos = 0
        for (match in INLINE.findAll(source)) {
            out.append(source.substring(pos, match.range.first))
            val start = out.length
            val text: String
            val style: Style
            when {
                match.groupValues[2].isNotEmpty() -> { text = match.groupValues[2]; style = Style.CODE }
                match.groupValues[3].isNotEmpty() -> { text = match.groupValues[3]; style = Style.BOLD }
                match.groupValues[4].isNotEmpty() -> { text = match.groupValues[4]; style = Style.ITALIC }
                match.groupValues[5].isNotEmpty() -> { text = match.groupValues[5]; style = Style.STRIKE }
                else -> { text = match.groupValues[6]; style = Style.LINK }
            }
            out.append(text)
            when (style) {
                Style.CODE -> {
                    out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(raised), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Style.BOLD -> out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Style.ITALIC -> out.setSpan(StyleSpan(Typeface.ITALIC), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Style.STRIKE -> out.setSpan(StrikethroughSpan(), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Style.LINK -> {
                    out.setSpan(URLSpan(match.groupValues[7]), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(actionBlue), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            pos = match.range.last + 1
        }
        out.append(source.substring(pos))
        return out
    }

    /** Full rendering into block views with margins; used for finished answers. */
    fun render(context: Context, source: String, into: LinearLayout) {
        for (block in parse(source)) {
            when (block) {
                is Block.Para -> into.addView(paragraph(context, block.text))
                is Block.Heading -> into.addView(heading(context, block.level, block.text))
                is Block.Code -> into.addView(codeCard(context, block))
                is Block.Quote -> into.addView(quote(context, block.text))
                is Block.ListBlock -> for (item in block.items) into.addView(listItem(context, item))
                is Block.Rule -> into.addView(divider(context))
            }
        }
    }

    private fun parse(source: String): List<Block> {
        val blocks = mutableListOf<Block>()
        val lines = source.split('\n')
        val para = StringBuilder()
        fun flush() {
            if (para.isNotEmpty()) {
                blocks.add(Block.Para(para.toString().trim()))
                para.setLength(0)
            }
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val heading = HEADING.matchEntire(trimmed)
            val listItem = LIST_ITEM.matchEntire(trimmed)
            when {
                trimmed.startsWith("```") -> {
                    flush()
                    val lang = trimmed.removePrefix("```").trim()
                    val body = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        body.append(lines[i]).append('\n')
                        i++
                    }
                    blocks.add(Block.Code(lang, body.toString().trimEnd()))
                }
                trimmed.isEmpty() -> flush()
                heading != null -> {
                    flush()
                    blocks.add(Block.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()))
                }
                RULE.matches(trimmed) -> { flush(); blocks.add(Block.Rule()) }
                trimmed.startsWith(">") -> {
                    flush()
                    val quote = StringBuilder()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                        quote.append(lines[i].trimStart().removePrefix(">").trimStart()).append('\n')
                        i++
                    }
                    blocks.add(Block.Quote(quote.toString().trim()))
                    continue
                }
                listItem != null -> {
                    flush()
                    val items = mutableListOf<Item>()
                    while (i < lines.size) {
                        val itemLine = lines[i]
                        val match = LIST_ITEM.matchEntire(itemLine.trim()) ?: break
                        val indent = (itemLine.length - itemLine.trimStart().length) / 2
                        val marker = if (match.groupValues[2].isNotEmpty()) "${match.groupValues[2]}." else "•"
                        items.add(Item(minOf(indent, 3), marker, match.groupValues[3]))
                        i++
                        if (i < lines.size && lines[i].isBlank()) break
                    }
                    blocks.add(Block.ListBlock(items))
                    continue
                }
                trimmed.contains('|') && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) -> {
                    flush()
                    val rows = mutableListOf(trimmed)
                    i++
                    while (i < lines.size && lines[i].contains('|')) {
                        if (!TABLE_SEP.matches(lines[i])) rows.add(lines[i].trim())
                        i++
                    }
                    blocks.add(tableBlock(rows))
                    continue
                }
                else -> para.append(line).append('\n')
            }
            i++
        }
        flush()
        return blocks
    }

    private fun tableBlock(rows: List<String>): Block.Code {
        val split = rows.map { row -> row.trim().trim('|').split('|').map { it.trim() } }
        val columns = split.maxOfOrNull { it.size } ?: return Block.Code("", "")
        val widths = IntArray(columns) { column ->
            (split.maxOfOrNull { it.getOrNull(column)?.length ?: 0 } ?: 0).coerceIn(3, 44)
        }
        val body = StringBuilder()
        split.forEachIndexed { index, row ->
            val line = StringBuilder()
            for (column in 0 until columns) {
                val cell = row.getOrNull(column) ?: ""
                line.append(cell)
                if (column < columns - 1) line.append(" ".repeat(widths[column] - cell.length + 2))
            }
            body.append(line.toString().trimEnd()).append('\n')
            if (index == 0) {
                val rule = StringBuilder()
                for (column in 0 until columns) {
                    rule.append("-".repeat(widths[column]))
                    if (column < columns - 1) rule.append("  ")
                }
                body.append(rule).append('\n')
            }
        }
        return Block.Code("", body.toString().trimEnd())
    }

    private fun bodyView(context: Context, text: String, size: Float, color: Int = ink, bold: Boolean = false): TextView {
        val font = context.resources.getFont(R.font.inter)
        return TextView(context).apply {
            this.text = inline(text)
            textSize = size
            setTextColor(color)
            typeface = Typeface.create(font, if (bold) 600 else 400, false)
            includeFontPadding = false
            setLineSpacing(context.dp(3).toFloat(), 1f)
            movementMethod = LinkMovementMethod.getInstance()
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun paragraph(context: Context, text: String) = bodyView(context, text, 16f).also {
        (it.layoutParams as LinearLayout.LayoutParams).setMargins(0, context.dp(3), 0, context.dp(9))
    }

    private fun heading(context: Context, level: Int, text: String) =
        bodyView(context, text, when (level) { 1 -> 22f; 2 -> 19f; 3 -> 17f; else -> 16f }, ink, true).also {
            (it.layoutParams as LinearLayout.LayoutParams).setMargins(0, context.dp(if (level <= 2) 12 else 9), 0, context.dp(4))
        }

    private fun quote(context: Context, text: String) = bodyView(context, text, 15f, muted).apply {
        setPadding(context.dp(13), context.dp(9), context.dp(13), context.dp(9))
        background = context.shape(surface, 10)
        (layoutParams as LinearLayout.LayoutParams).setMargins(0, context.dp(4), 0, context.dp(9))
    }

    private fun listItem(context: Context, item: Item) = bodyView(context, item.text, 16f).apply {
        setPadding(context.dp(8 + item.indent * 6), 0, 0, context.dp(4))
        val marker = SpannableStringBuilder(item.marker).append("  ").append(inline(item.text))
        marker.setSpan(ForegroundColorSpan(if (item.marker == "•") actionBlue else muted),
            0, item.marker.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text = marker
    }

    private fun divider(context: Context) = android.view.View(context).apply {
        setBackgroundColor(border)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(1)).also {
            it.setMargins(0, context.dp(8), 0, context.dp(8))
        }
    }

    private fun codeCard(context: Context, block: Block.Code): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.shape(raised, 10, border)
            setPadding(context.dp(13), context.dp(9), context.dp(13), context.dp(11))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, context.dp(4), 0, context.dp(9)) }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(tag(context, if (block.lang.isBlank()) "código" else block.lang),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(tag(context, "Copiar").apply {
            isFocusable = true
            setTextColor(actionBlue)
            background = context.press(Color.TRANSPARENT, 6)
            setPadding(context.dp(9), context.dp(5), context.dp(9), context.dp(5))
            setOnClickListener {
                val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                manager.setPrimaryClip(ClipData.newPlainText("código", block.body))
            }
        })
        card.addView(header)
        card.addView(TextView(context).apply {
            text = block.body
            typeface = Typeface.MONOSPACE
            textSize = 13.5f
            setTextColor(ink)
            includeFontPadding = false
            setLineSpacing(context.dp(2).toFloat(), 1f)
            setTextIsSelectable(false)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).also { it.topMargin = context.dp(7) }
        })
        return card
    }

    private fun tag(context: Context, value: String) = TextView(context).apply {
        text = value
        textSize = 11.5f
        setTextColor(muted)
        typeface = Typeface.create(context.resources.getFont(R.font.inter), 600, false)
        includeFontPadding = false
    }
}
