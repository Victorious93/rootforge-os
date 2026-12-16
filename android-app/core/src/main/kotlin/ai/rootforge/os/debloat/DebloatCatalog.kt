// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.debloat

import ai.rootforge.os.debloat.RemovalLevel.ADVANCED
import ai.rootforge.os.debloat.RemovalLevel.EXPERT
import ai.rootforge.os.debloat.RemovalLevel.RECOMMENDED
import ai.rootforge.os.debloat.RemovalLevel.UNSAFE

/**
 * RootForge's own list of preinstalled apps, written for this project (not copied
 * from any other debloat list). Levels are conservative: when in doubt an app is
 * one level safer to keep. Removal is per user and undoable, but an app another
 * app depends on can still break that app until it is restored.
 */
object DebloatCatalog {
    private fun e(pkg: String, label: String, maker: String, level: RemovalLevel, note: String) =
        DebloatEntry(pkg, label, maker, level, note)

    val entries: List<DebloatEntry> = listOf(
        // Meta / Facebook preinstalls
        e("com.facebook.appmanager", "Facebook App Manager", "Meta", RECOMMENDED, "Updates preinstalled Facebook apps in the background."),
        e("com.facebook.services", "Facebook Services", "Meta", RECOMMENDED, "Background service for preinstalled Facebook apps."),
        e("com.facebook.system", "Facebook App Installer", "Meta", RECOMMENDED, "Installs Facebook apps on carrier and maker builds."),
        e("com.facebook.katana", "Facebook", "Meta", RECOMMENDED, "The preinstalled Facebook app. You can still install it from the Play Store."),
        // Microsoft / LinkedIn / others shipped by makers
        e("com.microsoft.skydrive", "OneDrive", "Microsoft", RECOMMENDED, "Preinstalled on some Samsung builds."),
        e("com.linkedin.android", "LinkedIn", "Microsoft", RECOMMENDED, "Preinstalled on some maker builds."),
        e("com.netflix.partner.activation", "Netflix partner activation", "Netflix", RECOMMENDED, "Links a preinstalled Netflix to the maker. The Netflix app itself is separate."),
        e("com.amazon.mShop.android.shopping", "Amazon Shopping", "Amazon", RECOMMENDED, "Preinstalled shopping app."),
        // Google apps
        e("com.google.android.apps.tachyon", "Google Meet (was Duo)", "Google", RECOMMENDED, "Video calls. Reinstall from the Play Store if you need it."),
        e("com.google.android.videos", "Google TV / Play Movies", "Google", RECOMMENDED, "Film and TV store."),
        e("com.google.android.apps.youtube.music", "YouTube Music", "Google", RECOMMENDED, "Music app."),
        e("com.google.android.apps.magazines", "Google News", "Google", RECOMMENDED, "News reader."),
        e("com.google.android.youtube", "YouTube", "Google", ADVANCED, "Some phones use it for video links from other apps."),
        e("com.google.android.apps.docs", "Google Drive", "Google", ADVANCED, "Other Google apps open files through it."),
        e("com.google.android.apps.photos", "Google Photos", "Google", ADVANCED, "May be your only gallery app; check first."),
        e("com.google.android.gm", "Gmail", "Google", ADVANCED, "Mail app."),
        e("com.google.android.apps.maps", "Google Maps", "Google", ADVANCED, "Other apps open places and directions through it."),
        e("com.google.android.apps.wellbeing", "Digital Wellbeing", "Google", ADVANCED, "Screen-time limits and bedtime mode stop working."),
        e("com.android.chrome", "Chrome", "Google", ADVANCED, "Install another browser first. On Android 7 to 9 Chrome can also be the system WebView; leave it there."),
        e("com.google.android.feedback", "Market Feedback Agent", "Google", ADVANCED, "Sends app crash reports to Google Play."),
        e("com.android.vending", "Google Play Store", "Google", EXPERT, "You lose app installs and updates from Google Play, and some paid apps stop checking their license."),
        e("com.google.android.inputmethod.latin", "Gboard", "Google", EXPERT, "If it is your only keyboard you cannot type, including your PIN after a restart. Install another keyboard first."),
        e("com.google.android.as", "Android System Intelligence", "Google", EXPERT, "Live Caption, smart text selection and other on-device features stop."),
        e("com.android.stk", "SIM Toolkit", "AOSP", EXPERT, "Some carriers deliver settings or menus through it."),
        // Samsung
        e("com.samsung.android.app.spage", "Samsung Free / Bixby Home", "Samsung", RECOMMENDED, "The feed to the left of the home screen."),
        e("com.samsung.android.arzone", "AR Zone", "Samsung", RECOMMENDED, "AR camera effects."),
        e("com.samsung.android.bixby.agent", "Bixby Voice", "Samsung", ADVANCED, "The side key's Bixby action stops working."),
        e("com.samsung.android.game.gamehome", "Game Launcher", "Samsung", ADVANCED, "Game Booster settings go with it."),
        // Xiaomi / MIUI / HyperOS
        e("com.miui.analytics", "MIUI Analytics", "Xiaomi", RECOMMENDED, "Usage reporting."),
        e("com.miui.msa.global", "MIUI System Ads", "Xiaomi", RECOMMENDED, "Serves ads inside system apps."),
        e("com.xiaomi.mipicks", "GetApps", "Xiaomi", RECOMMENDED, "Xiaomi's app store."),
        e("com.miui.videoplayer", "Mi Video", "Xiaomi", RECOMMENDED, "Video player."),
        // Never offered: listed so the screen can say why.
        e("com.google.android.gms", "Google Play services", "Google", UNSAFE, "Most apps, sign-in, location and notifications depend on it."),
        e("com.google.android.webview", "Android System WebView", "Google", UNSAFE, "Apps that show web pages stop working."),
        e("com.android.systemui", "System UI", "AOSP", UNSAFE, "Status bar, notifications and navigation."),
        e("com.android.settings", "Settings", "AOSP", UNSAFE, "You could not turn anything back on."),
        e("com.android.phone", "Phone services", "AOSP", UNSAFE, "Calls and mobile data."),
        e("com.android.providers.settings", "Settings storage", "AOSP", UNSAFE, "Holds every system setting."),
    )

    val byPackage: Map<String, DebloatEntry> = entries.associateBy { it.packageName }
}
