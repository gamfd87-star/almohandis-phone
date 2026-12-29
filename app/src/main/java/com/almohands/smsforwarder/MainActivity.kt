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

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forwarder", Context.MODE_PRIVATE) }
    private var isDark = true
    private val orange = Color.rgb(245, 126, 32)
    private val bg get() = if (isDark) Color.rgb(12, 16, 24) else Color.rgb(246, 247, 249)
    private val panel get() = if (isDark) Color.rgb(23, 29, 40) else Color.WHITE
    private val panel2 get() = if (isDark) Color.rgb(31, 39, 52) else Color.rgb(232, 236, 241)
    private val white get() = if (isDark) Color.WHITE else Color.rgb(29, 36, 46)
    private val muted get() = if (isDark) Color.rgb(160, 171, 188) else Color.rgb(100, 110, 124)
    private var page = 0
    private lateinit var content: LinearLayout
    private lateinit var pageTitle: TextView
    private lateinit var language: String
    private lateinit var status: TextView
    private lateinit var masterSwitch: Switch
    private lateinit var tokenInput: EditText
    private lateinit var senderInput: EditText
    private lateinit var keywordInput: EditText
    private lateinit var simSpinner: Spinner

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
        window.navigationBarColor = bg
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
            setPadding(dp(20), dp(14), dp(20), dp(12))
        }
        val mark = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "المهندس فون لخدمات الاتصالات – تحويل الرسائل"
        }
        header.addView(mark, LinearLayout.LayoutParams(dp(58), dp(58)))
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(11), 0, dp(8), 0) }
        brand.addView(label("المهندس فون", 18, white, true))
        brand.addView(label(tr("حلول اتصالات بذكاء", "SMART TELECOM SOLUTIONS"), 10, muted, true))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val languageButton = TextView(this).apply {
            text = if (ar) "EN" else "ع"
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(orange)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = rounded(panel2, 30)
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
            textSize = 19f
            setTextColor(orange)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(panel2, 30)
            setOnClickListener {
                isDark = !isDark
                prefs.edit().putBoolean("dark_mode", isDark).apply()
                buildShell()
                showPage(page)
            }
        }
        header.addView(themeButton, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(8) })
        header.background = rounded(panel, 22)
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(12), dp(16), dp(8))
        })

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(12))
        }
        pageTitle = label("", 23, white, true)
        titleWrap.addView(pageTitle)
        titleWrap.addView(label(tr("إدارة تحويل الرسائل النصية", "SMS forwarding management"), 12, muted, false), lp(top = 3))
        root.addView(titleWrap)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(8), dp(5), dp(10))
            background = roundedTop(panel, 20)
        }
        val navs = listOf(
            Pair("⌂", tr("الرئيسية", "Home")),
            Pair("◎", tr("الوجهات", "Destinations")),
            Pair("▣", tr("الشرائح", "SIMs")),
            Pair("≡", tr("السجل", "Activity")),
            Pair("⚙", tr("المزيد", "More"))
        )
        navs.forEachIndexed { index, item ->
            val selected = index == page
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(7), dp(4), dp(6))
                if (selected) background = rounded(panel2, 14)
                setOnClickListener { showPage(index) }
            }
            tab.addView(label(item.first, 21, if (selected) orange else muted, true).apply { gravity = Gravity.CENTER })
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
            3 -> tr("سجل النشاط", "Activity log")
            else -> tr("مركز المهندس فون", "Almohands Center")
        }
        content.removeAllViews()
        when (index) {
            0 -> homePage()
            1 -> destinationsPage()
            2 -> simsPage()
            3 -> activityPage()
            else -> morePage()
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
                if (selected) background = rounded(panel2, 14)
                setOnClickListener { showPage(i) }
            }
            tab.addView(label(glyphs[i], 21, if (selected) orange else muted, true).apply { gravity = Gravity.CENTER })
            tab.addView(label(item, 10, if (selected) orange else muted, selected).apply { gravity = Gravity.CENTER }, lp(top = 2))
            nav.addView(tab, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun homePage() {
        val active = prefs.getBoolean("enabled", false)
        val hero = card(true)
        hero.addView(rowOf(label("ALMOHANDS  /  SMART MESSAGING", 10, orange, true),
            label(if (active) tr("● الخدمة نشطة", "● SERVICE ON") else tr("● الخدمة متوقفة", "● SERVICE OFF"), 11, if (active) Color.rgb(92, 214, 145) else orange, true)))
        hero.addView(label(tr("مرحباً بك في", "WELCOME TO"), 12, muted, true), lp(top = 20))
        hero.addView(label(tr("المهندس فون", "ALMOHANDS PHONE"), 29, white, true), lp(top = 2))
        hero.addView(label(tr("مركزك الذكي لإدارة الرسائل النصية وتحويلها إلى Telegram بكل سهولة.", "Your smart center for managing SMS and forwarding them to Telegram."), 13, muted, false), lp(top = 7, bottom = 16))
        masterSwitch = Switch(this).apply {
            text = tr("تشغيل تحويل الرسائل تلقائياً", "Enable automatic SMS forwarding")
            textSize = 14f; setTextColor(white); isChecked = active
            thumbTintList = android.content.res.ColorStateList.valueOf(white); trackTintList = android.content.res.ColorStateList.valueOf(orange)
            setOnCheckedChangeListener { _, checked ->
                if (!checked) { prefs.edit().putBoolean("enabled", false).apply(); showPage(0); return@setOnCheckedChangeListener }
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) {
                    isChecked = false; requestPermissionsIfNeeded()
                    Toast.makeText(this@MainActivity, tr("اسمح للتطبيق باستقبال الرسائل أولاً.", "Allow SMS permission first."), Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
                val has = TelegramConfigStore.hasConfiguredDestination(this@MainActivity)
                if (!has) { isChecked = false; Toast.makeText(this@MainActivity, tr("أضف وجهة Telegram أولاً", "Add a Telegram destination first"), Toast.LENGTH_LONG).show(); return@setOnCheckedChangeListener }
                prefs.edit().putBoolean("enabled", true).apply()
                Toast.makeText(this@MainActivity, tr("تم تشغيل خدمة التحويل", "Forwarding service started"), Toast.LENGTH_SHORT).show()
                showPage(0)
            }
        }
        hero.addView(masterSwitch)
        content.addView(hero, lp(bottom = 14))
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stats.addView(metricCard("01", tr("وجهات Telegram", "Telegram destinations"), destinationCount().toString() + tr(" محفوظة", " saved")), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        stats.addView(metricCard("02", tr("حالة التحويل", "Forwarding status"), if (prefs.getString("last_forward_error", null).isNullOrBlank()) tr("جاهز", "Ready") else tr("يحتاج فحصاً", "Needs attention")), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        content.addView(stats, lp(bottom = 14))
        content.addView(sectionHeader(tr("إدارة التطبيق", "APP MANAGEMENT"), tr("كل الإعدادات في مكان واحد", "Everything in one place")), lp(bottom = 10))
        content.addView(actionRow("◎", tr("وجهات Telegram", "Telegram destinations"), tr("إدارة البوتات ومعرّفات المجموعات", "Manage bots and group IDs")) { showPage(1) }, lp(bottom = 8))
        content.addView(actionRow("▣", tr("مصادر الرسائل والشرائح", "SMS sources and SIMs"), tr("تحديد الشريحة والمرسلين المسموحين", "Choose SIMs and allowed senders")) { showPage(2) }, lp(bottom = 8))
        content.addView(actionRow("≡", tr("سجل النشاط", "Activity history"), tr("متابعة إعدادات الخدمة", "Review service status")) { showPage(3) }, lp(bottom = 8))
        content.addView(brandFooter(), lp(top = 8, bottom = 12))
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
        content.addView(sectionHeader(tr("إدارة Telegram", "TELEGRAM MANAGEMENT"), tr("أضف البوتات والمجموعات واربطها بسهولة", "Manage bots and groups without line formats")), lp(bottom = 10))
        val intro = card()
        intro.addView(label(tr("إدارة البوتات والمجموعات", "BOTS & GROUPS"), 11, orange, true))
        intro.addView(label(tr("كل معلومة في خانة مستقلة", "Separate fields for every setting"), 19, white, true), lp(top = 5))
        intro.addView(label(tr("أضف البوت مرة واحدة، ثم اربطه بعدة مجموعات. يمكن إرسال الرسالة إلى المجموعة العامة ومجموعة الخدمة معاً.", "Add a bot once and link it to multiple groups. A message can go to the main group and matching service groups."), 12, muted, false), lp(top = 6))
        content.addView(intro, lp(bottom = 12))

        val botCard = card()
        botCard.addView(label(tr("البوتات المحفوظة", "SAVED BOTS"), 11, orange, true))
        val bots = TelegramConfigStore.bots(this)
        if (bots.isEmpty()) botCard.addView(label(tr("لم تضف أي بوت بعد.", "No bots added yet."), 13, muted, false), lp(top = 8))
        bots.forEach { bot ->
            botCard.addView(actionRow("🤖", bot.name.ifBlank { "Telegram Bot" }, tr("رمز محفوظ ومشفّر على الجهاز", "Token encrypted on this device")) {
                showBotDialog(bot)
            }, lp(top = 8))
            botCard.addView(secondaryButton(tr("حذف البوت", "Delete bot") + " · " + bot.name) {
                val linked = TelegramConfigStore.groups(this).any { it.botId == bot.id }
                if (linked) showHelp(tr("لا يمكن حذف هذا البوت قبل حذف المجموعات المرتبطة به أو ربطها ببوت آخر.", "Delete or reassign its linked groups before removing this bot."))
                else {
                    TelegramConfigStore.save(this, TelegramConfigStore.bots(this).filterNot { it.id == bot.id }, TelegramConfigStore.groups(this))
                    showPage(1)
                }
            }, lp(top = 5))
        }
        botCard.addView(primaryButton(tr("+ إضافة بوت جديد", "+ Add bot")) { showBotDialog(null) }, lp(top = 12))
        content.addView(botCard, lp(bottom = 12))

        val groupCard = card()
        groupCard.addView(label(tr("مجموعات Telegram", "TELEGRAM GROUPS"), 11, orange, true))
        val groups = TelegramConfigStore.groups(this)
        if (groups.isEmpty()) groupCard.addView(label(tr("لم تضف أي مجموعة بعد.", "No groups added yet."), 13, muted, false), lp(top = 8))
        groups.forEach { group ->
            val statusText = (if (group.isMain) tr("رئيسية", "MAIN") else group.service.ifBlank { tr("خدمة", "SERVICE") }) +
                (if (group.enabled) " · " + tr("مفعّلة", "ON") else " · " + tr("متوقفة", "OFF"))
            groupCard.addView(actionRow(if (group.isMain) "⌂" else "◎", group.name, statusText) {
                showGroupDialog(group)
            }, lp(top = 8))
            groupCard.addView(secondaryButton(tr("حذف المجموعة", "Delete group") + " · " + group.name) {
                TelegramConfigStore.save(this, TelegramConfigStore.bots(this), TelegramConfigStore.groups(this).filterNot { it.id == group.id })
                showPage(1)
            }, lp(top = 5))
        }
        groupCard.addView(primaryButton(tr("+ إضافة مجموعة جديدة", "+ Add group")) { showGroupDialog(null) }, lp(top = 12))
        groupCard.addView(secondaryButton(tr("اختبار اتصال البوت والمجموعة", "Test bot and group connection")) { testTelegramConnection() }, lp(top = 8))
        content.addView(groupCard, lp(bottom = 12))

        val filterCard = card()
        filterCard.addView(label(tr("فلترة المرسلين", "SENDER FILTER"), 11, orange, true))
        filterCard.addView(label(tr("اختر بين تحويل الكل أو جهات محددة", "Choose all messages or selected senders"), 18, white, true), lp(top = 5))
        filterCard.addView(label(tr("الوضع الافتراضي يحوّل جميع الرسائل. فعّل الفلترة فقط إذا أردت استقبال رسائل أرقام أو أسماء محددة.", "All messages are forwarded by default. Enable filtering only for selected senders."), 12, muted, false), lp(top = 6))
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
        filterCard.addView(secondaryButton(tr("تحويل جميع الرسائل", "Forward all messages")) {
            prefs.edit().putBoolean("sender_filter_enabled", false).apply()
            senderSwitch.isChecked = false
        }, lp(top = 8))
        content.addView(filterCard, lp(bottom = 12))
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

    private fun showGroupDialog(existing: TelegramGroup?) {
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
            setSelection((bots.indexOfFirst { it.id == existing?.botId }).coerceAtLeast(0))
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
        content.addView(sectionHeader(tr("مراقبة الخدمة", "SERVICE MONITORING"), tr("مركز متابعة الرسائل والتحويلات", "Monitor messages and forwarding")), lp(bottom = 10))
        val card = card()
        card.addView(label(tr("سجل الرسائل", "MESSAGE ACTIVITY"), 11, orange, true))
        val receivedAt = prefs.getLong("last_sms_received_at", 0L)
        val sentAt = prefs.getLong("last_forward_success_at", 0L)
        val lastSender = prefs.getString("last_sms_sender", "—").orEmpty()
        val lastError = prefs.getString("last_forward_error", null)
        card.addView(label(tr("آخر رسالة SMS مستلمة: ", "Last SMS received: ") + if (receivedAt > 0L) Date(receivedAt).toString() else tr("لا يوجد", "None"), 13, white, true), lp(top = 9))
        card.addView(label(tr("رقم المرسل: ", "Sender: ") + lastSender, 12, muted, false), lp(top = 5))
        card.addView(label(tr("آخر تحويل ناجح: ", "Last successful forward: ") + if (sentAt > 0L) Date(sentAt).toString() else tr("لا يوجد", "None"), 12, muted, false), lp(top = 5))
        card.addView(label(tr("نتيجة Telegram: ", "Telegram result: ") + (lastError ?: tr("لا توجد أخطاء مسجلة", "No recorded errors")), 12, if (lastError.isNullOrBlank()) muted else orange, false), lp(top = 7))
        card.addView(label(tr("إذا استلم الهاتف الرسالة ولم تصل إلى المجموعة، راجع نتيجة Telegram أعلاه ثم استخدم زر اختبار اتصال البوت في صفحة الوجهات.", "If the phone received the SMS but the group did not, check the Telegram result above and use Test Telegram bot connection on the Destinations page."), 11, muted, false), lp(top = 7))
        content.addView(card, lp(bottom = 12))
        content.addView(actionRow("↻", tr("تحديث العرض", "Refresh view"), tr("إعادة تحميل حالة الإعدادات", "Reload current settings")) { showPage(3) })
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
        content.addView(actionRow("♧", tr("الخصوصية والأمان", "Privacy and security"), tr("تعرف على طريقة معالجة الرسائل", "Learn how messages are handled")) { showHelp(tr("تتم معالجة الرسائل على هاتفك ثم إرسالها إلى وجهات Telegram التي تضيفها. قد تتضمن الرسائل بيانات حساسة؛ أضف وجهات تثق بها فقط. لا تشارك BOT TOKEN مع أحد.", "Messages are processed on your phone and sent to the Telegram destinations you configure. SMS may contain sensitive data; only add trusted destinations. Never share your BOT TOKEN.")) }, lp(bottom = 8))
                content.addView(brandFooter(), lp(top = 12))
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


    private fun testTelegramConnection() {
        val first = prefs.getString("telegram_accounts", "").orEmpty().lineSequence()
            .map { it.trim() }.firstOrNull { it.contains("|") }
        if (first == null) {
            Toast.makeText(this, tr("احفظ وجهة البوت أولاً", "Save a Telegram destination first"), Toast.LENGTH_LONG).show()
            return
        }
        val parts = first.split("|", limit = 2)
        val token = parts[0].trim()
        val chatId = parts[1].trim()
        Thread {
            val outcome = try {
                val connection = java.net.URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as java.net.HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 15000
                    connection.readTimeout = 15000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    val payload = "chat_id=${java.net.URLEncoder.encode(chatId, "UTF-8")}&text=${java.net.URLEncoder.encode("اختبار اتصال من تطبيق المهندس فون", "UTF-8")}"
                    connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    val json = org.json.JSONObject(response)
                    if (json.optBoolean("ok", false)) "OK"
                    else "Telegram: HTTP $code – ${json.optString("description", "Unknown error")}"
                } finally { connection.disconnect() }
            } catch (error: Exception) {
                "Connection error: ${error.message ?: error.javaClass.simpleName}"
            }
            runOnUiThread {
                if (outcome == "OK") {
                    prefs.edit().remove("last_forward_error").apply()
                    Toast.makeText(this, tr("نجح الاختبار. تحقق من وصول رسالة الاختبار إلى المجموعة.", "Test accepted. Check the group for the test message."), Toast.LENGTH_LONG).show()
                } else {
                    prefs.edit().putString("last_forward_error", outcome).apply()
                    Toast.makeText(this, outcome, Toast.LENGTH_LONG).show()
                    if (page == 3) showPage(3)
                }
            }
        }.start()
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
            background = rounded(if (isDark) Color.rgb(52, 39, 27) else Color.rgb(255, 239, 222), 12)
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
        addView(label(title, 11, orange, true))
        addView(label(subtitle, 18, white, true), lp(top = 5))
    }

    private fun card(highlight: Boolean = false) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = if (highlight) GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(if (isDark) Color.rgb(56, 39, 27) else Color.rgb(255, 247, 237), if (isDark) Color.rgb(25, 31, 43) else Color.WHITE)).apply {
                cornerRadius = dp(21).toFloat()
                setStroke(dp(1), if (isDark) Color.rgb(111, 70, 37) else Color.rgb(245, 190, 145))
            } else rounded(panel, 22).apply { setStroke(dp(1), if (isDark) Color.rgb(42, 51, 66) else Color.rgb(225, 229, 235)) }
    }

    private fun edit(hintText: String, multi: Boolean) = EditText(this).apply {
        hint = hintText
        setHintTextColor(if (isDark) Color.rgb(120, 132, 150) else Color.rgb(125, 135, 148))
        setTextColor(white)
        textSize = 13f
        setPadding(dp(13), dp(12), dp(13), dp(12))
        background = rounded(if (isDark) Color.rgb(13, 18, 27) else Color.WHITE, 12).apply { setStroke(dp(1), if (isDark) Color.rgb(55, 65, 82) else Color.rgb(210, 216, 224)) }
        inputType = if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_CLASS_TEXT
        if (!multi) setSingleLine(true)
        gravity = if (multi) Gravity.TOP or (if (ar) Gravity.RIGHT else Gravity.LEFT) else Gravity.CENTER_VERTICAL or (if (ar) Gravity.RIGHT else Gravity.LEFT)
    }

    private fun primaryButton(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        setTextColor(Color.BLACK)
        background = rounded(orange, 13)
        setOnClickListener { action() }
    }

    private fun secondaryButton(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        setTextColor(white)
        background = rounded(panel2, 13)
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
