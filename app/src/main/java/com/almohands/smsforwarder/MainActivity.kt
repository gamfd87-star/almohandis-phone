package com.almohands.smsforwarder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forwarder", Context.MODE_PRIVATE) }
    private lateinit var statusText: TextView
    private lateinit var toggle: Switch
    private lateinit var simSpinner: Spinner
    private lateinit var accountsInput: EditText
    private lateinit var sendersInput: EditText
    private lateinit var keywordsInput: EditText

    private val orange = Color.rgb(255, 128, 0)
    private val background = Color.rgb(12, 14, 19)
    private val panel = Color.rgb(25, 28, 36)
    private val muted = Color.rgb(164, 171, 184)
    private val white = Color.WHITE
    private val arabic get() = Locale.getDefault().language == "ar"
    private fun tr(ar: String, en: String) = if (arabic) ar else en
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = background
        window.navigationBarColor = background
        window.decorView.systemUiVisibility = 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(background)
            layoutDirection = if (arabic) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(18), dp(14), dp(18), dp(28))
            addView(root)
        }

        root.addView(header())
        root.addView(heroCard(), margins(bottom = 18))
        root.addView(sectionTitle(tr("إعدادات التحويل", "Forwarding setup"), tr("تحكم في استقبال الرسائل ووجهاتها", "Manage incoming SMS and destinations")), margins(bottom = 10))
        root.addView(simCard(), margins(bottom = 12))
        root.addView(telegramCard(), margins(bottom = 12))
        root.addView(filterCard(), margins(bottom = 12))
        root.addView(saveButton(), margins(top = 4, bottom = 14))
        root.addView(privacyNote())
        setContentView(scroll)

        requestNeededPermissions()
        refreshStatus()
    }

    private fun header(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(18))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_brand)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        row.addView(logo, LinearLayout.LayoutParams(dp(58), dp(58)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        names.addView(text("المهندس فون", 20, white, true))
        names.addView(text(tr("تحويل الرسائل", "SMS Forwarder"), 12, muted, false))
        row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val badge = text("FREE", 11, orange, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = shape(Color.rgb(54, 35, 18), 30)
        }
        row.addView(badge)
        return row
    }

    private fun heroCard(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(53, 34, 19), Color.rgb(28, 29, 37))).apply { cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.rgb(104, 65, 29)) }
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(tr("حالة النظام", "SYSTEM STATUS"), 12, muted, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statusText = text("", 12, orange, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = shape(Color.rgb(63, 43, 23), 24)
        }
        top.addView(statusText)
        box.addView(top)
        box.addView(text(tr("رسائلك، إلى Telegram مباشرة", "Your SMS, delivered to Telegram"), 21, white, true), margins(top = 17, bottom = 5))
        box.addView(text(tr("يتم التحويل من هاتفك مباشرة دون خادم وسيط.", "Forward directly from this phone — no relay server."), 13, muted, false), margins(bottom = 16))
        val divider = View(this).apply { setBackgroundColor(Color.rgb(75, 60, 46)) }
        box.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        toggle = Switch(this).apply {
            text = tr("تشغيل التحويل التلقائي", "Enable automatic forwarding")
            setTextColor(white)
            textSize = 15f
            isChecked = prefs.getBoolean("enabled", false)
            thumbTintList = android.content.res.ColorStateList.valueOf(white)
            trackTintList = android.content.res.ColorStateList.valueOf(orange)
            setOnCheckedChangeListener { _, checked ->
                val hasDestination = prefs.getString("telegram_accounts", "").orEmpty().lineSequence().any { it.contains("|") }
                if (checked && !hasDestination) {
                    isChecked = false
                    Toast.makeText(this@MainActivity, tr("أضف وجهة Telegram أولاً ثم احفظ الإعدادات", "Add and save a Telegram destination first"), Toast.LENGTH_LONG).show()
                } else {
                    prefs.edit().putBoolean("enabled", checked).apply()
                    refreshStatus()
                }
            }
        }
        box.addView(toggle, margins(top = 10))
        return box
    }

    private fun simCard(): View {
        val card = panelCard()
        card.addView(text(tr("الشريحة المستقبلة", "SOURCE SIM"), 12, orange, true))
        card.addView(text(tr("اختر الشريحة التي تريد تحويل رسائلها", "Choose which SIM should forward messages"), 13, muted, false), margins(top = 4, bottom = 10))
        simSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(tr("كلتا الشريحتين", "Both SIM cards"), "SIM 1", "SIM 2"))
            setSelection(prefs.getInt("sim_filter", 0).coerceIn(0, 2))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    prefs.edit().putInt("sim_filter", position).apply()
                }
            }
        }
        card.addView(simSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
        return card
    }

    private fun telegramCard(): View {
        val card = panelCard()
        card.addView(text("TELEGRAM", 12, orange, true))
        card.addView(text(tr("وجهات الاستقبال", "Receiving destinations"), 19, white, true), margins(top = 4, bottom = 4))
        card.addView(text(tr("أضف سطراً لكل مستلم بالصيغة التالية:", "Add one line per destination using this format:"), 13, muted, false), margins(bottom = 8))
        card.addView(text("BOT_TOKEN | CHAT_ID", 12, orange, true).apply {
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = shape(Color.rgb(38, 31, 25), 10)
            gravity = Gravity.CENTER
        }, margins(bottom = 8))
        accountsInput = editField("123456:ABC...|123456789\n987654:XYZ...|987654321", true).apply {
            minLines = 3
            maxLines = 6
            setText(prefs.getString("telegram_accounts", ""))
        }
        card.addView(accountsInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(112)))
        card.addView(text(tr("يمكن استخدام بوت واحد لعدة محادثات أو بوتات مختلفة. ابدأ المحادثة مع البوت وأرسل /start لكل مستلم.", "Use one bot for multiple chats or different bots. Each recipient must open the bot and send /start."), 12, muted, false), margins(top = 8))
        return card
    }

    private fun filterCard(): View {
        val card = panelCard()
        card.addView(text(tr("تصفية الرسائل", "MESSAGE FILTERS"), 12, orange, true))
        card.addView(text(tr("اختياري — اترك الحقول فارغة لتحويل جميع الرسائل", "Optional — leave empty to forward all messages"), 13, muted, false), margins(top = 4, bottom = 8))
        sendersInput = editField(tr("أرقام المرسلين، مفصولة بفواصل", "Allowed sender numbers, comma separated"), false).apply {
            setText(prefs.getString("allowed_senders", ""))
        }
        card.addView(sendersInput)
        keywordsInput = editField(tr("كلمات مطلوبة، مفصولة بفواصل", "Required keywords, comma separated"), false).apply {
            setText(prefs.getString("keywords", ""))
        }
        card.addView(keywordsInput, margins(top = 8))
        return card
    }

    private fun saveButton(): View = Button(this).apply {
        text = tr("حفظ الإعدادات", "Save settings")
        textSize = 16f
        setTextColor(Color.BLACK)
        isAllCaps = false
        background = shape(orange, 14)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener {
            val accounts = accountsInput.text.toString().trim()
            if (accounts.isNotEmpty() && accounts.lineSequence().any { line ->
                    val parts = line.split("|", limit = 2)
                    parts.size != 2 || parts.any { it.isBlank() }
                }) {
                Toast.makeText(this@MainActivity, tr("تحقق من صيغة كل سطر: BOT_TOKEN|CHAT_ID", "Check each line format: BOT_TOKEN|CHAT_ID"), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            prefs.edit()
                .putString("telegram_accounts", accounts)
                .putString("allowed_senders", sendersInput.text.toString().trim())
                .putString("keywords", keywordsInput.text.toString().trim())
                .putInt("sim_filter", simSpinner.selectedItemPosition)
                .putBoolean("enabled", toggle.isChecked && accounts.isNotBlank())
                .apply()
            if (accounts.isBlank()) toggle.isChecked = false
            refreshStatus()
            Toast.makeText(this@MainActivity, tr("تم حفظ الإعدادات على هذا الهاتف", "Settings saved on this phone"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun privacyNote(): View = text(
        tr("تنبيه الخصوصية: رسائلك قد تحتوي على رموز تحقق ومعلومات شخصية. لا تضف إلا حسابات Telegram التي تملكها أو تثق بها. يلزم اتصال إنترنت.", "Privacy: SMS may contain verification codes and personal information. Only add Telegram destinations you own or trust. Internet access is required."),
        12, muted, false
    ).apply { setPadding(dp(4), dp(4), dp(4), dp(8)) }

    private fun panelCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = shape(panel, 18).apply { setStroke(dp(1), Color.rgb(45, 49, 60)) }
    }

    private fun sectionTitle(title: String, subtitle: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 19, white, true))
        addView(text(subtitle, 12, muted, false), margins(top = 3))
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = if (arabic) Gravity.RIGHT else Gravity.LEFT
        textDirection = if (arabic) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
    }

    private fun editField(hintText: String, multi: Boolean) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.rgb(125, 132, 146))
        setTextColor(white)
        textSize = 14f
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = shape(Color.rgb(15, 18, 24), 12).apply { setStroke(dp(1), Color.rgb(55, 60, 73)) }
        inputType = if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (!multi) setSingleLine(true)
        gravity = if (multi) Gravity.TOP or (if (arabic) Gravity.RIGHT else Gravity.LEFT) else Gravity.CENTER_VERTICAL or (if (arabic) Gravity.RIGHT else Gravity.LEFT)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun margins(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    private fun refreshStatus() {
        val active = prefs.getBoolean("enabled", false)
        statusText.text = if (active) tr("● يعمل", "● ACTIVE") else tr("● متوقف", "● PAUSED")
        statusText.setTextColor(if (active) Color.rgb(104, 220, 145) else orange)
    }

    private fun requestNeededPermissions() {
        val needed = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_PHONE_STATE)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
    }
}
