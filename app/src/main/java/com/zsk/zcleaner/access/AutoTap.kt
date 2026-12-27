/*
 * The idea of reading the button names from the phone's own Settings app is from SD Maid SE by d4rken (GPL-3.0),
 * https://github.com/d4rken-org/sdmaid-se at 066df15. Written for z-cleaner in December 2026.
 */
package com.zsk.zcleaner.access

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Opens an app's storage page and taps "Clear cache". Does nothing unless a clean is running. */
class AutoTap : AccessibilityService() {
    override fun onServiceConnected() { service = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        service = null
        return super.onUnbind(intent)
    }

    private fun words(vararg names: String): Set<String> = try {
        val res = packageManager.getResourcesForApplication(SETTINGS)
        @Suppress("DiscouragedApi")
        names.mapNotNull { name -> res.getIdentifier(name, "string", SETTINGS).takeIf { it != 0 }?.let(res::getString) }.toSet()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        emptySet()
    }

    private suspend fun clear(pkg: String, label: String): Boolean {
        val storage = words("storage_settings_for_app", "storage_settings", "storage_label") + "Storage" + "Storage & cache"
        val button = words("clear_cache_btn_text") + "Clear cache"
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        // The app's own name must be on the page, so a slow phone can never lead to tapping for the wrong app.
        val opened = tap(storage) { it.any { n -> n.text?.toString() == label } }
        return opened && tap(button) { it.any { n -> n.text?.toString() == label } }
    }

    private suspend fun tap(words: Set<String>, ready: (List<AccessibilityNodeInfo>) -> Boolean): Boolean = withTimeoutOrNull(6_000) {
        while (true) {
            val nodes = rootInActiveWindow?.takeIf { it.packageName == SETTINGS }?.let(::flatten).orEmpty()
            val match = nodes.firstOrNull { n -> words.any { it.equals(n.text?.toString()?.trim(), true) || it.equals(n.contentDescription?.toString()?.trim(), true) } }
            if (match != null && ready(nodes)) {
                var target: AccessibilityNodeInfo? = match
                while (target != null && !target.isClickable) target = target.parent
                if (target != null) {
                    delay(150)
                    return@withTimeoutOrNull target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
            } else if (match == null) {
                nodes.firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            delay(250)
        }
        @Suppress("UNREACHABLE_CODE") false
    } ?: false

    private fun flatten(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        listOf(node) + (0 until node.childCount).mapNotNull { node.getChild(it) }.flatMap(::flatten)

    companion object {
        private const val SETTINGS = "com.android.settings"
        private var service: AutoTap? = null
        val on get() = service != null

        suspend fun clear(pkg: String, label: String) = service?.clear(pkg, label) == true

        fun returnTo(context: Context) {
            context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.let { (service ?: context).startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
