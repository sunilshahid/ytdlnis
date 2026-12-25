package com.deniscerri.ytdl.util

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Spanned
import android.util.TypedValue
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.text.HtmlCompat
import androidx.core.text.parseAsHtml
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.google.android.material.color.DynamicColors


object ThemeUtil {

    private const val PREF_LAST_APPLIED_APP_ICON = "ytdlnis_last_applied_icon_alias"
    private val activities = mutableListOf<Activity>()

    fun applyNightMode(context: Context) {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val theme = sharedPreferences.getString("ytdlnis_theme", "System") ?: "System"
        when (theme.lowercase()) {
            "light" -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            }
            "dark", "dusk", "oled" -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            }
            else -> {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
        }
    }

    fun init(app: Application) {
        applyNightMode(app)
        app.registerActivityLifecycleCallbacks(object: Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(p0: Activity, p1: Bundle?) {
                activities.add(p0)
            }

            override fun onActivityStarted(p0: Activity) {

            }

            override fun onActivityResumed(p0: Activity) {

            }

            override fun onActivityPaused(p0: Activity) {

            }

            override fun onActivityStopped(p0: Activity) {

            }

            override fun onActivitySaveInstanceState(p0: Activity, p1: Bundle) {

            }

            override fun onActivityDestroyed(p0: Activity) {
                activities.remove(p0)
            }
        })

    }

    sealed class AppIcon(
        @param:StringRes val nameResource: Int,
        @param:DrawableRes val iconResource: Int,
        val activityAlias: String
    ) {
        object Default : AppIcon(R.string.auto, R.mipmap.ic_launcher, "Default")
        object Light : AppIcon(R.string.light, R.mipmap.ic_launcher_light, "LightIcon")
        object Dark : AppIcon(R.string.dark, R.mipmap.ic_launcher_dark, "DarkIcon")
        object Blue : AppIcon(R.string.blue, R.mipmap.ic_launcher_blue, "BlueIcon")
        object Green : AppIcon(R.string.green, R.mipmap.ic_launcher_green, "GreenIcon")
    }

    val availableIcons = listOf(
        AppIcon.Default,
        AppIcon.Light,
        AppIcon.Dark,
        AppIcon.Blue,
        AppIcon.Green,
    )

    fun recreateMain() {
        activities.firstOrNull { it.javaClass == MainActivity::class.java }?.recreate()
    }

    fun recreateAllActivities() {
        activities.forEach {
            it.recreate()
        }
    }

    fun restartApp(activity: Activity) {
        val intent = Intent(activity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
        activity.finishAffinity()
    }

    fun updateThemes() {
        activities.forEach {
            updateTheme(it)
            it.recreate()
        }
    }

    fun updateTheme(activity: Activity) {
        applyNightMode(activity)
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        val dynamic = (prefs.getBoolean("material_you", false) || prefs.getString("theme_accent", "blue") == "Default") && android.os.Build.VERSION.SDK_INT >= 31

        // 1. Always install the concrete window theme first.
        activity.setTheme(
            if (dynamic) R.style.BaseTheme
            else themeResFor(prefs.getString("theme_accent", "blue"))
        )

        // 2. Then layer dynamic colours on top (mutates the current theme instance).
        if (dynamic) {
            DynamicColors.applyToActivityIfAvailable(activity)
        }

        if (prefs.getBoolean("high_contrast", false)) {
            activity.theme.applyStyle(R.style.Pure, true)
        }

        val theme = prefs.getString("ytdlnis_theme", "System") ?: "System"
        val iconMode = prefs.getString("ytdlnis_icon", "Default") ?: "Default"
        updateAppIcon(activity, theme, iconMode, forceCheck = false)
    }

    private fun themeResFor(accent: String?): Int = when (accent?.lowercase()) {
        "blue" -> R.style.Theme_Blue
        "red" -> R.style.Theme_Red
        "green" -> R.style.Theme_Green
        "purple" -> R.style.Theme_Purple
        "yellow" -> R.style.Theme_Yellow
        "orange" -> R.style.Theme_Orange
        "monochrome" -> R.style.Theme_Monochrome
        else -> R.style.Theme_Blue
    }

    fun getThemeColor(context: Context, colorCode: Int): Int {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val accent = sharedPreferences.getString("theme_accent", "blue")
        return if (accent == "blue"){
            "d43c3b".toInt(16)
        }else{
            val value = TypedValue()
            context.theme.resolveAttribute(colorCode, value, true)
            value.data
        }

    }

    /**
     * Get the styled app name
     */
    fun getStyledAppName(context: Context): Spanned {
        val colorPrimary = getThemeColor(context, androidx.appcompat.R.attr.colorPrimaryDark)
        val hexColor = "#%06X".format(0xFFFFFF and colorPrimary)
        val isNight = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val exHexColor = if (isNight) "#66BB6A" else "#2E7D32"
        return "<span style='color:$hexColor;'>YTDL</span>.<span style='color:$exHexColor;'>Ex</span>"
            .parseAsHtml(HtmlCompat.FROM_HTML_MODE_COMPACT)
    }


    fun updateAppIcon(
        activity: Activity,
        @Suppress("UNUSED_PARAMETER") theme: String,
        appIconMode: String,
        forceCheck: Boolean = true,
    ) {
        val targetAlias = when {
            appIconMode.equals("LightIcon", ignoreCase = true) -> "LightIcon"
            appIconMode.equals("DarkIcon", ignoreCase = true) -> "DarkIcon"
            appIconMode.equals("BlueIcon", ignoreCase = true) -> "BlueIcon"
            appIconMode.equals("GreenIcon", ignoreCase = true) -> "GreenIcon"
            else -> "Default"
        }

        val appContext = activity.applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        if (!forceCheck && prefs.getString(PREF_LAST_APPLIED_APP_ICON, null) == targetAlias) {
            return
        }

        val applyBlock = Runnable {
            val pm = appContext.packageManager
            val pkg = appContext.packageName
            val targetComponent = ComponentName(pkg, "com.deniscerri.ytdl.$targetAlias")

            // Skip PackageManager mutations if the desired launcher alias is already active and others are disabled
            val targetState = runCatching { pm.getComponentEnabledSetting(targetComponent) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val targetAlreadyActive = targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (targetAlias == "Default" && targetState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val othersAlreadyDisabled = availableIcons
                .filter { it.activityAlias != targetAlias }
                .all { icon ->
                    val state = runCatching {
                        pm.getComponentEnabledSetting(ComponentName(pkg, "com.deniscerri.ytdl.${icon.activityAlias}"))
                    }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                        (icon.activityAlias != "Default" && state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                }
            if (!targetAlreadyActive || !othersAlreadyDisabled) {
                // Enable target alias FIRST so at least one LAUNCHER entry is always enabled
                runCatching {
                    pm.setComponentEnabledSetting(
                        targetComponent,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }

                // Disable all other launcher aliases
                for (appIcon in availableIcons) {
                    if (appIcon.activityAlias == targetAlias) continue
                    runCatching {
                        pm.setComponentEnabledSetting(
                            ComponentName(pkg, "com.deniscerri.ytdl.${appIcon.activityAlias}"),
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                }
            }
            prefs.edit().putString(PREF_LAST_APPLIED_APP_ICON, targetAlias).apply()
        }

        if (forceCheck) {
            applyBlock.run()
        } else {
            java.util.concurrent.Executors.newSingleThreadExecutor().let { exec ->
                exec.execute {
                    try {
                        applyBlock.run()
                    } finally {
                        exec.shutdown()
                    }
                }
            }
        }
    }
}