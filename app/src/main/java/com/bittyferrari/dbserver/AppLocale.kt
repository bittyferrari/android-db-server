package com.bittyferrari.dbserver

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * App 的顯示語言。
 * Android 13+ 用系統的「App 語言」功能（系統設定裡也能改）；更舊的版本自己存設定，在 attachBaseContext 套用。
 *
 * 新增語言：加 res/values-xx/strings.xml、res/xml/locales_config.xml 和下面的 languages。
 */
object AppLocale {
    /** 語言標籤 → 用該語言寫的名稱 */
    val languages = listOf(
        "en" to "English",
        "zh-TW" to "繁體中文",
        "zh-CN" to "简体中文",
        "ja" to "日本語",
        "ko" to "한국어",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
        "pt-BR" to "Português (Brasil)",
    )

    private const val KEY = "language"
    private fun prefs(context: Context) = context.getSharedPreferences("dbserver", Context.MODE_PRIVATE)

    /** 目前選的語言標籤；空字串 = 跟隨系統 */
    fun current(context: Context): String =
        if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) "" else it[0].toLanguageTag() }
        else prefs(context).getString(KEY, "") ?: ""

    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // 系統會自動重建畫面
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            prefs(activity).edit().putString(KEY, tag).apply()
            activity.recreate()
        }
    }

    /** 套用選擇的語言。Android 13+ 由系統處理，直接回傳原本的 context。 */
    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val tag = prefs(context).getString(KEY, "") ?: ""
        val locale = if (tag.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        if (tag.isEmpty()) return context
        // 只覆寫語言，其他設定（深色模式、字體大小…）照系統的
        val override = Configuration().apply { fontScale = 0f; setLocale(locale) }
        return context.createConfigurationContext(override)
    }

    /** 從舊版 Android 升級到 13+ 時，把之前選的語言交給系統 */
    fun migrate(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val tag = prefs(context).getString(KEY, null) ?: return
        prefs(context).edit().remove(KEY).apply()
        if (tag.isNotEmpty()) context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
    }
}
