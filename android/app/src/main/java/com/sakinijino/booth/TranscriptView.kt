package com.sakinijino.booth

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import java.util.Locale

internal class TranscriptView(private val host: MainActivity) : LinearLayout(host) {
    private val ink = host.ink
    private val heading = host.label("实时字幕", 16, bold = true)
    private val count = host.label("", 12, ink.secondary)
    private val export = Action(host, "导出", R.drawable.ui_download, 13, onClick = host::export)
    private val more = Action(host, "", R.drawable.ui_more) { options() }
    private val prompt = host.label("", 20, bold = true)
    private val message = host.label("", 14, ink.secondary)
    private val demo = Action(host, "体验离线字幕", R.drawable.ui_play, onClick = host::demo)
    private val privacy = host.label("无需密钥 · 不采集声音", 12, ink.secondary)
    private val empty = ScrollView(host)
    private val rows = CaptionAdapter(host)
    private val list = ListView(host)
    private val latest = Action(host, "回到最新", R.drawable.ui_arrow, 13) { bottom() }
    private var following = true
    private var dragging = false

    init {
        orientation = VERTICAL
        card(ink)
        put(host.row().apply {
            setPadding(host.dip(18), 0, host.dip(5), 0)
            put(heading, WRAP)
            count.paddingDp(8, 0)
            put(count, 0, WRAP, 1f)
            put(export, 72, 44)
            more.contentDescription = "字幕选项"
            put(more, 44, 44)
        }, MATCH, 55)
        put(View(host).apply { setBackgroundColor(ink.line) }, MATCH, 1)
        empty.isFillViewport = true
        empty.addView(emptyContent())
        list.apply {
            adapter = rows
            divider = ColorDrawable(ink.line)
            dividerHeight = host.dip(1)
            paddingDp(16, 0)
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView, state: Int) {
                    dragging = state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                    following = !canScrollVertically(1)
                    latest.visible(!following && rows.count > 0)
                }

                override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                    val hasMore = canScrollVertically(1)
                    if (dragging || !Booth.config.autoScroll) following = !hasMore
                    latest.visible(hasMore && !following && total > 0)
                }
            })
        }
        latest.apply {
            style(ink.teal, ink.surface, 22, true)
            elevation = host.dip(3).toFloat()
            visible(false)
        }
        put(FrameLayout(host).apply {
            addView(list, MATCH, MATCH)
            addView(empty, MATCH, MATCH)
            addView(latest, FrameLayout.LayoutParams(host.dip(128), host.dip(44),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = host.dip(12) })
        }, MATCH, 0, 1f)
    }

    private fun emptyContent() = host.column().apply {
        gravity = Gravity.CENTER
        paddingDp(22, 16)
        put(Wave(host, ink), MATCH, 70)
        prompt.gravity = Gravity.CENTER
        put(prompt, top = 17)
        message.apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
        }
        put(message, top = 9)
        demo.style(ink.teal, ink.surface, 13, true)
        put(demo, 176, 48, top = 22)
        privacy.gravity = Gravity.CENTER
        put(privacy, top = 10)
    }

    private fun options() {
        val c = Booth.config
        val menu = PopupMenu(host, more)
        menu.menu.apply {
            add(0, 1, 0, "显示原文").setCheckable(true).isChecked = c.showSource
            add(0, 2, 1, "自动滚动").setCheckable(true).isChecked = c.autoScroll
            if (!Booth.active) {
                add(0, 5, 2, "检测系统音频")
                add(0, 3, 3, "体验离线字幕")
                if (rows.count > 0) add(0, 4, 3, "清空记录")
            }
        }
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> host.save(c.copy(showSource = !c.showSource))
                2 -> if (host.save(c.copy(autoScroll = !c.autoScroll)) && !c.autoScroll) bottom()
                3 -> host.demo()
                4 -> host.clearHistory()
                5 -> host.checkAudio()
            }
            true
        }
        menu.show()
    }

    private fun bottom() {
        following = true
        latest.visible(false)
        if (rows.count > 0) list.setSelection(rows.count - 1)
    }

    fun refresh() {
        val n = Booth.entries.size
        val active = Booth.active
        val ready = Booth.config.ready
        heading.text = if (host.demoHistory && n > 0) "示例字幕" else "实时字幕"
        count.text = if (n > 0) "$n 句" else ""
        export.available(n > 0)
        empty.visible(n == 0)
        list.visible(n > 0)
        if (n == 0) {
            following = true
            latest.visible(false)
            prompt.text = when {
                Booth.phase == Phase.CHECKING -> Booth.status
                active -> "正在等待声音"
                ready -> "准备好开始同传了"
                else -> "听懂正在播放的内容"
            }
            message.text = when {
                Booth.phase == Phase.CHECKING -> "检测最长 30 秒，期间不保存、不上传音频。"
                active -> "播放一段视频或音频，字幕会显示在这里。"
                ready -> "播放视频或音频，点击「开始翻译」即可。"
                else -> "配置火山引擎 AST 服务，即可实时翻译其他应用播放的声音。"
            }
            demo.visible(!active)
            privacy.visible(!active)
        }
        rows.update(n)
        if (n > 0 && following && !dragging && Booth.config.autoScroll) bottom()
    }
}

