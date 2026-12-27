package com.zsk.zcleaner

import com.zsk.zcleaner.access.Out
import com.zsk.zcleaner.remote.Device
import com.zsk.zcleaner.remote.Found
import com.zsk.zcleaner.remote.Far
import com.zsk.zcleaner.remote.FarApp
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.remote.Link
import com.zsk.zcleaner.remote.Protected
import com.zsk.zcleaner.remote.Shell
import com.zsk.zcleaner.remote.Units
import com.zsk.zcleaner.remote.freeName
import com.zsk.zcleaner.remote.parts
import com.zsk.zcleaner.remote.whyNot
import com.zsk.zcleaner.remote.here
import com.zsk.zcleaner.remote.plainName
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.byType
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class RemoteTest {
    /** Runs the real scripts, in a folder that stands in for the other device. */
    private val here = Shell { command, _ ->
        val p = ProcessBuilder("sh", "-c", command).start()
        val text = p.inputStream.bufferedReader().readText()
        Out(p.waitFor(), text)
    }
    private val root = Files.createTempDirectory("far").toRealPath().toFile()
    private val far = Far(here, root.path)
    private fun put(rel: String, text: String = "x") = File(root, rel).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun leaf(rel: String, keep: String? = null) = FileEntry("$root/$rel", 1, 0).node(keep = keep?.let { "$root/$it" })
    private fun clean(kind: Kind, vararg nodes: Node) = runBlocking {
        val groups = listOf(Group(kind, nodes.toList()))
        far.clean(groups, nodes.mapTo(HashSet()) { it.key }, setOf("android", "com.here"), 7)
    }

    @Test fun oddNamesArriveUntouched() = runBlocking {
        val names = listOf("a b", "it's", "\$(touch x)", "`id`", "a;rm -rf b", "\"q\"", "-rf", "*", "é 🎉", "back\\slash")
        assertEquals(names, here.run(Far.line("sh", "-c", "for p; do printf '%s\\n' \"\$p\"; done", "sh", *names.toTypedArray()), 5).text.trim().lines())
    }

    @Test fun ownFilesGoToTheBinAndBack() {
        put("Pictures/it's a \$(x) `y`.jpg", "one"); put("Movies/b.mp4", "two")
        val r = clean(Kind.CHATS, leaf("Pictures/it's a \$(x) `y`.jpg"), leaf("Movies/b.mp4"))
        assertEquals(2, r.gone.size)
        assertFalse(File(root, "Movies/b.mp4").exists())
        assertTrue(runBlocking { far.binSize() } > 0)
        put("Movies/b.mp4", "newer")
        assertEquals(1, runBlocking { far.restore() })
        assertEquals("one", File(root, "Pictures/it's a \$(x) `y`.jpg").readText())
        assertEquals("newer", File(root, "Movies/b.mp4").readText())
        // The one whose place was taken is still in the bin.
        assertEquals("two", File(root, ".zcleaner-bin/far-7/Movies/b.mp4").readText())
        runBlocking { far.emptyBin() }
        assertEquals(0L, runBlocking { far.binSize() })
    }

    @Test fun onlyWhatIsAllowedGoes() {
        put("Android/data/com.gone/files/a"); put("Android/data/com.here/files/a"); put("DCIM/Camera/a.jpg"); File(root, "Empty").mkdirs(); put("Full/a"); File(root, "DCIM/.stfolder").mkdirs()
        val outside = Files.createTempDirectory("out").toRealPath().toFile().also { File(it, "a").writeText("x") }
        Files.createSymbolicLink(File(root, "Link").toPath(), outside.toPath())
        val r = clean(
            Kind.LEFTOVERS, leaf("Android/data/com.gone/files/a"), leaf("Android/data/com.here/files/a"), Node("$root/DCIM/", "DCIM"), Node("$root/Empty/", "Empty"),
            Node("$root/Full/", "Full"), Node("$root/DCIM/.stfolder/", ".stfolder"), leaf("Link/a"), Node("$outside/a", "a"), leaf("Full/../DCIM/Camera/a.jpg"),
        )
        assertEquals(setOf("$root/Android/data/com.gone/files/a", "$root/Empty/"), r.gone)
        assertTrue(File(root, "DCIM/.stfolder").exists() && File(root, "Full/a").exists() && File(root, "DCIM/Camera/a.jpg").exists() && File(outside, "a").exists())
        assertEquals(1, r.notes.size)
    }

    @Test fun aCopyStaysWhenItsOriginalIsGone() {
        put("Pictures/copy.jpg")
        assertEquals(emptySet<String>(), clean(Kind.DUPLICATES, leaf("Pictures/copy.jpg", keep = "Pictures/first.jpg")).gone)
        put("Pictures/first.jpg")
        assertEquals(1, clean(Kind.DUPLICATES, leaf("Pictures/copy.jpg", keep = "Pictures/first.jpg")).gone.size)
    }

    @Test fun longListsAreSplit() {
        val many = (1..3000).map { "/storage/emulated/0/Pictures/some quite long name $it.jpg" }
        val parts = Far.batches(many)
        assertEquals(many, parts.flatten())
        assertTrue(parts.all { Far.line("sh", "-c", Far.BIN, "sh", *it.toTypedArray()).length < 40_000 })
        assertEquals(emptyList<Any>(), Far.batches(emptyList()))
    }

    @Test fun halfAnAppListStopsTheScan() {
        fun answer(text: String) = Far({ _, _ -> Out(0, text) })
        assertThrows(IOException::class.java) { runBlocking { answer("").apps({ it }, emptyMap()) } }
        val s = "\n=====\n"
        val text = "package:android\npackage:com.tv.home\npackage:com.x${s}package:com.x${s}${s}package:com.old${s}com.tv.home/.Main${s}com.keys/.K$s" +
            "Package Names: [\"com.x\"]\nApp Sizes: [5]\nApp Data Sizes: [7]\nCache Sizes: [3]\n"
        val apps = runBlocking { answer(text).apps({ it }, mapOf("com.x" to "why")) }
        assertEquals(setOf("android", "com.tv.home", "com.x", "com.old"), apps.known)
        assertEquals(listOf("com.old"), apps.removed.map { it.info.pkg })
        val x = apps.list.first()
        assertEquals(listOf("com.x", 12L, 3L, false, "why"), listOf(x.info.pkg, x.info.size, x.info.privateCache, x.needed, x.note))
        assertTrue(apps.list.first { it.info.pkg == "com.tv.home" }.needed)
        // It did not say which home screen it uses, so everything stays on.
        assertTrue(runBlocking { answer(text.replace("com.tv.home/.Main", "")).apps({ it }, emptyMap()) }.list.all { it.needed })
    }

    @Test fun whatADeviceNeedsStaysOn() {
        val home = setOf("com.my.home")
        for (p in listOf("android", "com.android.systemui", "com.google.android.gms", "com.my.home", "com.sony.dtv.tvinput", "com.tcl.ota", "com.google.android.tvlauncher", "com.android.providers.media"))
            assertTrue(p, Protected.keeps(p, home, true))
        assertFalse(Protected.keeps("com.netflix.ninja", home, true))
        assertFalse(Protected.keeps("com.nova.launcher", home, false))
        assertTrue(Protected.keeps("com.netflix.ninja", emptySet(), false))
        val app = FarApp(AppInfo("com.android.systemui", "", true, false, 0, 0, 0, 0), true, null)
        assertFalse(runBlocking { Far({ _, _ -> error("must not ask") }).run { freeze(app, true) || uninstall(app) || stop(app) } })
    }

    @Test fun readsFacts() {
        val f = Far.parseFacts("xiaomi\nMi TV\n11\ntv,nosdcard\n2\n/dev/block/dm-5 1000 600 400 60% /data\nMemTotal:       2000 kB\nMemAvailable:    500 kB\n")
        assertEquals(listOf<Any>("Xiaomi Mi TV", true, 400 * 1024L, 1000 * 1024L, 1500 * 1024L), listOf(f.name, f.tv, f.free, f.total, f.memoryUsed))
        fun named(n: String) = Far.parseFacts("a\nb\n11\ntv\n2\nd 1 1 1 1% /\nMemTotal: 1 kB\nname=$n\n").name
        assertEquals("Living room", named("Living room"))
        assertEquals("A b", named("null"))
        assertThrows(IOException::class.java) { Far.parseFacts("") }
    }

    @Test fun copiesNeverReplaceAndNeverLeaveTheirFolder() {
        val taken = setOf("a.jpg", "a (1).jpg", ".nomedia", "b")
        assertEquals(listOf("a (2).jpg", ".nomedia (1)", "b (1)", "c"), listOf("a.jpg", ".nomedia", "b", "c").map { freeName(it) { n -> n in taken } })
        assertEquals(listOf("_", "a_b", "_.._x", "TV", "_"), listOf("..", "a/b", "/../x", " TV ", "").map(::plainName))
        put("in/part", "new"); put("in/old", "old")
        assertFalse(runBlocking { far.name("$root/in/part", "$root/in/old") })
        assertTrue(runBlocking { far.name("$root/in/part", "$root/in/it's \$(x)") })
        assertEquals("old" to "new", File(root, "in/old").readText() to File(root, "in/it's \$(x)").readText())
        put("b.txt"); put("Z/a")
        assertEquals(listOf("in", "Z", "b.txt"), here(root.path).map { it.name })
    }

    @Test fun aBundleSendsOnlyWhatFits() {
        val tv = listOf("armeabi-v7a", "armeabi")
        val phone = listOf("arm64-v8a", "armeabi-v7a", "armeabi")
        val sai = listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.armeabi_v7a.apk", "split_config.en.apk", "icon.png")
        assertEquals(listOf("base.apk", "split_config.armeabi_v7a.apk", "split_config.en.apk"), parts(sai, tv))
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.en.apk"), parts(sai, phone))
        assertEquals(null, parts(listOf("base.apk", "config.x86_64.apk"), phone))
        assertEquals(listOf("com.a.apk"), parts(listOf("com.a.apk", "Android/obb/com.a/main.obb"), tv))
        val google = listOf("toc.pb", "splits/base-master.apk", "splits/base-master_2.apk", "splits/base-armeabi_v7a.apk", "splits/base-x86_64.apk", "standalones/standalone-x86.apk")
        assertEquals(listOf("splits/base-master.apk", "splits/base-armeabi_v7a.apk"), parts(google, tv))
        assertEquals(listOf("universal.apk"), parts(listOf("toc.pb", "universal.apk"), tv))
        assertEquals("The device has a newer version.", whyNot("Failure [INSTALL_FAILED_VERSION_DOWNGRADE: x]"))
    }

    @Test fun liveStreamIsCutIntoWholeUnits() {
        val a = byteArrayOf(0, 0, 0, 1, 7, 9); val b = byteArrayOf(0, 0, 0, 1, 8, 0, 0); val c = byteArrayOf(0, 0, 0, 1, 5, 1, 2)
        val all = a + b + c
        // Wherever the network cuts it, the same units come out.
        for (step in 1..all.size) {
            val units = Units()
            val out = all.toList().chunked(step).flatMap { units.add(it.toByteArray()) } + units.end()
            assertEquals("step $step", listOf(a, b, c).map { it.toList() }, out.map { it.toList() })
            assertTrue(units.end().isEmpty())
        }
    }

    @Test fun filesAreSortedByTypeWithoutWhatAppsKeep() {
        val paths = listOf("DCIM/it's 1.JPG", "Movies/b.mp4", "Music/c.mp3", "Download/d.pdf", "Pictures/new.png", "Android/data/com.a/e.jpg", "DCIM/.thumbnails/f.jpg", "Pictures/.nomedia")
        val types = byType(paths.mapIndexed { i, p -> FileEntry("$root/$p", 1, i.toLong()) })
        assertEquals(listOf("new.png", "it's 1.JPG"), types[Type.PHOTO]!!.map { it.name })
        assertEquals(listOf("b.mp4", "c.mp3", "d.pdf"), listOf(Type.VIDEO, Type.AUDIO, Type.DOCUMENT).map { types[it]!!.single().name })
        assertEquals(null, types[Type.OTHER])
    }

    @Test fun aTypedPhoneIsFoundAgainAfterItsPortChanged() {
        val typed = Device("192.168.2.9", 46781, null, "Mine")
        val tv = Device("192.168.2.8", 5555, null, "TV").write()
        val saved = setOf(typed.write(), tv)
        val known = Device("192.168.2.9", 40000, "adb-x", "Mine").write()
        assertEquals(setOf(tv, known), Device.named(saved, Found("192.168.2.9", 40000, "adb-x")))
        assertEquals(setOf(tv, known), Device.named(saved + known, Found("192.168.2.9", 41000, "adb-x")))
        assertEquals(saved, Device.named(saved, Found("192.168.2.8", 41000, "adb-y")))
        assertEquals(saved, Device.named(saved, Found("192.168.2.9", 5555, null)))
    }

    @Test fun onlyOwnNetworks() {
        for (ok in listOf("192.168.2.40", "10.0.0.1", "172.20.1.1", "100.100.1.1")) assertTrue(ok, Link.isNear(ok))
        for (no in listOf("8.8.8.8", "172.32.0.1", "example.com", "192.168.1", "192.168.1.300", "")) assertFalse(no, Link.isNear(no))
        val d = Device("10.0.0.2", 5555, null, "Living | room")
        assertEquals(d, Device.parse(d.write()))
    }
}
