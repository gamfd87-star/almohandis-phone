package com.almohands.smsforwarder

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.content.Context
import android.content.pm.PackageManager
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forwarder", Context.MODE_PRIVATE) }
    private lateinit var status: TextView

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
            textSize = 26f
            setPadding(0, 0, 0, pad)
        })
        status = TextView(this).apply { textSize = 16f }
        layout.addView(status)

        val enabled = CheckBox(this).apply {
            text = "تفعيل استقبال وتحويل الرسائل"
            isChecked = prefs.getBoolean("enabled", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("enabled", checked).apply()
                refreshStatus()
            }
        }
        layout.addView(enabled)

        fun field(hint: String, key: String, inputType: Int = android.text.InputType.TYPE_CLASS_TEXT): EditText {
            return EditText(this).apply {
                this.hint = hint
                this.inputType = inputType
                setText(prefs.getString(key, ""))
                setSingleLine(true)
                tag = key
                layout.addView(this)
            }
        }
        field("رقم الهاتف للتحويل (اختياري)", "phone", android.text.InputType.TYPE_CLASS_PHONE)
        field("Telegram Bot Token (اختياري)", "telegram_token")
        field("Telegram Chat ID (اختياري)", "telegram_chat")
        field("رابط API آمن HTTPS (اختياري)", "api_url")

        layout.addView(Button(this).apply {
            text = "حفظ الإعدادات"
            setOnClickListener {
                val editor = prefs.edit()
                for (i in 0 until layout.childCount) {
                    val child = layout.getChildAt(i)
                    if (child is EditText) editor.putString(child.tag as String, child.text.toString().trim())
                }
                editor.apply()
                Toast.makeText(this@MainActivity, "تم حفظ الإعدادات", Toast.LENGTH_SHORT).show()
            }
        })
        layout.addView(TextView(this).apply {
            text = "تنبيه: لا تُحوّل رموز التحقق أو الرسائل المصرفية إلا إذا كنت مخولاً بذلك. استخدم التطبيق على شرائح تملكها أو لديك إذن صريح بإدارتها."
            textSize = 13f
            setPadding(0, pad, 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(layout) })

        val needed = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
        refreshStatus()
    }

    private fun refreshStatus() {
        val active = prefs.getBoolean("enabled", false)
        status.text = if (active) "الحالة: استقبال الرسائل مفعّل" else "الحالة: متوقف"
    }
}