// Keep the count stable between notifications even while the activity is stopped.
private class CaptionAdapter(private val host: MainActivity) : BaseAdapter() {
    private var size = 0
    fun update(count: Int) {
        size = count
        notifyDataSetChanged()
    }

    override fun getCount() = size
    override fun getItem(position: Int) = Booth.entries.getOrNull(position)
    override fun getItemId(position: Int) = position.toLong()
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
        val row = recycled as? CaptionRow ?: CaptionRow(host)
        getItem(position)?.let { row.bind(it) }
        return row
    }
}

private class CaptionRow(host: MainActivity) : LinearLayout(host) {
    private val ink = host.ink
    private val time = host.label("", 11, ink.secondary)
    private val source = host.label("", 14, ink.secondary)
    private val translation = host.label("", 18, bold = true)

    init {
        paddingDp(0, 16)
        time.typeface = Typeface.MONOSPACE
        put(time, WRAP, WRAP, top = 3)
        put(context.column().apply {
            setPadding(context.dip(12), 0, 0, 0)
            put(source)
            put(translation)
        }, 0, WRAP, 1f)
    }

    fun bind(item: Caption) {
        time.text = item.startMs?.let {
            String.format(Locale.ROOT, "%02d:%02d", it / 60000, it / 1000 % 60)
        } ?: "···"
        val original = Booth.config.showSource && item.source.isNotBlank()
        source.visible(original)
        source.text = item.source
        source.setTextColor(if (item.sourceFinal) ink.secondary else ink.teal)
        translation.visible(!original || item.translation.isNotBlank())
        translation.setPadding(0, if (original) context.dip(6) else 0, 0, 0)
        translation.text = item.translation.ifBlank { "正在翻译…" }
        translation.setTextColor(if (item.translationFinal) ink.text else ink.teal)
    }
}

private class Wave(context: Context, private val ink: Ink) : View(context) {
    private val bars = intArrayOf(4,6,11,7,16,24,11,18,38,55,34,20,43,70,44,23,15,31,49,35,17,24,12,8,14,6,4)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private var gradient: LinearGradient? = null
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val top = if (ink == Ink.DARK) ink.teal else 0xff27c6a6.toInt()
        val bottom = if (ink == Ink.DARK) 0xff28b49a.toInt() else 0xff058976.toInt()
        gradient = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val unit = minOf(width / 214f, height / 74f)
        paint.strokeWidth = unit * 4
        for ((i, h) in bars.withIndex()) {
            paint.shader = if (i == 16) null else gradient
            paint.color = 0xffedb04c.toInt()
            paint.alpha = 255 - kotlin.math.abs(i - 13) * 15
            val x = width / 2f + (i - 13) * 8 * unit
            val half = (h - 3) * unit / 2f
            canvas.drawLine(x, height / 2f - half, x, height / 2f + half, paint)
        }
    }
}
