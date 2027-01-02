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
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import org.json.JSONArray

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forwarder", Context.MODE_PRIVATE) }
    private var isDark = true
    private val orange = Color.rgb(53, 183, 255)
    private val accentBlue = Color.rgb(44, 112, 245)
    private val gold = Color.rgb(232, 185, 92)
    private val bg get() = if (isDark) Color.rgb(7, 13, 25) else Color.rgb(243, 247, 252)
    private val panel get() = if (isDark) Color.rgb(16, 27, 45) else Color.WHITE
    private val panel2 get() = if (isDark) Color.rgb(24, 40, 63) else Color.rgb(231, 239, 249)
    private val white get() = if (isDark) Color.rgb(242, 247, 255) else Color.rgb(25, 39, 60)
    private val muted get() = if (isDark) Color.rgb(151, 169, 194) else Color.rgb(101, 119, 145)
    private var page = 0
    private val expandedTelegramBots = mutableSetOf<String>()
    private var telegramSection = 0
    private lateinit var content: LinearLayout
    private lateinit var pageTitle: TextView
    private lateinit var language: String
    private lateinit var status: TextView
    private lateinit var masterSwitch: Switch
    private lateinit var tokenInput: EditText
    private lateinit var senderInput: EditText
    private lateinit var keywordInput: EditText
    private lateinit var simSpinner: Spinner

    private val BACKUP_CREATE_REQUEST = 7101
    private val BACKUP_RESTORE_REQUEST = 7102
    private val BACKUP_MIME = "application/json"
    private val ar get() = language == "ar"
    private fun tr(a: String, e: String) = if (ar) a else e
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        language = prefs.getString("language", Locale.getDefault().language)?.takeIf { it == "ar" || it == "en" }
            ?: "ar"
        isDark = prefs.getBoolean("dark_mode", true)
        if (!prefs.contains("allowed_senders")) {
            prefs.edit()
                .putString("allowed_senders", "781335553,778928872,الكريمي,AlKuraimi,جيب,Jeeb")
                .putBoolean("sender_filter_enabled", false)
                .apply()
        }
        buildShell()
        showPage(0)
        requestPermissionsIfNeeded()
    }

    private fun buildShell() {
        window.statusBarColor = bg
        window.navigationBarColor = panel
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isDark) 0 else
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutDirection = if (ar) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(if (isDark) Color.rgb(20, 42, 72) else Color.rgb(226, 240, 255), panel)).apply {
                cornerRadius = dp(25).toFloat()
                setStroke(dp(1), if (isDark) Color.rgb(43, 72, 108) else Color.rgb(211, 226, 244))
            }
        }
        val mark = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "المهندس فون لخدمات الاتصالات – تحويل الرسائل"
        }
        header.addView(mark, LinearLayout.LayoutParams(dp(54), dp(54)))
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, dp(8), 0)
        }
        brand.addView(label("المهندس فون", 18, white, true))
        brand.addView(label(tr("إدارة الرسائل والوجهات", "MESSAGES • ROUTING • CONTROL"), 9, orange, true), lp(top = 4))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))

        val languageButton = TextView(this).apply {
            text = if (ar) "EN" else "ع"
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(orange)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(panel2, 12)
            setOnClickListener {
                language = if (ar) "en" else "ar"
                prefs.edit().putString("language", language).apply()
                buildShell()
                showPage(page)
            }
        }
        header.addView(languageButton)
        val themeButton = TextView(this).apply {
            text = if (isDark) "☀" else "☾"
            gravity = Gravity.CENTER
            textSize = 18f
            setTextColor(orange)
            background = rounded(panel2, 12)
            setOnClickListener {
                isDark = !isDark
                prefs.edit().putBoolean("dark_mode", isDark).apply()
                buildShell()
                showPage(page)
            }
        }
        header.addView(themeButton, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(7) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(15), dp(10), dp(15), dp(13))
        })

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(1), dp(4), dp(13))
        }
        pageTitle = label("", 25, white, true)
        titleWrap.addView(pageTitle)
        titleWrap.addView(label(tr("مركز التحكم الذكي", "SMART CONTROL CENTER"), 10, orange, true), lp(top = 5))
        root.addView(titleWrap, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(17), 0, dp(17), 0)
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(15), 0, dp(15), dp(15))
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(9), dp(8), dp(10))
            background = roundedTop(panel, 25).apply {
                setStroke(dp(1), if (isDark) Color.rgb(36, 57, 84) else Color.rgb(214, 225, 239))
            }
        }
        val navs = listOf(
            Pair("⌂", tr("الرئيسية", "Home")),
            Pair("◎", tr("الوجهات", "Destinations")),
            Pair("▣", tr("الشرائح", "SIMs")),
            Pair("≡", tr("السجل", "History")),
            Pair("⚙", tr("المزيد", "More"))
        )
        navs.forEachIndexed { index, item ->
            val selected = index == page
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(8), dp(5), dp(7))
                if (selected) background = rounded(if (isDark) Color.rgb(24, 74, 112) else Color.rgb(218, 239, 255), 16)
                setOnClickListener { showPage(index) }
            }
            tab.addView(label(item.first, 20, if (selected) orange else muted, true).apply { gravity = Gravity.CENTER })
            tab.addView(label(item.second, 10, if (selected) orange else muted, selected).apply { gravity = Gravity.CENTER }, lp(top = 2))
            nav.addView(tab, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
    }

    private fun showPage(index: Int) {
        page = index
        pageTitle.text = when (index) {
            0 -> tr("لوحة التحكم", "Dashboard")
            1 -> tr("وجهات التحويل", "Destinations")
            2 -> tr("إدارة الشرائح", "SIM management")
            3 -> tr("سجل الرسائل", "Message history")
            4 -> tr("مركز المهندس فون", "Almohands Center")
            else -> tr("الدعم الفني والمشاكل", "Support & troubleshooting")
        }
        content.removeAllViews()
        when (index) {
            0 -> homePage()
            1 -> destinationsPage()
            2 -> simsPage()
            3 -> activityPage()
            4 -> morePage()
            else -> supportPage()
        }
        buildShellNavOnly()
    }

    private fun buildShellNavOnly() {
        // Rebuild navigation selection without recreating page content.
        val root = (content.parent as? ScrollView)?.parent as? LinearLayout ?: return
        val nav = root.getChildAt(root.childCount - 1) as? LinearLayout ?: return
        nav.removeAllViews()
        val items = listOf(tr("الرئيسية", "Home"), tr("الوجهات", "Destinations"), tr("الشرائح", "SIMs"), tr("السجل", "Activity"), tr("المزيد", "More"))
        val glyphs = listOf("⌂", "◎", "▣", "≡", "⚙")
        items.forEachIndexed { i, item ->
            val selected = i == page
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(7), dp(4), dp(6))
                if (selected) background = rounded(if (isDark) Color.rgb(24, 74, 112) else Color.rgb(218, 239, 255), 16)
                setOnClickListener { showPage(i) }
            }
            tab.addView(label(glyphs[i], 21, if (selected) orange else muted, true).apply { gravity = Gravity.CENTER })
            tab.addView(label(item, 10, if (selected) orange else muted, selected).apply { gravity = Gravity.CENTER }, lp(top = 2))
            nav.addView(tab, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun homePage() {
        val active = prefs.getBoolean("enabled", false)
        val hero = card(true).apply { setPadding(dp(21), dp(22), dp(21), dp(22)) }
        hero.addView(rowOf(
            label("ALMOHANDS  /  MESSAGING", 10, orange, true),
            label(if (active) tr("● يعمل الآن", "● RUNNING") else tr("● متوقف", "● STOPPED"), 11,
                if (active) Color.rgb(74, 205, 137) else muted, true)
        ))
        hero.addView(label(tr("مرحباً بك في", "WELCOME TO"), 10, gold, true), lp(top = 19))
        hero.addView(label(tr("مركز الرسائل الذكي", "SMART MESSAGING HUB"), 24, white, true), lp(top = 6))
        hero.addView(label(
            tr("استقبل رسائل SMS وحوّلها تلقائياً إلى مجموعات Telegram التي تحددها.",
                "Receive SMS and automatically forward them to your selected Telegram groups."),
            12, muted, false
        ), lp(top = 7, bottom = 17))

        val control = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = rounded(if (isDark) Color.rgb(18, 25, 35) else Color.rgb(255, 255, 255), 15)
        }
        val controlText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controlText.addView(label(tr("التحويل التلقائي", "Automatic forwarding"), 14, white, true))
        controlText.addView(label(
            if (active) tr("استقبال وتحويل الرسائل مفعّل", "Message forwarding is enabled")
            else tr("شغّل الخدمة لبدء التحويل", "Turn on to start forwarding"),
            10, muted, false
        ), lp(top = 3))
        control.addView(controlText, LinearLayout.LayoutParams(0, -2, 1f))
        masterSwitch = Switch(this).apply {
            text = ""
            isChecked = active
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            trackTintList = android.content.res.ColorStateList.valueOf(orange)
            setOnCheckedChangeListener { _, checked ->
                if (!checked) {
                    prefs.edit().putBoolean("enabled", false).apply()
                    showPage(0)
                    return@setOnCheckedChangeListener
                }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) {
                    isChecked = false
                    requestPermissionsIfNeeded()
                    Toast.makeText(this@MainActivity, tr("اسمح للتطبيق باستقبال الرسائل أولاً.", "Allow SMS permission first."), Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
                if (!TelegramConfigStore.hasConfiguredDestination(this@MainActivity)) {
                    isChecked = false
                    Toast.makeText(this@MainActivity, tr("أضف وجهة Telegram أولاً", "Add a Telegram destination first"), Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
                prefs.edit().putBoolean("enabled", true).apply()
                Toast.makeText(this@MainActivity, tr("تم تشغيل خدمة التحويل", "Forwarding service started"), Toast.LENGTH_SHORT).show()
                showPage(0)
            }
        }
        control.addView(masterSwitch)
        hero.addView(control)
        content.addView(hero, lp(bottom = 14))

        content.addView(sectionHeader(tr("نظرة عامة", "OVERVIEW"),
            tr("حالة منصتك في لمحة", "Your service at a glance")), lp(bottom = 9))
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stats.addView(metricCard("01", tr("وجهات نشطة", "Active destinations"),
            destinationCount().toString() + tr(" مجموعة", " groups")),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        stats.addView(metricCard("02", tr("حالة النظام", "System status"),
            if (prefs.getString("last_forward_error", null).isNullOrBlank()) tr("جاهز للعمل", "Ready")
            else tr("يتطلب المراجعة", "Check needed")),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
        content.addView(stats, lp(bottom = 17))

        content.addView(sectionHeader(tr("اختصارات سريعة", "QUICK ACCESS"),
            tr("انتقل مباشرة إلى أدوات الإدارة", "Go straight to management tools")), lp(bottom = 9))
        content.addView(actionRow("◎", tr("بوتات ومجموعات Telegram", "Telegram bots & groups"),
            tr("إضافة الوجهات وضبط التوجيه", "Add destinations and routing rules")) { showPage(1) }, lp(bottom = 8))
        content.addView(actionRow("▣", tr("الشرائح والمرسلون", "SIMs & senders"),
            tr("إعداد مصادر الرسائل والفلاتر", "Configure message sources and filters")) { showPage(2) }, lp(bottom = 8))
        content.addView(actionRow("≡", tr("سجل الرسائل", "Message history"),
            tr("راجع الرسائل ونتيجة التحويل", "Review messages and delivery status")) { showPage(3) }, lp(bottom = 8))
        content.addView(brandFooter(), lp(top = 9, bottom = 12))
    }

    private fun requestBatteryExemption() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            if (!power.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = android.net.Uri.parse("package:$packageName") }
                    startActivity(intent)
                } catch (_: Exception) { startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            } else Toast.makeText(this, tr("استثناء توفير البطارية مفعّل بالفعل", "Battery optimization is already disabled"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun destinationsPage() {
        migrateLegacyTelegramConfig()
        content.addView(sectionHeader(tr("مركز إدارة Telegram", "TELEGRAM MANAGEMENT CENTER"),
            tr("اختر القسم الذي تريد إدارته", "Choose the area you want to manage")), lp(bottom = 12))

        if (telegramSection == 0) {
            val bots = TelegramConfigStore.bots(this)
            val groups = TelegramConfigStore.groups(this)
            val enabledGroups = groups.count { it.enabled }
            val summary = card(true)
            summary.addView(label(tr("إدارة منظمة وسهلة", "ORGANIZED TELEGRAM CONTROL"), 10, gold, true))
            summary.addView(label(tr("كل إعداد في قسم مستقل", "Every setting in its own section"), 20, white, true), lp(top = 5))
            summary.addView(label(tr("لن تحتاج إلى التمرير بين قوائم طويلة. افتح القسم المطلوب فقط.", "No more scrolling through long lists. Open only the section you need."),
                12, muted, false), lp(top = 6))
            val counts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            listOf(
                tr("البوتات", "BOTS") to bots.size.toString(),
                tr("المجموعات", "GROUPS") to groups.size.toString(),
                tr("مفعّلة", "ACTIVE") to enabledGroups.toString()
            ).forEach { item ->
                val metric = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = rounded(panel2, 13)
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    addView(label(item.second, 18, gold, true))
                    addView(label(item.first, 9, muted, true), lp(top = 3))
                }
                counts.addView(metric, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = dp(3); marginEnd = dp(3)
                })
            }
            summary.addView(counts, lp(top = 14))
            content.addView(summary, lp(bottom = 12))

            telegramSectionTile("🤖", tr("البوتات", "Bots"), tr("إضافة البوتات وتعديلها وحذفها", "Add, edit and remove Telegram bots"),
                bots.size.toString()) { telegramSection = 1; showPage(1) }
            telegramSectionTile("👥", tr("المجموعات", "Groups"), tr("إدارة المجموعات وربطها بالبوتات", "Manage groups and link them to bots"),
                groups.size.toString()) { telegramSection = 2; showPage(1) }
            telegramSectionTile("⇄", tr("التوجيه والفلترة", "Routing & filters"),
                tr("تحديد كيفية توزيع الرسائل والمرسلين", "Choose how messages and senders are routed"), "") {
                telegramSection = 3; showPage(1)
            }
            telegramSectionTile("✓", tr("اختبار الاتصال", "Connection test"),
                tr("إرسال رسالة تجريبية إلى مجموعة مفعّلة", "Send a test message to an enabled group"), "") {
                testTelegramConnection()
            }
            return
        }

        content.addView(secondaryButton("←  " + tr("العودة إلى مركز إدارة Telegram", "Back to Telegram center")) {
            telegramSection = 0
            showPage(1)
        }, lp(bottom = 12))

        when (telegramSection) {
            1 -> telegramBotsSection()
            2 -> telegramGroupsSection()
            3 -> telegramRoutingSection()
            else -> { telegramSection = 0; destinationsPage() }
        }
    }

    private fun telegramSectionTile(icon: String, title: String, subtitle: String, count: String, action: () -> Unit) {
        val tile = card().apply {
            setPadding(dp(15), dp(15), dp(15), dp(15))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(label(icon, 27, orange, true), LinearLayout.LayoutParams(dp(42), -2))
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(label(title, 16, white, true))
        details.addView(label(subtitle, 11, muted, false), lp(top = 4))
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        if (count.isNotBlank()) row.addView(label(count, 17, gold, true))
        row.addView(label("›", 25, muted, true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        tile.addView(row)
        content.addView(tile, lp(bottom = 9))
    }

    private fun telegramBotsSection() {
        val bots = TelegramConfigStore.bots(this)
        content.addView(sectionHeader(tr("البوتات المحفوظة", "SAVED BOTS"),
            tr("كل بوت يظهر هنا بشكل مستقل", "Each bot is managed independently")), lp(bottom = 10))
        if (bots.isEmpty()) content.addView(label(tr("لم تضف أي بوت بعد.", "No bots added yet."), 13, muted, false), lp(bottom = 10))
        bots.forEach { bot ->
            val linkedGroups = TelegramConfigStore.groups(this).filter { it.botId == bot.id }
            val linked = linkedGroups.size
            val expanded = expandedTelegramBots.contains(bot.id)
            val c = card()
            c.addView(rowOf(label("🤖  " + bot.name.ifBlank { "Telegram Bot" }, 16, white, true),
                label("$linked " + tr("مجموعات", "groups"), 11, gold, true)))
            c.addView(label(tr("رمز البوت محفوظ بشكل مشفر على الجهاز", "Bot token is stored securely on this device"),
                11, muted, false), lp(top = 6))
            c.addView(secondaryButton(
                (if (expanded) "⌃  " else "⌄  ") + tr("عرض المجموعات المرتبطة بهذا البوت", "Show groups linked to this bot")
            ) {
                if (expanded) expandedTelegramBots.remove(bot.id) else expandedTelegramBots.add(bot.id)
                showPage(1)
            }, lp(top = 10))
            if (expanded) {
                val groupPanel = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = rounded(panel2, 15)
                }
                groupPanel.addView(label(tr("المجموعات المرتبطة", "LINKED GROUPS"), 10, gold, true))
                if (linkedGroups.isEmpty()) {
                    groupPanel.addView(label(tr("لا توجد مجموعات مرتبطة بهذا البوت.", "No groups are linked to this bot."),
                        12, muted, false), lp(top = 7))
                } else {
                    linkedGroups.forEach { group ->
                        val groupRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                        }
                        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        details.addView(label(group.name, 13, white, true))
                        val kind = if (group.isMain) tr("المجموعة العامة", "Main group")
                            else group.service.ifBlank { tr("مجموعة خدمة", "Service group") }
                        details.addView(label(kind + " · " +
                            if (group.enabled) tr("مفعّلة", "Enabled") else tr("متوقفة", "Disabled"),
                            10, muted, false), lp(top = 3))
                        groupRow.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                        groupRow.addView(secondaryButton(tr("تعديل", "Edit")) { showGroupDialog(group, bot.id) },
                            LinearLayout.LayoutParams(dp(76), dp(38)).apply { marginStart = dp(8) })
                        groupPanel.addView(groupRow)
                    }
                }
                groupPanel.addView(primaryButton("+  " + tr("إضافة مجموعة لهذا البوت", "Add a group to this bot")) {
                    showGroupDialog(null, bot.id)
                }, lp(top = 8))
                c.addView(groupPanel, lp(top = 9))
            }
            c.addView(secondaryButton(tr("تعديل بيانات البوت", "Edit bot details")) { showBotDialog(bot) }, lp(top = 10))
            c.addView(secondaryButton(tr("حذف البوت", "Delete bot")) {
                val hasGroups = TelegramConfigStore.groups(this).any { it.botId == bot.id }
                if (hasGroups) showHelp(tr("لا يمكن حذف البوت قبل حذف مجموعاته أو ربطها ببوت آخر.",
                    "Remove or reassign this bot's groups before deleting it."))
                else {
                    TelegramConfigStore.save(this, TelegramConfigStore.bots(this).filterNot { it.id == bot.id },
                        TelegramConfigStore.groups(this))
                    showPage(1)
                }
            }, lp(top = 6))
            content.addView(c, lp(bottom = 10))
        }
        content.addView(primaryButton("+  " + tr("إضافة بوت جديد", "Add new bot")) { showBotDialog(null) })
    }

    private fun telegramGroupsSection() {
        val bots = TelegramConfigStore.bots(this)
        val groups = TelegramConfigStore.groups(this)
        content.addView(sectionHeader(tr("المجموعات", "GROUPS"),
            tr("اعرض وعدّل كل المجموعات في مكان واحد", "View and edit all groups in one place")), lp(bottom = 10))
        if (groups.isEmpty()) content.addView(label(tr("لا توجد مجموعات مضافة حتى الآن.", "No groups have been added yet."),
            13, muted, false), lp(bottom = 10))
        groups.forEach { group ->
            val botName = bots.firstOrNull { it.id == group.botId }?.name ?: tr("بوت غير معروف", "Unknown bot")
            val subtitle = (if (group.isMain) tr("المجموعة العامة", "Main group") else group.service.ifBlank { tr("مجموعة خدمة", "Service group") }) +
                " · " + botName + " · " + if (group.enabled) tr("مفعّلة", "Enabled") else tr("متوقفة", "Disabled")
            val c = card()
            c.addView(rowOf(label(if (group.isMain) "⌂" else "👥", 21, orange, true),
                label(if (group.enabled) tr("مفعّلة", "ON") else tr("متوقفة", "OFF"), 10,
                    if (group.enabled) gold else muted, true)))
            c.addView(label(group.name, 16, white, true), lp(top = 5))
            c.addView(label(subtitle, 11, muted, false), lp(top = 4))
            c.addView(secondaryButton(tr("تعديل المجموعة", "Edit group")) { showGroupDialog(group) }, lp(top = 10))
            c.addView(secondaryButton(tr("حذف المجموعة", "Delete group")) {
                android.app.AlertDialog.Builder(this)
                    .setMessage(tr("هل تريد حذف هذه المجموعة؟", "Delete this group?"))
                    .setNegativeButton(tr("إلغاء", "Cancel"), null)
                    .setPositiveButton(tr("حذف", "Delete")) { _, _ ->
                        TelegramConfigStore.save(this, TelegramConfigStore.bots(this),
                            TelegramConfigStore.groups(this).filterNot { it.id == group.id })
                        showPage(1)
                    }.show()
            }, lp(top = 6))
            content.addView(c, lp(bottom = 10))
        }
        content.addView(primaryButton("+  " + tr("إضافة مجموعة جديدة", "Add new group")) { showGroupDialog(null) })
    }

    private fun telegramRoutingSection() {
        content.addView(sectionHeader(tr("التوجيه والفلترة", "ROUTING & FILTERS"),
            tr("تحكم في الرسائل التي يتم تحويلها", "Control which messages are forwarded")), lp(bottom = 10))
        val filterCard = card()
        filterCard.addView(label(tr("فلترة المرسلين", "SENDER FILTER"), 11, orange, true))
        filterCard.addView(label(tr("اختر بين تحويل الكل أو جهات محددة", "Choose all messages or selected senders"), 18, white, true), lp(top = 5))
        filterCard.addView(label(tr("الوضع الافتراضي يحوّل جميع الرسائل. فعّل الفلترة فقط إذا أردت استقبال رسائل أرقام أو أسماء محددة.",
            "All messages are forwarded by default. Enable filtering only for selected senders."), 12, muted, false), lp(top = 6))
        val senderSwitch = Switch(this).apply {
            text = tr("تحديد أرقام وأسماء معينة فقط", "Only selected numbers and names")
            textSize = 13f; setTextColor(white); isChecked = prefs.getBoolean("sender_filter_enabled", false)
            thumbTintList = android.content.res.ColorStateList.valueOf(white)
            trackTintList = android.content.res.ColorStateList.valueOf(orange)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("sender_filter_enabled", checked).apply() }
        }
        filterCard.addView(senderSwitch, lp(top = 10))
        senderInput = edit(tr("781335553، 778928872، الكريمي، جيب", "781335553, 778928872, AlKuraimi, Jeeb"), true).apply {
            minLines = 3; maxLines = 6
            setText(prefs.getString("allowed_senders", "781335553,778928872,الكريمي,AlKuraimi,جيب,Jeeb"))
        }
        filterCard.addView(senderInput, LinearLayout.LayoutParams(-1, dp(105)).apply { topMargin = dp(8) })
        filterCard.addView(primaryButton(tr("حفظ قائمة المرسلين", "Save sender list")) { saveSenderFilter() }, lp(top = 12))
        filterCard.addView(label(tr("فلترة حسب محتوى الرسالة", "FILTER BY MESSAGE CONTENT"), 11, orange, true), lp(top = 14))
        filterCard.addView(label(tr("اترك الحقل فارغاً لاستقبال كل المحتوى. إذا أضفت كلمات، تُحوّل الرسائل التي تحتوي على واحدة منها فقط.",
            "Leave empty to accept any content. When keywords are added, only messages containing at least one are forwarded."), 12, muted, false), lp(top = 5))
        keywordInput = edit(tr("مثال: رمز التحقق، OTP، تم إيداع", "Example: verification code, OTP, deposit"), true).apply {
            minLines = 2; maxLines = 4; setText(prefs.getString("keywords", ""))
        }
        filterCard.addView(keywordInput, LinearLayout.LayoutParams(-1, dp(86)).apply { topMargin = dp(8) })
        filterCard.addView(primaryButton(tr("حفظ كلمات الفلترة", "Save keyword filter")) {
            val words = keywordInput.text.toString().split(',', ';', '\n')
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            prefs.edit().putString("keywords", words.joinToString(",")).apply()
            Toast.makeText(this, tr("تم حفظ فلترة المحتوى", "Content filter saved"), Toast.LENGTH_SHORT).show()
        }, lp(top = 8))
        filterCard.addView(secondaryButton(tr("تحويل جميع الرسائل", "Forward all messages")) {
            prefs.edit().putBoolean("sender_filter_enabled", false).apply()
            senderSwitch.isChecked = false
        }, lp(top = 8))
        content.addView(filterCard)
    }

    private fun migrateLegacyTelegramConfig() {
        if (TelegramConfigStore.groups(this).isNotEmpty()) return
        val legacy = prefs.getString("telegram_accounts", "").orEmpty().lineSequence()
            .map { it.trim() }.filter { it.contains("|") }
        val bots = mutableListOf<TelegramBot>()
        val groups = mutableListOf<TelegramGroup>()
        legacy.forEachIndexed { index, line ->
            val p = line.split("|", limit = 2)
            if (p.size == 2 && p[0].isNotBlank() && p[1].isNotBlank()) {
                val botId = "legacy_bot_$index"
                bots.add(TelegramBot(botId, "Bot ${index + 1}", p[0].trim()))
                groups.add(TelegramGroup("legacy_group_$index", if (index == 0) tr("المجموعة العامة", "Main group") else "Group ${index + 1}",
                    "", p[1].trim(), botId, "", "", true, index == 0))
            }
        }
        if (bots.isNotEmpty()) TelegramConfigStore.save(this, bots, groups)
    }

    private fun showBotDialog(existing: TelegramBot?) {
        val name = edit(tr("اسم البوت", "Bot name"), false).apply { setText(existing?.name.orEmpty()) }
        val token = edit(tr("رمز البوت Token", "Bot token"), false).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(existing?.token.orEmpty())
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        box.addView(label(tr("اسم البوت", "Bot name"), 12, muted, true)); box.addView(name, lp(bottom = 8))
        box.addView(label(tr("رمز البوت السري", "Secret bot token"), 12, muted, true)); box.addView(token)
        android.app.AlertDialog.Builder(this).setTitle(if (existing == null) tr("إضافة بوت", "Add bot") else tr("تعديل البوت", "Edit bot"))
            .setView(box).setNegativeButton(tr("إلغاء", "Cancel"), null)
            .setPositiveButton(tr("حفظ", "Save")) { _, _ ->
                val n = name.text.toString().trim(); val t = token.text.toString().trim()
                if (n.isBlank() || t.isBlank()) { showHelp(tr("أدخل اسم البوت ورمزه.", "Enter the bot name and token.")); return@setPositiveButton }
                val bots = TelegramConfigStore.bots(this)
                val id = existing?.id ?: java.util.UUID.randomUUID().toString()
                val updated = TelegramBot(id, n, t)
                val next = if (existing == null) bots + updated else bots.map { if (it.id == id) updated else it }
                TelegramConfigStore.save(this, next, TelegramConfigStore.groups(this))
                showPage(1)
            }.show()
    }

    private fun showGroupDialog(existing: TelegramGroup?, preferredBotId: String? = null) {
        val bots = TelegramConfigStore.bots(this)
        if (bots.isEmpty()) { showHelp(tr("أضف بوتاً أولاً، ثم أضف المجموعة واربطها به.", "Add a bot first, then create and link a group.")); return }
        val name = edit(tr("اسم المجموعة", "Group name"), false).apply { setText(existing?.name.orEmpty()) }
        val link = edit(tr("رابط المجموعة (اختياري)", "Group link (optional)"), false).apply { setText(existing?.link.orEmpty()) }
        val chat = edit(tr("رقم المجموعة Chat ID", "Group Chat ID"), false).apply { setText(existing?.chatId.orEmpty()) }
        val service = edit(tr("اسم الخدمة (مثلاً النجم)", "Service name (e.g. AlNajm)"), false).apply { setText(existing?.service.orEmpty()) }
        val patterns = edit(tr("أرقام أو أسماء المرسلين المطابقة، افصل بينها بفاصلة", "Matching sender numbers or names, comma separated"), true).apply {
            setText(existing?.patterns.orEmpty()); minLines = 2; maxLines = 4
        }
        val botSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, bots.map { it.name })
            setSelection((bots.indexOfFirst { it.id == (existing?.botId ?: preferredBotId) }).coerceAtLeast(0))
        }
        val mainCheck = CheckBox(this).apply { text = tr("مجموعة عامة: تستقبل كل الرسائل", "Main group: receive every SMS"); setTextColor(white); isChecked = existing?.isMain ?: false }
        val enabledCheck = CheckBox(this).apply { text = tr("المجموعة مفعّلة", "Group enabled"); setTextColor(white); isChecked = existing?.enabled ?: true }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(20), 0) }
        fun field(title: String, view: View) { box.addView(label(title, 12, muted, true)); box.addView(view, lp(bottom = 7)) }
        field(tr("اسم المجموعة", "Group name"), name); field(tr("رابط المجموعة", "Group link"), link)
        field(tr("Chat ID", "Chat ID"), chat); field(tr("البوت المسؤول", "Connected bot"), botSpinner)
        field(tr("الخدمة", "Service"), service); field(tr("أنماط المرسل", "Sender patterns"), patterns)
        box.addView(mainCheck); box.addView(enabledCheck)
        android.app.AlertDialog.Builder(this).setTitle(if (existing == null) tr("إضافة مجموعة", "Add group") else tr("تعديل المجموعة", "Edit group"))
            .setView(ScrollView(this).apply { addView(box) }).setNegativeButton(tr("إلغاء", "Cancel"), null)
            .setPositiveButton(tr("حفظ", "Save")) { _, _ ->
                val n = name.text.toString().trim(); val c = chat.text.toString().trim()
                if (n.isBlank() || c.isBlank()) { showHelp(tr("أدخل اسم المجموعة ورقم Chat ID.", "Enter the group name and Chat ID.")); return@setPositiveButton }
                val bot = bots[botSpinner.selectedItemPosition.coerceIn(0, bots.lastIndex)]
                val group = TelegramGroup(existing?.id ?: java.util.UUID.randomUUID().toString(), n,
                    link.text.toString().trim(), c, bot.id, service.text.toString().trim(),
                    patterns.text.toString().trim(), enabledCheck.isChecked, mainCheck.isChecked)
                val current = TelegramConfigStore.groups(this)
                val next = if (existing == null) current + group else current.map { if (it.id == group.id) group else it }
                TelegramConfigStore.save(this, bots, next)
                showPage(1)
            }.show()
    }

    private fun testTelegramConnection() {
        val bots = TelegramConfigStore.bots(this)
        val group = TelegramConfigStore.groups(this).firstOrNull { it.enabled }
        val bot = bots.firstOrNull { it.id == group?.botId }
        if (group == null || bot == null) {
            showHelp(tr("أضف بوتاً ومجموعة مفعّلة أولاً.", "Add a bot and an enabled group first.")); return
        }
        Thread {
            val outcome = try {
                val connection = java.net.URL("https://api.telegram.org/bot${bot.token}/sendMessage").openConnection() as java.net.HttpURLConnection
                try {
                    connection.requestMethod = "POST"; connection.connectTimeout = 15000; connection.readTimeout = 15000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    val payload = "chat_id=${java.net.URLEncoder.encode(group.chatId, "UTF-8")}&text=${java.net.URLEncoder.encode("اختبار اتصال من تطبيق المهندس فون · ${group.name}", "UTF-8")}"
                    connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    val json = org.json.JSONObject(response)
                    if (json.optBoolean("ok", false)) tr("نجح الاتصال بالمجموعة: ${group.name}", "Connected to group: ${group.name}")
                    else "Telegram HTTP $code: ${json.optString("description", "Unknown error")}"
                } finally { connection.disconnect() }
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            runOnUiThread { showHelp(outcome) }
        }.start()
    }

    private fun simsPage() {
        content.addView(sectionHeader(tr("مصدر الرسائل", "SMS SOURCE"), tr("حدد الشرائح التي يسمح لها بالتحويل", "Choose which SIM cards can forward messages")), lp(bottom = 10))
        val card = card()
        card.addView(label(tr("اختيار الشريحة", "SIM SELECTION"), 11, orange, true))
        card.addView(label(tr("استقبال الرسائل من", "RECEIVE SMS FROM"), 18, white, true), lp(top = 5))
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
        card.addView(simSpinner, lp(top = 12))
        content.addView(card, lp(bottom = 12))
        content.addView(actionRow("SIM 1", tr("الشريحة الأولى", "SIM card 1"), tr("تحديد رسائل الشريحة الأولى", "Forward messages from the first SIM"), null), lp(bottom = 8))
        content.addView(actionRow("SIM 2", tr("الشريحة الثانية", "SIM card 2"), tr("تحديد رسائل الشريحة الثانية", "Forward messages from the second SIM"), null), lp(bottom = 8))
        val note = card()
        note.addView(label(tr("معلومة مهمة", "IMPORTANT"), 11, orange, true))
        note.addView(label(tr("يعتمد تمييز الشريحة على معلومات شركة الاتصالات وإصدار Android والجهاز. قد لا يستطيع بعض الهواتف تحديد الشريحة بدقة.", "SIM identification depends on carrier information, Android version and device. Some phones may not expose the SIM slot reliably."), 12, muted, false), lp(top = 6))
        content.addView(note, lp(top = 4, bottom = 12))
    }

    private fun activityPage() {
        content.addView(sectionHeader(tr("مركز الرسائل", "MESSAGE CENTER"),
            tr("متابعة الرسائل الواردة ونتائج التحويل من هذا الجهاز", "Review incoming messages and forwarding results on this device")), lp(bottom = 12))
        val records = SmsHistoryStore.all(this)
        val sent = records.count { it.status == "sent" }
        val failed = records.count { it.status == "failed" }
        val pending = records.count { it.status == "sending" || it.status == "received" }
        val filtered = records.count { it.status.startsWith("filtered") || it.status == "disabled" }

        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stats.addView(metricCard("✉", tr("الإجمالي", "Total"), records.size.toString()),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        stats.addView(metricCard("✓", tr("ناجحة", "Sent"), sent.toString()),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
        stats.addView(metricCard("!", tr("تحتاج مراجعة", "Review"), (failed + pending).toString()),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        content.addView(stats, lp(bottom = 8))

        val summary = card()
        summary.addView(rowOf(label(tr("ملخص السجل المحلي", "LOCAL ACTIVITY SUMMARY"), 11, orange, true),
            label(tr("آخر 200 رسالة", "Latest 200 records"), 10, muted, false)))
        summary.addView(label(tr("تم استبعاد $filtered رسالة حسب الفلاتر أو لأن التحويل كان متوقفاً.", "$filtered records were filtered or received while forwarding was disabled."),
            12, muted, false), lp(top = 7))
        content.addView(summary, lp(bottom = 12))

        val search = edit(tr("ابحث بالمرسل أو نص الرسالة أو الشريحة...", "Search sender, message text or SIM..."), false)
        content.addView(search, lp(bottom = 8))
        val filterCard = card()
        filterCard.addView(label(tr("تصفية حسب حالة التحويل", "FILTER BY DELIVERY STATUS"), 10, muted, true))
        val filterOptions = listOf(tr("كل الرسائل", "All messages"), tr("تم التحويل", "Forwarded"),
            tr("فشل التحويل", "Failed"), tr("قيد المعالجة / مستلمة", "Pending / Received"),
            tr("مستبعدة / متوقفة", "Filtered / Disabled"))
        val filterSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, filterOptions)
            setSelection(0)
        }
        filterCard.addView(filterSpinner, lp(top = 5))
        content.addView(filterCard, lp(bottom = 10))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        var selectedFilter = 0
        val render: () -> Unit = {
            list.removeAllViews()
            val query = search.text?.toString()?.trim().orEmpty()
            val all = SmsHistoryStore.all(this).sortedByDescending { it.timestamp }
            val items = all.filter { item ->
                val matchesQuery = query.isBlank() || item.sender.contains(query, true) ||
                    item.body.contains(query, true) || item.simLabel.contains(query, true) ||
                    statusLabel(item.status).contains(query, true)
                val matchesStatus = when (selectedFilter) {
                    1 -> item.status == "sent"
                    2 -> item.status == "failed"
                    3 -> item.status == "sending" || item.status == "received"
                    4 -> item.status.startsWith("filtered") || item.status == "disabled"
                    else -> true
                }
                matchesQuery && matchesStatus
            }
            if (items.isEmpty()) {
                list.addView(card().apply { addView(label(tr("لا توجد رسائل ضمن هذا العرض.", "No messages match this view."), 13, muted, false)) })
            } else items.forEach { item ->
                val row = card()
                row.addView(rowOf(label(item.sender.ifBlank { tr("مرسل غير معروف", "Unknown sender") }, 14, white, true),
                    label(statusLabel(item.status), 11, statusColor(item.status), true)))
                row.addView(label(item.body.ifBlank { tr("لا يوجد نص للعرض", "No message text available") }, 13, white, false), lp(top = 9))
                val meta = "${item.simLabel.ifBlank { tr("شريحة غير محددة", "SIM unknown") }}  •  ${Date(item.timestamp).toLocaleString()}"
                row.addView(label(meta, 10, muted, false), lp(top = 8))
                list.addView(row, lp(bottom = 8))
            }
        }
        filterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedFilter = position
                render()
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        render()
        content.addView(secondaryButton(tr("تحديث السجل", "Refresh history")) { showPage(3) }, lp(top = 6))
        content.addView(secondaryButton(tr("مسح سجل الرسائل", "Clear message history")) {
            android.app.AlertDialog.Builder(this).setTitle(tr("مسح السجل؟", "Clear history?"))
                .setMessage(tr("سيتم حذف سجل الرسائل المحفوظ على هذا الهاتف فقط. لن تُحذف الرسائل الأصلية من تطبيق الرسائل أو Telegram.",
                    "Only the local history on this phone will be removed. Original SMS and Telegram messages will remain unchanged."))
                .setNegativeButton(tr("إلغاء", "Cancel"), null)
                .setPositiveButton(tr("مسح", "Clear")) { _, _ -> SmsHistoryStore.clear(this); showPage(3) }.show()
        }, lp(top = 8))
        content.addView(label(tr("الخصوصية: سجل الرسائل ومحتواها محفوظان على هذا الجهاز فقط ولا يتم رفعهما إلى لوحة الإدارة.",
            "Privacy: message history and content stay on this device and are not uploaded to the admin dashboard."), 11, muted, false), lp(top = 9, bottom = 12))
    }

    private fun statusLabel(status: String): String = when (status) {
        "sent" -> tr("تم التحويل", "Forwarded")
        "sending" -> tr("قيد الإرسال", "Sending")
        "failed" -> tr("فشل التحويل", "Failed")
        "disabled" -> tr("التحويل متوقف", "Forwarding disabled")
        "filtered_sim" -> tr("مستبعد حسب الشريحة", "Filtered by SIM")
        "filtered_sender" -> tr("مستبعد حسب المرسل", "Filtered by sender")
        "filtered_keyword" -> tr("مستبعد حسب المحتوى", "Filtered by content")
        else -> tr("مستلم", "Received")
    }

    private fun statusColor(status: String): Int = when (status) {
        "sent" -> Color.rgb(65, 190, 125)
        "failed" -> orange
        "sending" -> Color.rgb(80, 160, 230)
        else -> muted
    }
    private fun morePage() {
        content.addView(sectionHeader(tr("الإعدادات العامة", "GENERAL SETTINGS"), tr("تخصيص تجربة التطبيق", "Customize your app experience")), lp(bottom = 10))
        val lang = card()
        lang.addView(label(tr("لغة التطبيق", "APP LANGUAGE"), 11, orange, true))
        lang.addView(label(tr("اختر لغة الواجهة", "Choose interface language"), 18, white, true), lp(top = 5))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        langRow.addView(primaryButton("العربية") { setLanguage("ar") }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(5) })
        langRow.addView(secondaryButton("English") { setLanguage("en") }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(5) })
        lang.addView(langRow, lp(top = 10))
        content.addView(lang, lp(bottom = 12))
        val appearance = card()
        appearance.addView(label(tr("المظهر", "APPEARANCE"), 11, orange, true))
        appearance.addView(label(tr("اختر الوضع المناسب لك", "Choose your preferred appearance"), 18, white, true), lp(top = 5))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themeRow.addView(primaryButton(tr("ليلي", "Dark")) { setThemeMode(true) }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(5) })
        themeRow.addView(secondaryButton(tr("نهاري", "Light")) { setThemeMode(false) }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(5) })
        appearance.addView(themeRow, lp(top = 10))
        content.addView(appearance, lp(bottom = 12))
        content.addView(actionRow("ⓘ", tr("عن المهندس فون", "About Almohands Phone"), tr("هوية الشركة ومعلومات التطبيق", "Company identity and app information")) { showAbout() }, lp(bottom = 8))
        val backupCard = card()
        backupCard.addView(label(tr("النسخ الاحتياطي والاستعادة", "BACKUP & RESTORE"), 11, orange, true))
        backupCard.addView(label(tr("احتفظ بإعداداتك عند الانتقال إلى نسخة أو هاتف آخر", "Keep settings when moving to another version or phone"), 18, white, true), lp(top = 5))
        backupCard.addView(label(tr("يحفظ البوتات والمجموعات والفلاتر والتفضيلات وسجل الرسائل المحلي. يعاد تشفير رموز البوتات على الجهاز الجديد.", "Includes bots, groups, filters, preferences and local SMS history. Bot tokens are re-encrypted on the new device."), 12, muted, false), lp(top = 7))
        backupCard.addView(primaryButton(tr("إنشاء نسخة احتياطية الآن", "Create backup now")) { createBackupFile() }, lp(top = 11))
        backupCard.addView(secondaryButton(tr("استعادة من نسخة احتياطية", "Restore from backup")) { chooseBackupFile() }, lp(top = 7))
        backupCard.addView(label(tr("تنبيه: ملف النسخة يحتوي رموز البوتات. احفظه بأمان ولا تشاركه. الاستعادة تستبدل الإعدادات الحالية بعد تأكيدك.", "Warning: the backup contains bot tokens. Keep it private. Restoring replaces current settings after confirmation."), 10, muted, false), lp(top = 9))
        content.addView(backupCard, lp(bottom = 12))
        content.addView(actionRow("✉", tr("الدعم الفني والمشاكل", "Support & troubleshooting"), tr("أرسل مشكلتك للإدارة حتى إذا لم يكن الجهاز مرخصاً", "Contact support even if this device is not licensed")) { showPage(5) }, lp(bottom = 8))
        content.addView(actionRow("♧", tr("الخصوصية والأمان", "Privacy and security"), tr("تعرف على طريقة معالجة الرسائل", "Learn how messages are handled")) { showHelp(tr("تتم معالجة الرسائل على هاتفك ثم إرسالها إلى وجهات Telegram التي تضيفها. قد تتضمن الرسائل بيانات حساسة؛ أضف وجهات تثق بها فقط. لا تشارك BOT TOKEN مع أحد.", "Messages are processed on your phone and sent to the Telegram destinations you configure. SMS may contain sensitive data; only add trusted destinations. Never share your BOT TOKEN.")) }, lp(bottom = 8))
                content.addView(brandFooter(), lp(top = 12))
    }


    private fun supportPage() {
        content.addView(sectionHeader(tr("كيف نساعدك؟", "How can we help?"),
            tr("هذه الخدمة متاحة حتى للأجهزة غير المرخصة", "Available even when this device is not licensed")), lp(bottom = 10))
        val faqCard = card()
        faqCard.addView(label(tr("المشاكل المحتملة", "COMMON ISSUES"), 11, orange, true))
        val faqItems = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        faqCard.addView(faqItems, lp(top = 8))
        content.addView(faqCard, lp(bottom = 12))
        Thread {
            try {
                val items = SupportApi.faq(this@MainActivity)
                runOnUiThread {
                    faqItems.removeAllViews()
                    if (items.length() == 0) {
                        val defaults = listOf(
                            Pair(tr("الرسائل لا تصل إلى Telegram", "Messages are not reaching Telegram"), tr("تأكد من منح إذن استقبال SMS، وأن التحويل مفعّل، وأن البوت مضاف إلى المجموعة مع صلاحية إرسال الرسائل، ثم افحص اتصال الإنترنت.", "Check SMS permission, enable forwarding, ensure the bot is in the group with permission to send messages, and check internet access.")),
                            Pair(tr("البوت لا يرسل إلى المجموعة", "The bot cannot post to the group"), tr("تأكد من صحة BOT TOKEN وChat ID، وأن البوت لم يُحذف من المجموعة ولم يتم تقييد صلاحياته.", "Verify the BOT TOKEN and Chat ID, and make sure the bot is still in the group and can post.")),
                            Pair(tr("رسائل شريحة لا يتم تحويلها", "One SIM is not forwarding"), tr("افتح إعدادات الشرائح وتأكد من تفعيل الشريحة المطلوبة وعدم استبعادها من قواعد التوجيه.", "Open SIM settings and make sure the required SIM is enabled and not excluded by routing rules.")),
                            Pair(tr("يتوقف التحويل عند إغلاق التطبيق", "Forwarding stops when the app closes"), tr("اسمح للتطبيق بالعمل في الخلفية، وأوقف تحسين البطارية عنه، وتأكد من عدم تقييد بيانات الخلفية.", "Allow background activity, exclude the app from battery optimization, and allow background data.")),
                            Pair(tr("لا أستطيع إرسال طلب الدعم", "I cannot send a support request"), tr("تحقق من اتصال الإنترنت ثم أعد المحاولة. خدمة الدعم متاحة حتى إذا لم يكن الجهاز مرخصاً.", "Check your internet connection and retry. Support remains available even without a device license."))
                        )
                        defaults.forEach { (title, answer) ->
                            faqItems.addView(actionRow("?", title, answer) { showHelp(answer) }, lp(bottom = 7))
                        }
                    }
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        faqItems.addView(actionRow("?", item.optString("title"), item.optString("answer")) {
                            showHelp(item.optString("answer"))
                        }, lp(bottom = 7))
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { faqItems.addView(label(tr("تعذر تحميل الحلول الآن. يمكنك إرسال المشكلة مباشرة.", "Could not load solutions. You can still contact support."), 12, muted, false)) }
            }
        }.start()

        val form = card()
        form.addView(label(tr("أرسل مشكلة أخرى إلى الإدارة", "SEND AN ISSUE TO ADMINISTRATION"), 11, orange, true))
        val subject = EditText(this).apply {
            hint = tr("عنوان المشكلة (اختياري)", "Issue title (optional)")
            setTextColor(white)
            setHintTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(panel2, 12)
        }
        val message = EditText(this).apply {
            hint = tr("اشرح المشكلة بالتفصيل…", "Describe the issue…")
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            setTextColor(white)
            setHintTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(panel2, 12)
        }
        val notice = label("", 11, muted, false)
        val requests = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(subject, lp(top = 10, bottom = 8))
        form.addView(message, lp(bottom = 8))
        form.addView(primaryButton(tr("إرسال إلى الإدارة", "Send to administration")) {
            val issue = message.text.toString().trim()
            if (issue.length < 5) {
                notice.text = tr("اكتب تفاصيل المشكلة أولاً (5 أحرف على الأقل).", "Please describe the issue (at least 5 characters).")
            } else {
                notice.text = tr("جارٍ إرسال الطلب…", "Sending…")
                Thread {
                    try {
                        SupportApi.create(this@MainActivity, subject.text.toString(), issue)
                        runOnUiThread {
                            notice.text = tr("تم إرسال المشكلة. سيظهر رد الإدارة في قسم طلباتي أدناه.", "Issue sent. The administration reply will appear in My requests below.")
                            subject.text.clear()
                            message.text.clear()
                            loadMySupportReplies(requests)
                        }
                    } catch (e: Exception) {
                        runOnUiThread { notice.text = e.message ?: tr("تعذر الإرسال.", "Could not send.") }
                    }
                }.start()
            }
        }, lp(bottom = 8))
        form.addView(notice)
        content.addView(form, lp(bottom = 12))

        val requestsCard = card()
        requestsCard.addView(label(tr("طلباتي وردود الإدارة", "MY REQUESTS & REPLIES"), 11, orange, true))
        requestsCard.addView(requests, lp(top = 8))
        content.addView(requestsCard)
        loadMySupportReplies(requests)
    }

    private fun loadMySupportReplies(target: LinearLayout) {
        Thread {
            try {
                val tickets = SupportApi.list(this@MainActivity)
                runOnUiThread {
                    target.removeAllViews()
                    if (tickets.length() == 0) target.addView(label(tr("لا توجد طلبات سابقة.", "No previous requests."), 12, muted, false))
                    for (i in 0 until tickets.length()) {
                        val ticket = tickets.getJSONObject(i)
                        val item = card()
                        item.addView(label(ticket.optString("subject") + " • " + ticket.optString("status"), 13, white, true))
                        item.addView(label(ticket.optString("message"), 12, muted, false), lp(top = 5))
                        val replies = ticket.optJSONArray("replies") ?: JSONArray()
                        for (j in 0 until replies.length()) {
                            val reply = replies.getJSONObject(j)
                            if (reply.optString("sender_role") == "admin") {
                                item.addView(label(tr("رد الإدارة: ", "Admin reply: ") + reply.optString("message"), 12, orange, false), lp(top = 7))
                            }
                        }
                        target.addView(item, lp(bottom = 8))
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { target.addView(label(tr("تعذر تحديث الطلبات الآن.", "Could not refresh requests now."), 12, muted, false)) }
            }
        }.start()
    }

    private var backupPayload: String? = null
    private var pendingRestore: JSONObject? = null

    private fun createBackupFile() {
        try {
            val root = JSONObject().put("format", "almohands-phone-backup").put("version", 1).put("createdAt", System.currentTimeMillis())
            val settings = JSONObject()
            prefs.all.forEach { (key, value) ->
                if (key == "telegram_config_v2") return@forEach
                when (value) {
                    is String -> settings.put(key, JSONObject().put("type", "string").put("value", value))
                    is Boolean -> settings.put(key, JSONObject().put("type", "boolean").put("value", value))
                    is Int -> settings.put(key, JSONObject().put("type", "int").put("value", value))
                    is Long -> settings.put(key, JSONObject().put("type", "long").put("value", value))
                    is Float -> settings.put(key, JSONObject().put("type", "float").put("value", value.toDouble()))
                    is Set<*> -> settings.put(key, JSONObject().put("type", "strings").put("value", JSONArray(value.filterIsInstance<String>())))
                }
            }
            root.put("settings", settings)
            val bots = JSONArray()
            TelegramConfigStore.bots(this).forEach { b -> bots.put(JSONObject().put("id", b.id).put("name", b.name).put("token", b.token)) }
            val groups = JSONArray()
            TelegramConfigStore.groups(this).forEach { g ->
                groups.put(JSONObject().put("id", g.id).put("name", g.name).put("link", g.link).put("chatId", g.chatId)
                    .put("botId", g.botId).put("service", g.service).put("patterns", g.patterns)
                    .put("enabled", g.enabled).put("isMain", g.isMain))
            }
            root.put("bots", bots).put("groups", groups)
            backupPayload = root.toString(2)
            val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                type = BACKUP_MIME
                putExtra(android.content.Intent.EXTRA_TITLE, "almohands-phone-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json")
            }
            startActivityForResult(intent, BACKUP_CREATE_REQUEST)
        } catch (e: Exception) {
            Toast.makeText(this, tr("تعذر تجهيز النسخة: ", "Could not prepare backup: ") + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseBackupFile() {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json"))
        }
        startActivityForResult(intent, BACKUP_RESTORE_REQUEST)
    }

    @Deprecated("Deprecated for compatibility with older Android versions")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == BACKUP_CREATE_REQUEST) {
            try {
                val payload = backupPayload ?: return
                contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    ?: throw IllegalStateException("Cannot open backup destination")
                backupPayload = null
                Toast.makeText(this, tr("تم إنشاء النسخة الاحتياطية بنجاح", "Backup created successfully"), Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, tr("فشل حفظ النسخة: ", "Backup save failed: ") + (e.message ?: ""), Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == BACKUP_RESTORE_REQUEST) {
            try {
                val raw = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?: throw IllegalStateException("Cannot read selected file")
                val parsed = JSONObject(raw)
                if (parsed.optString("format") != "almohands-phone-backup" || parsed.optInt("version") != 1)
                    throw IllegalArgumentException(tr("هذا ليس ملف نسخة احتياطية معتمداً.", "Unsupported backup file."))
                pendingRestore = parsed
                android.app.AlertDialog.Builder(this)
                    .setTitle(tr("تأكيد الاستعادة", "Confirm restore"))
                    .setMessage(tr("سيتم استبدال الإعدادات الحالية بالنسخة المختارة، بما فيها البوتات والمجموعات والفلاتر والسجل. هل تريد المتابعة؟", "Current settings will be replaced by the selected backup, including bots, groups, filters and history. Continue?"))
                    .setNegativeButton(tr("إلغاء", "Cancel"), null)
                    .setPositiveButton(tr("استعادة", "Restore")) { _, _ ->
                        pendingRestore?.let { restoreBackup(it) }
                        pendingRestore = null
                    }.show()
            } catch (e: Exception) {
                Toast.makeText(this, tr("تعذر قراءة النسخة: ", "Could not read backup: ") + (e.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreBackup(root: JSONObject) {
        try {
            val settings = root.getJSONObject("settings")
            val botsArray = root.optJSONArray("bots") ?: JSONArray()
            val groupsArray = root.optJSONArray("groups") ?: JSONArray()
            val bots = (0 until botsArray.length()).map { i ->
                val b = botsArray.getJSONObject(i)
                TelegramBot(b.optString("id"), b.optString("name"), b.optString("token"))
            }
            val groups = (0 until groupsArray.length()).map { i ->
                val g = groupsArray.getJSONObject(i)
                TelegramGroup(g.optString("id"), g.optString("name"), g.optString("link"), g.optString("chatId"),
                    g.optString("botId"), g.optString("service"), g.optString("patterns"),
                    g.optBoolean("enabled", true), g.optBoolean("isMain", false))
            }
            val editor = prefs.edit().clear()
            settings.keys().forEach { key ->
                val entry = settings.getJSONObject(key)
                val value = entry.opt("value")
                when (entry.optString("type")) {
                    "string" -> editor.putString(key, value as? String ?: "")
                    "boolean" -> editor.putBoolean(key, value as? Boolean ?: false)
                    "int" -> editor.putInt(key, (value as? Number)?.toInt() ?: 0)
                    "long" -> editor.putLong(key, (value as? Number)?.toLong() ?: 0L)
                    "float" -> editor.putFloat(key, (value as? Number)?.toFloat() ?: 0f)
                    "strings" -> {
                        val arr = entry.optJSONArray("value") ?: JSONArray()
                        editor.putStringSet(key, (0 until arr.length()).map { arr.optString(it) }.toSet())
                    }
                }
            }
            editor.putBoolean("enabled", false)
            if (!editor.commit()) throw IllegalStateException("Could not save preferences")
            TelegramConfigStore.save(this, bots, groups)
            Toast.makeText(this, tr("تمت الاستعادة. راجع الصلاحيات ثم شغّل التحويل يدوياً.", "Backup restored. Review permissions, then enable forwarding manually."), Toast.LENGTH_LONG).show()
            buildShell()
            showPage(4)
        } catch (e: Exception) {
            Toast.makeText(this, tr("فشلت الاستعادة: ", "Restore failed: ") + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshLicenseStatus() {
        Thread {
            try {
                val license = LicenseApi.check(this@MainActivity)
                runOnUiThread {
                    if (license.status == "expired") {
                        prefs.edit().putBoolean("enabled", false).apply()
                        if (page == 0) {
                            showPage(0)
                            showActivationDialog()
                        }
                    } else if (license.status == "not_started" && prefs.getBoolean("enabled", false)) {
                        prefs.edit().putBoolean("enabled", false).apply()
                        if (page == 0) showPage(0)
                    }
                }
            } catch (_: Exception) {
                // Fail closed in TelegramForwardWorker before any SMS is sent.
            }
        }.start()
    }

    private fun showActivationDialog() {
        val input = EditText(this).apply {
            hint = tr("أدخل رمز التفعيل", "Enter activation code")
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(tr("تفعيل اشتراك المهندس فون", "Activate Almohands subscription"))
            .setMessage(tr("لم يتم تفعيل اشتراكك. للتواصل: 778928872", "Your free trial has ended or your subscription is inactive. Contact: 778928872"))
            .setView(input)
            .setNegativeButton(tr("إغلاق", "Close"), null)
            .setPositiveButton(tr("تفعيل", "Activate"), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (code.isBlank()) {
                    input.error = tr("أدخل رمز التفعيل", "Enter the activation code")
                    return@setOnClickListener
                }
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                Thread {
                    try {
                        LicenseApi.activate(this@MainActivity, code)
                        runOnUiThread {
                            dialog.dismiss()
                            Toast.makeText(this@MainActivity, tr("تم تفعيل الاشتراك. يمكنك تشغيل الخدمة الآن.", "Subscription activated. You can now start the service."), Toast.LENGTH_LONG).show()
                            refreshLicenseStatus()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            Toast.makeText(this@MainActivity, error.message ?: tr("تعذر تفعيل الرمز", "Could not activate the code"), Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }
        dialog.show()
    }


        private fun saveDestinations() {
        val raw = tokenInput.text.toString().trim()
        val invalid = raw.lineSequence().filter { it.isNotBlank() }.any {
            val parts = it.split("|", limit = 2)
            parts.size != 2 || parts.any { p -> p.isBlank() }
        }
        if (invalid) {
            Toast.makeText(this, tr("تحقق من الصيغة: BOT_TOKEN|CHAT_ID", "Check format: BOT_TOKEN|CHAT_ID"), Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("telegram_accounts", raw).apply()
        Toast.makeText(this, tr("تم حفظ الوجهات", "Destinations saved"), Toast.LENGTH_SHORT).show()
        showPage(1)
    }

    private fun saveSenderFilter() {
        val entries = senderInput.text.toString()
            .split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (entries.isEmpty()) {
            Toast.makeText(this, tr("أدخل رقماً أو اسماً واحداً على الأقل، أو أوقف الفلترة.", "Enter at least one sender, or disable filtering."), Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("allowed_senders", entries.joinToString(",")).apply()
        Toast.makeText(this, tr("تم حفظ قائمة المرسلين", "Sender list saved"), Toast.LENGTH_SHORT).show()
    }

    private fun setThemeMode(dark: Boolean) {
        isDark = dark
        prefs.edit().putBoolean("dark_mode", dark).apply()
        buildShell()
        showPage(4)
    }

    private fun setLanguage(value: String) {
        language = value
        prefs.edit().putString("language", value).apply()
        buildShell()
        showPage(4)
    }

    private fun destinationCount() = TelegramConfigStore.groups(this).count { it.enabled }

    private fun showHelp(message: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle(tr("مساعدة المهندس فون", "Almohands Help"))
            .setMessage(message)
            .setPositiveButton(tr("حسناً", "OK"), null)
            .show()
    }

    private fun showAbout() {
        val message = tr("المهندس فون – تحويل الرسائل\nإصدار تجريبي\n\nتطبيق مستقل لتحويل رسائل SMS إلى Telegram مباشرة من هاتفك.\n\nيلزم رمز تفعيل قبل بدء الخدمة.\n\nالموقع: almohandsphone", "Almohands Phone – SMS Forwarder\nPreview build\n\nAn independent app that forwards SMS to Telegram directly from your phone.\n\nAn activation code is required before the service can start.")
        showHelp(message)
    }

    private fun metricCard(number: String, title: String, subtitle: String): View {
        val c = card()
        c.addView(label(number, 12, orange, true))
        c.addView(label(title, 16, white, true), lp(top = 7))
        c.addView(label(subtitle, 10, muted, false), lp(top = 4))
        return c
    }

    private fun actionRow(icon: String, title: String, subtitle: String, action: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = rounded(panel, 18).apply { setStroke(dp(1), if (isDark) Color.rgb(42, 51, 66) else Color.rgb(225, 229, 235)) }
            if (action != null) setOnClickListener { action() }
        }
        val badge = TextView(this).apply {
            text = icon
            gravity = Gravity.CENTER
            textSize = 18f
            setTextColor(orange)
            background = rounded(if (isDark) Color.rgb(20, 66, 101) else Color.rgb(220, 240, 255), 14)
        }
        row.addView(badge, LinearLayout.LayoutParams(dp(43), dp(43)))
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        textCol.addView(label(title, 14, white, true))
        textCol.addView(label(subtitle, 11, muted, false), lp(top = 3))
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label(if (ar) "‹" else "›", 22, muted, true))
        return row
    }

    private fun brandFooter(): View {
        val c = card()
        c.gravity = Gravity.CENTER
        c.addView(label("ALMOHANDS PHONE", 12, orange, true).apply { gravity = Gravity.CENTER })
        c.addView(label(tr("تقنية أقرب إليك • صنع لخدمتك", "Technology closer to you • Made to serve"), 11, muted, false).apply { gravity = Gravity.CENTER }, lp(top = 5))
        c.addView(label(tr("يلزم رمز تفعيل قبل تشغيل الخدمة، ولا توجد إعلانات داخل التطبيق.", "Activation is required before using the service; no in-app ads."), 10, muted, false).apply { gravity = Gravity.CENTER }, lp(top = 5))
        return c
    }

    private fun sectionHeader(title: String, subtitle: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title, 10, gold, true))
        addView(label(subtitle, 19, white, true), lp(top = 6))
    }

    private fun card(highlight: Boolean = false) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = if (highlight) GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(if (isDark) Color.rgb(20, 69, 111) else Color.rgb(222, 241, 255), if (isDark) Color.rgb(16, 27, 45) else Color.WHITE)).apply {
                cornerRadius = dp(25).toFloat()
                setStroke(dp(1), if (isDark) Color.rgb(48, 113, 164) else Color.rgb(185, 219, 246))
            } else rounded(panel, 23).apply { setStroke(dp(1), if (isDark) Color.rgb(35, 55, 81) else Color.rgb(218, 229, 242)) }
        elevation = dp(2).toFloat()
    }

    private fun edit(hintText: String, multi: Boolean) = EditText(this).apply {
        hint = hintText
        setHintTextColor(if (isDark) Color.rgb(120, 132, 150) else Color.rgb(125, 135, 148))
        setTextColor(white)
        textSize = 13f
        setPadding(dp(13), dp(12), dp(13), dp(12))
        background = rounded(if (isDark) Color.rgb(9, 18, 32) else Color.WHITE, 15).apply { setStroke(dp(1), if (isDark) Color.rgb(46, 70, 101) else Color.rgb(204, 219, 238)) }
        inputType = if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_CLASS_TEXT
        if (!multi) setSingleLine(true)
        gravity = if (multi) Gravity.TOP or (if (ar) Gravity.RIGHT else Gravity.LEFT) else Gravity.CENTER_VERTICAL or (if (ar) Gravity.RIGHT else Gravity.LEFT)
    }

    private fun primaryButton(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        setTextColor(Color.rgb(5, 20, 39))
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(orange, Color.rgb(91, 151, 255))).apply { cornerRadius = dp(15).toFloat() }
        setOnClickListener { action() }
    }

    private fun secondaryButton(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        setTextColor(white)
        background = rounded(panel2, 15).apply { setStroke(dp(1), if (isDark) Color.rgb(48, 77, 111) else Color.rgb(204, 220, 239)) }
        setOnClickListener { action() }
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = if (ar) Gravity.RIGHT else Gravity.LEFT
        textDirection = if (ar) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
    }

    private fun rowOf(a: View, b: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(a, LinearLayout.LayoutParams(0, -2, 1f))
        addView(b)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun roundedTop(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadii = floatArrayOf(dp(radius).toFloat(), dp(radius).toFloat(), dp(radius).toFloat(), dp(radius).toFloat(), 0f, 0f, 0f, 0f)
    }

    private fun lp(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun requestPermissionsIfNeeded() {
        val required = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_PHONE_STATE)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (required.isNotEmpty()) ActivityCompat.requestPermissions(this, required.toTypedArray(), 100)
    }
}
