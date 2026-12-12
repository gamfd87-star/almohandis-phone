package com.almohands.smsforwarder

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.content.Context
import android.content.pm.PackageManager
import android.text.InputType
import android.view.ViewGroup
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forwarder", Context.MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var enabled: CheckBox
    private lateinit var simSpinner: Spinner
    private lateinit var accountsInput: EditText
    private lateinit var sendersInput: EditText
    private lateinit var keywordsInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutDirection = LinearLayout.LAYOUT_DIRECTION_RTL
        }

        layout.addView(TextView(this).apply {
            text = "المهندس فون\nتحويل الرسائل"
            textSize = 25f
            setPadding(0, 0, 0, pad)
        })

        status = TextView(this).apply { textSize = 16f }
        layout.addView(status)

        enabled = CheckBox(this).apply {
            text = "تفعيل استقبال وتحويل الرسائل"
            isChecked = prefs.getBoolean("enabled", false)
        }
        layout.addView(enabled)

        layout.addView(TextView(this).apply {
            text = "الشريحة المطلوب تحويل رسائلها"
            textSize = 16f
            setPadding(0, pad, 0, 0)
        })
        simSpinner = Spinner(this)
        simSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("الشريحتان", "SIM 1 فقط", "SIM 2 فقط")
        )
        simSpinner.setSelection(prefs.getInt("sim_filter", 0).coerceIn(0, 2))
        layout.addView(simSpinner)

        layout.addView(TextView(this).apply {
            text = "حسابات Telegram المستقبلة"
            textSize = 17f
            setPadding(0, pad, 0, 4)
        })
        layout.addView(TextView(this).apply {
            text = "أضف حساباً في كل سطر بالصيغة: BOT_TOKEN|CHAT_ID\nيمكن تكرار Bot Token مع Chat ID مختلف، أو استخدام بوت مختلف لكل حساب."
            textSize = 13f
        })
        accountsInput = EditText(this).apply {
            hint = "123456:ABC...|123456789\n987654:XYZ...|987654321"
            setText(prefs.getString("telegram_accounts", ""))
            minLines = 4
            maxLines = 8
            gravity = android.view.Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        layout.addView(accountsInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        sendersInput = addField(layout, "أرقام المرسلين المسموح بها (اختياري، افصل بفاصلة)", "allowed_senders")
        keywordsInput = addField(layout, "كلمات يجب أن تحتويها الرسالة (اختياري، افصل بفاصلة)", "keywords")

        layout.addView(Button(this).apply {
            text = "حفظ الإعدادات"
            setOnClickListener {
                prefs.edit()
                    .putBoolean("enabled", enabled.isChecked)
                    .putInt("sim_filter", simSpinner.selectedItemPosition)
                    .putString("telegram_accounts", accountsInput.text.toString().trim())
                    .putString("allowed_senders", sendersInput.text.toString().trim())
                    .putString("keywords", keywordsInput.text.toString().trim())
                    .apply()
                refreshStatus()
                Toast.makeText(this@MainActivity, "تم حفظ الإعدادات", Toast.LENGTH_SHORT).show()
            }
        })

        layout.addView(TextView(this).apply {
            text = "تنبيه: هذا إصدار تجريبي. أدخل بيانات البوتات بحذر ولا تشاركها. التحويل مباشر من الهاتف إلى Telegram دون خادم وسيط."
            textSize = 13f
            setPadding(0, pad, 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(layout) })

        val needed = arrayOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_PHONE_STATE
        ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
        refreshStatus()
    }

    private fun addField(layout: LinearLayout, hintText: String, key: String): EditText {
        val field = EditText(this).apply {
            hint = hintText
            setText(prefs.getString(key, ""))
            setSingleLine(true)
        }
        layout.addView(field, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return field
    }

    private fun refreshStatus() {
        status.text = if (prefs.getBoolean("enabled", false)) "الحالة: التحويل مفعّل" else "الحالة: التحويل متوقف"
    }
}
