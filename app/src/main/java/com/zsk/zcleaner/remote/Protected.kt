/*
 * The list of apps a TV needs comes from Tellyscope (GPL-3.0), https://github.com/man15h/tellyscope,
 * which took its core rule from cleanyourtv by Gathin (MIT). Shortened for z-cleaner in December 2026.
 */
package com.zsk.zcleaner.remote

/** Apps that are never stopped, turned off or removed on another device. Too many is fine: those just stay on. */
object Protected {
    private val core = Regex(
        "android|com\\.android\\.(?:systemui|shell|phone|settings|tv\\.settings|vending|webview|location\\.fused)|" +
            "com\\.(?:google\\.)?android\\.(?:permissioncontroller|packageinstaller|ext\\.services|ext\\.shared|modulemetadata|sdksandbox|webview)|android\\.ext\\..*|" +
            "com\\.google\\.android\\.(?:gms|gsf|overlay\\.modules.*)|com\\.(?:google\\.)?android\\.providers\\..*|" +
            "com\\.amazon\\.(?:tv\\.settings.*|firehomestarter)|com\\.cltv\\.mal|com\\.mediatek\\.(?:tis|tv\\.service|tv\\.agent)|moe\\.shizuku\\.privileged\\.api",
    )
    private val spare = Regex("com\\.android\\.providers\\.(?:calendar|contacts|userdictionary|blockednumber)")
    private val parts = listOf(
        "launcher", "networkstack", "android.wifi", "wifi.resources", "connectivity", "trichromelibrary", "inputmethod", "keyboard", ".ime",
        "inputdevices", "tvinput", "tv.input", "hdmi", "tuner", "bluetooth", "remote", "rcu", "setupwizard", "setupwraith", "bootwizard", "provision",
        "telecom", "telephony", "incallui", "dialer", "carrier",
    )
    private val updater = Regex("updat|upgrad|(^|\\.)(f|usb|remote|auth)?ota(\\.|$)")

    /** [needed] is what the device says it uses now: its home screens and keyboards. Empty means it did not say, and then nothing may go. */
    fun keeps(pkg: String, needed: Set<String>, system: Boolean): Boolean {
        if (needed.isEmpty() || pkg in needed || core.matches(pkg) && !spare.matches(pkg)) return true
        // An app someone installed themselves can go, whatever it is called.
        return system && pkg.lowercase().let { name -> parts.any { it in name } || updater.containsMatchIn(name) }
    }
}
