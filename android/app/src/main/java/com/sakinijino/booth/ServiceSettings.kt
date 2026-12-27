package com.sakinijino.booth

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView

internal class ServiceSettings(private val host: MainActivity) {
    private val ink = host.ink
    private val config = Booth.config
    private val dialog = Dialog(host)
    private val info = host.label("", 13)
    private val api = field("API Key", config.apiKey.isNotEmpty())
    private var singleKey = config.singleKey
    private val switchMode = Action(host, "切换鉴权方式") { selectMode(!singleKey) }
    private val single = host.column()
    private val legacy = host.column()
    private val key = field("App Key", config.appKey.isNotEmpty())
    private val access = field("Access Key", config.accessKey.isNotEmpty())
    private val resource = field("Resource ID", false, false).apply { setText(config.resourceId) }
    private val terms = field("英译中术语", false, false).apply {
        setSingleLine(false)
        inputType = inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        gravity = Gravity.TOP or Gravity.START
        paddingDp(12, 9)
        hint = "Booth\nstreaming = 流式传输"
        setText(config.enZhTerms)
    }
    private val termPanel = host.column()
    private val test = Action(host, "测试连接") { submit(true) }
    private val save = Action(host, "保存设置") { submit(false) }
    private var cancelTest: (() -> Unit)? = null

    fun dismiss() = dialog.dismiss()

    private fun selectMode(singleKey: Boolean) {
        this.singleKey = singleKey
        single.visible(singleKey)
        legacy.visible(!singleKey)
        switchMode.update(if (singleKey) "使用 App Key 和 Access Key" else "使用单个 API Key")
        info.visible(false)
    }

    @Suppress("DEPRECATION")
    fun show(onDismiss: () -> Unit) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = host.column().apply {
            background = host.rounded(ink.surface, 20)
            paddingDp(22, 20)
            put(host.row().apply {
                put(host.label("翻译服务设置", 20, bold = true), 0, WRAP, 1f)
                put(Action(host, "", R.drawable.ui_close) { dialog.dismiss() }.apply {
                    contentDescription = "关闭设置"
                }, 44, 44)
            })
            put(host.label("在火山引擎开通 AST 同声传译服务后，填入应用凭据。密钥保存在此设备上。", 14, ink.secondary), top = 7)
            fun android.widget.LinearLayout.row(title: String, input: EditText) {
                put(host.label(title, 14, bold = true).apply { labelFor = input.id }, top = 16)
                put(input, MATCH, 49, top = 6)
            }
            single.row("API Key", api)
            legacy.row("App Key", key)
            legacy.row("Access Key", access)
            put(single)
            put(legacy)
            switchMode.style(ink.teal)
            put(switchMode, MATCH, 44)
            selectMode(singleKey)
            row("Resource ID", resource)
            put(Action(host, "英译中术语", R.drawable.ui_down, endIcon = true) {
                val expand = termPanel.visibility != View.VISIBLE
                termPanel.visible(expand)
                if (expand) terms.requestFocus()
            }.apply { style(ink.teal) }, MATCH, 44)
            put(termPanel.apply {
                visible(false)
                put(host.label("每行填写一个热词或「原词 = 译文」，最多 ${AstProtocol.MAX_TERMS} 条。仅在英译中时发送给火山引擎（含测试连接），不保证每次生效。", 13, ink.secondary).apply {
                    labelFor = terms.id
                })
                put(terms, MATCH, 118, top = 6)
            })
            put(host.label("测试连接不会采集声音。实时翻译会向火山引擎发送播放音频，可能产生服务费用。", 13, ink.secondary).apply {
                paddingDp(12, 12)
                background = host.rounded(ink.base, 12)
            }, top = 18)
            info.visible(false)
            info.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            put(info, top = 10)
            test.style(ink.teal, ink.surface, 12, true)
            save.style(ink.onTeal, ink.teal)
            put(host.row().apply {
                put(test, 0, 48, 1f)
                put(View(host), 10)
                put(save, 0, 48, 1f)
            }, top = 18)
        }
        dialog.setContentView(ScrollView(host).apply { addView(body) })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout(host.dip(minOf(460, host.resources.configuration.screenWidthDp - 32)), WRAP)
        }
        dialog.setOnDismissListener {
            cancelTest?.invoke()
            onDismiss()
        }
        dialog.show()
    }

    private fun field(name: String, saved: Boolean, secret: Boolean = true) = EditText(host).apply {
        id = View.generateViewId()
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            if (secret) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
        setSingleLine()
        textSize = 15f
        setTextColor(ink.text)
        setHintTextColor(ink.secondary)
        background = host.rounded(ink.surface, 11, ink.line)
        paddingDp(12, 0)
        hint = if (saved) "已保存，留空保持不变" else "输入 $name"
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { info.visible(false) }
        })
    }

    private fun message(value: String, success: Boolean) {
        info.text = value
        info.setTextColor(if (success) ink.teal else ink.danger)
        info.visible(true)
    }

    private fun pending(value: Boolean) {
        for (field in listOf(api, key, access, resource, terms)) field.isEnabled = !value
        switchMode.available(!value)
        test.available(!value)
        save.available(!value)
        test.update(if (value) "正在连接…" else "测试连接")
    }

    private fun submit(testOnly: Boolean) {
        val draft = config.copy(
            singleKey = singleKey,
            apiKey = if (singleKey) api.text.toString().trim().ifEmpty { config.apiKey } else config.apiKey,
            appKey = if (singleKey) config.appKey else key.text.toString().trim().ifEmpty { config.appKey },
            accessKey = if (singleKey) config.accessKey else access.text.toString().trim().ifEmpty { config.accessKey },
            resourceId = resource.text.toString().trim(),
            enZhTerms = terms.text.toString().trim(),
        )
        if (!draft.ready) {
            message(if (singleKey) "请填写 API Key 和 Resource ID。" else "请填写 App Key、Access Key 和 Resource ID。", false)
            return
        }
        try {
            AstProtocol.parseEnZhTerms(draft.enZhTerms)
        } catch (error: IllegalArgumentException) {
            termPanel.visible(true)
            terms.requestFocus()
            message(error.message ?: "请检查英译中术语。", false)
            return
        }
        if (!testOnly) {
            if (host.save(draft)) {
                dialog.dismiss()
                host.notifyUser("设置已保存")
            }
            return
        }
        info.visible(false)
        pending(true)
        try {
            cancelTest = AstClient.testConnection(draft) { error ->
                if (dialog.isShowing) {
                    pending(false)
                    message(error ?: "连接成功，点击保存即可使用。", error == null)
                }
            }
        } catch (_: Exception) {
            pending(false)
            message("连接失败，请检查服务配置和网络。", false)
        }
    }
}
