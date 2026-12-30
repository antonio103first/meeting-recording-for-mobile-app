package com.krunventures.meetingrecorder.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/** 회의록·STT 본문(마크다운)을 A4 PDF 로 만들어 출력하거나 공유한다. */
object PdfExporter {
    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 40f
    private const val WIDTH = PAGE_W - MARGIN * 2
    private const val BOTTOM = PAGE_H - MARGIN
    private const val CELL_PAD = 4f

    /** 캐시에 PDF 를 만든다. FileProvider 의 cache-path 로 공유할 수 있는 위치. */
    fun create(context: Context, name: String, markdown: String): File {
        val safe = name.replace(" — ", "_").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80)
        val dir = File(context.cacheDir, "share_temp").apply { mkdirs() }
        val file = File(dir, "${safe.ifEmpty { "회의록" }}.pdf")
        val doc = PdfDocument()
        try {
            Writer(doc).write(markdown)
            FileOutputStream(file).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
        return file
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "PDF 보내기")
        if (context.findActivity() == null) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    /** 시스템 인쇄 화면 — 프린터 출력 또는 'PDF 로 저장' */
    fun print(context: Context, file: File) {
        // PrintManager 는 Activity 컨텍스트에서만 동작한다 (다이얼로그 컨텍스트는 감싸져 있다)
        val activity = context.findActivity() ?: throw IllegalStateException("화면을 찾을 수 없습니다.")
        val manager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        manager.print(file.nameWithoutExtension, object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) { callback.onLayoutCancelled(); return }
                callback.onLayoutFinished(
                    PrintDocumentInfo.Builder(file.name)
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true
                )
            }

            override fun onWrite(
                pages: Array<out PageRange>?, destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?, callback: WriteResultCallback
            ) {
                try {
                    file.inputStream().use { input ->
                        FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
    }

    private fun Context.findActivity(): Activity? {
        var c: Context? = this
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private fun paint(size: Float, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = Color.BLACK
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** **굵게** 는 굵은 글꼴로, 나머지 마크다운 기호는 지운다. */
    private fun inline(text: String): CharSequence {
        val clean = text.replace("`", "").replace("<br>", "\n")
        val out = SpannableStringBuilder()
        clean.split("**").forEachIndexed { i, part ->
            val start = out.length
            out.append(part.replace(Regex("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])"), "$1"))
            if (i % 2 == 1) out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun layout(text: CharSequence, paint: TextPaint, width: Float): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(10))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.25f)
            .build()

    private class Writer(private val doc: PdfDocument) {
        private var pageNo = 0
        private var page: PdfDocument.Page? = null
        private var y = MARGIN
        private val line = Paint().apply { color = Color.GRAY; strokeWidth = 0.6f; style = Paint.Style.STROKE }
        private val shade = Paint().apply { color = Color.rgb(236, 239, 241); style = Paint.Style.FILL }

        private val canvas: Canvas get() = page!!.canvas

        private fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            y = MARGIN
        }

        /** 긴 문단은 줄 단위로 잘라 다음 쪽에 이어 그린다. */
        private fun draw(l: StaticLayout, indent: Float) {
            var first = 0
            while (first < l.lineCount) {
                var last = first
                while (last < l.lineCount && y + l.getLineBottom(last) - l.getLineTop(first) <= BOTTOM) last++
                if (last == first) {
                    if (y > MARGIN) { newPage(); continue }
                    last = first + 1
                }
                val top = l.getLineTop(first)
                val height = l.getLineBottom(last - 1) - top
                canvas.save()
                canvas.translate(MARGIN + indent, y - top)
                canvas.clipRect(0, top, l.width, top + height)
                l.draw(canvas)
                canvas.restore()
                y += height
                first = last
                if (first < l.lineCount) newPage()
            }
        }

        private fun text(s: String, size: Float, bold: Boolean = false, indent: Float = 0f, gap: Float = 2f) {
            draw(layout(inline(s), paint(size, bold), WIDTH - indent), indent)
            y += gap
        }

        private fun table(rows: List<List<String>>) {
            val cols = rows.maxOf { it.size }
            // 열 너비는 글자 수에 비례 (한 열이 지나치게 좁거나 넓지 않게)
            val weights = (0 until cols).map { c ->
                rows.maxOf { it.getOrElse(c) { "" }.length }.coerceIn(5, 40).toFloat()
            }
            val widths = weights.map { WIDTH * it / weights.sum() }
            rows.forEachIndexed { r, row ->
                val cells = (0 until cols).map { c ->
                    layout(inline(row.getOrElse(c) { "" }), paint(9.5f, r == 0), widths[c] - CELL_PAD * 2)
                }
                val h = cells.maxOf { it.height } + CELL_PAD * 2
                if (h > BOTTOM - MARGIN) {   // 한 쪽보다 큰 행은 문단으로 풀어 쓴다
                    row.forEach { text(it, 10f) }
                    return@forEachIndexed
                }
                if (y + h > BOTTOM) newPage()
                var x = MARGIN
                cells.forEachIndexed { c, cell ->
                    if (r == 0) canvas.drawRect(x, y, x + widths[c], y + h, shade)
                    canvas.drawRect(x, y, x + widths[c], y + h, line)
                    canvas.save()
                    canvas.translate(x + CELL_PAD, y + CELL_PAD)
                    cell.draw(canvas)
                    canvas.restore()
                    x += widths[c]
                }
                y += h
            }
            y += 8f
        }

        fun write(markdown: String) {
            newPage()
            val lines = markdown.replace("\r\n", "\n").split("\n")
            var i = 0
            while (i < lines.size) {
                val raw = lines[i]
                val t = raw.trim()
                if (t.startsWith("|")) {
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        val row = lines[i].trim()
                        if (!row.matches(Regex("^\\|[\\s\\-:|]+\\|?$"))) {
                            rows.add(row.removePrefix("|").removeSuffix("|").split("|").map { it.trim() })
                        }
                        i++
                    }
                    if (rows.isNotEmpty()) table(rows)
                    continue
                }
                val indent = (raw.length - raw.trimStart().length) * 4f
                val heading = Regex("^(#{1,6})\\s+(.*)$").find(t)
                when {
                    t.isEmpty() -> y += 6f
                    heading != null -> {
                        val level = heading.groupValues[1].length
                        y += 6f
                        if (y > BOTTOM - 50f) newPage()   // 제목만 쪽 끝에 남지 않게
                        text(heading.groupValues[2], when (level) { 1 -> 17f; 2 -> 14f; 3 -> 12f; else -> 11f },
                            bold = true, gap = 4f)
                    }
                    t == "---" || t == "***" -> {
                        if (y + 10f > BOTTOM) newPage()
                        canvas.drawLine(MARGIN, y + 4f, MARGIN + WIDTH, y + 4f, line)
                        y += 10f
                    }
                    t.startsWith("- [ ] ") -> text("☐ " + t.drop(6), 10.5f, indent = indent + 4f)
                    t.startsWith("- [x] ") -> text("☑ " + t.drop(6), 10.5f, indent = indent + 4f)
                    t.startsWith("- ") || t.startsWith("* ") -> text("• " + t.drop(2), 10.5f, indent = indent + 4f)
                    t.startsWith(">") -> text(t.trimStart('>', ' '), 10.5f, indent = 12f)
                    else -> text(t, 10.5f, indent = indent)
                }
                i++
            }
            page?.let { doc.finishPage(it) }
            page = null
        }
    }
}
