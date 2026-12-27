package com.zsk.zcleaner

import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Apps
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.access.unused
import com.zsk.zcleaner.clean.Quality
import com.zsk.zcleaner.clean.Safety
import com.zsk.zcleaner.clean.Video
import com.zsk.zcleaner.clean.place
import com.zsk.zcleaner.clean.taken
import com.zsk.zcleaner.scan.*
import com.zsk.zcleaner.ui.Deck
import com.zsk.zcleaner.ui.deck
import com.zsk.zcleaner.ui.pack
import com.zsk.zcleaner.ui.sharpness
import java.io.File
import java.nio.file.Files
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class EngineTest {
    private val root = "/storage/emulated/0"
    private val roots = listOf(root)
    private val installed = setOf("com.whatsapp", "com.app")
    private fun ok(rel: String, kind: Kind) = Safety.allowed("$root/$rel", kind, roots, installed)
    private fun file(rel: String, size: Long = 100, time: Long = 1) = FileEntry("$root/$rel", size, time)
    private fun index(vararg files: FileEntry, dirs: List<String> = emptyList()) = Index(roots, files.toList(), dirs.map { "$root/$it" })
    private fun asset(name: String) = File("src/main/assets/sdmaid/$name.json").readText()

    @Test fun safetyRefusesWhatMustStay() {
        for (kind in Kind.entries) {
            for (rel in listOf("DCIM", "DCIM/Camera", "dcim/camera/", "Android", "Android/data", "Android/data/com.app", "Download", "$BIN_DIR/x", "a/../DCIM", "a/./b", "a//b", "a\nb"))
                assertFalse("$kind $rel", ok(rel, kind))
            for (path in listOf(root, "/", "", "/system/app/x", "/data/user/0/com.app/databases/x", "/data/user/0/com.app/cache", "/data/user/0/com.app/cache/../databases", "/data/user/0/com.app/cache/a/b", "/storage/emulated/00/x"))
                assertFalse("$kind $path", Safety.allowed(path, kind, roots, installed))
        }
        assertFalse(ok("Android/data/com.app/files/save.db", Kind.LARGE))
        assertFalse(ok("Android/data/com.app/files/save.db", Kind.DUPLICATES))
        assertFalse(ok("Android/data/com.app/files/save.db", Kind.LEFTOVERS))
        assertFalse(ok("Android/data/com.app/files/save.db", Kind.CHATS))
        assertFalse(Safety.allowed("/data/user/0/com.app/cache/x", Kind.LEFTOVERS, roots, installed))
    }

    @Test fun safetyAllowsRealClutter() {
        assertTrue(ok("Android/data/com.app/cache/x", Kind.CACHES))
        assertTrue(ok("Android/data/com.gone/files/x", Kind.LEFTOVERS))
        assertTrue(ok("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/a.jpg", Kind.CHATS))
        assertTrue(ok("DCIM/Camera/a.jpg", Kind.DUPLICATES))
        assertTrue(Safety.allowed("/data/user/0/com.app/cache/pictures", Kind.CACHES, roots, installed))
    }

    @Test fun linksOutOfAFolderAreRefused() {
        val base = Files.createTempDirectory("z").toFile().canonicalFile
        val outside = Files.createTempDirectory("out").toFile()
        File(outside, "keep").writeText("x")
        File(base, "real").mkdirs()
        File(base, "real/a").writeText("x")
        Files.createSymbolicLink(File(base, "link").toPath(), outside.toPath())
        assertTrue(Safety.isInPlace("$base/real/a", base.path))
        assertFalse(Safety.isInPlace("$base/link/keep", base.path))
        val walked = Index.walk(listOf(base))
        assertEquals(listOf("$base/real/a"), walked.files.map { it.path })
    }

    @Test fun picksWorkAtEveryDepth() {
        val tree = Node("app", "App", children = listOf(
            Node("app:v", "Videos", children = listOf(Node("/v1", "1", 10), Node("/v2", "2", 20))),
            Node("/i", "Image", 5),
        ))
        var picked = tree.set(emptySet(), true)
        assertEquals(true, tree.state(picked)); assertEquals(35, tree.pickedSize(picked))
        picked = tree.children[0].children[0].toggle(picked)
        assertNull(tree.state(picked)); assertNull(tree.children[0].state(picked)); assertEquals(25, tree.pickedSize(picked))
        picked = tree.toggle(picked)
        assertEquals("a part tick fills up first", 35, tree.pickedSize(picked))
        assertEquals(false, tree.state(tree.toggle(picked)))
        assertEquals(25, tree.without(setOf("/v1"))!!.size)
        assertNull(tree.without(setOf("app")))
    }

    @Test fun neverCoversFoldersAndApps() {
        assertTrue(isNever(setOf("/a/b"), "/a/b/c/d"))
        assertFalse(isNever(setOf("/a/b"), "/a/bc"))
        assertTrue(isNever(setOf("pkg:com.app"), "/x", "com.app"))
    }

    @Test fun personalFilesAreNeverTickedByDefault() {
        val groups = Kind.entries.map { Group(it, listOf(Node("/${it.name}", "x", 1))) }
        assertEquals(setOf("/CACHES", "/LEFTOVERS", "/APKS", "/LOGS"), defaultPicks(groups))
    }

    @Test fun leftoversOnlyFromAppsThatAreGone() {
        val clutter = Clutter("""[
            {"pkgs":["com.gone"],"mrks":[{"loc":"SDCARD","path":"gone"},{"loc":"SDCARD","path":"kept","flags":["keeper"]}]},
            {"pkgs":["com.gone","com.app"],"mrks":[{"loc":"SDCARD","path":"both"}]}]""")
        val nodes = leftovers(index(
            file("Gone/x.bin"), file("kept/x"), file("both/x"), file("Android/data/com.app/files/x"),
            file("Android/data/com.old/files/x"), file("other/x"), dirs = listOf("Gone", "kept", "both", "other"),
        ), clutter, installed)
        assertEquals(setOf("$root/Gone", "$root/Android/data/com.old"), nodes.map { it.key }.toSet())
    }

    @Test fun leftoversWithPersonalFilesStartUnticked() {
        val clutter = Clutter("""[{"pkgs":["com.gone"],"mrks":[{"loc":"SDCARD","path":"gone"}]}]""")
        val nodes = leftovers(index(file("gone/a.jpg"), file("gone/b.dat"), dirs = listOf("gone")), clutter, installed)
        assertTrue(defaultPicks(listOf(Group(Kind.LEFTOVERS, nodes))).isEmpty())
    }

    @Test fun realDataLoadsAndEveryPatternCompiles() {
        Clutter(asset("clutter"))
        val rules = CacheRule.files.keys.flatMap { CacheRule.parse(it, asset(it)) }
        assertTrue(rules.size > 150)
        val field = CacheRule::class.java.getDeclaredMethod("getRegexes").apply { isAccessible = true }
        rules.forEach { field.invoke(it) }
        val shareit = "SHAREit/.thumbnails/1.jpg"
        assertTrue(rules.any { it.matches(Area.SDCARD, shareit, setOf("com.lenovo.anyshare")) })
        assertTrue("only while the app is installed", rules.none { it.matches(Area.SDCARD, shareit, installed) })
        for (rel in listOf("DCIM/Camera/IMG_1.jpg", "Documents/tax.pdf", "Download/book.epub", "Pictures/me.png", "Music/song.mp3"))
            assertTrue(rel, rules.none { it.matches(Area.SDCARD, rel, installed) })
    }

    @Test fun cachesFollowTheAccessLevel() {
        val apps = listOf(AppInfo("com.app", "App", false, false, 0, 1_000_000, 500_000, 0))
        val idx = index(file("Android/data/com.app/cache/x"), file("Android/data/com.app/files/save"), file("Android/data/com.gone/cache/x"))
        fun at(level: Level, tap: Boolean = false) = caches(idx, emptyList(), apps, level, tap, emptyMap(), 100_000_000)
        val normal = at(Level.NORMAL)
        assertEquals(1_000_000, normal.locked)
        assertTrue(normal.nodes.any { it.key == SHARED_ALL })
        val adb = at(Level.ADB)
        assertEquals(0, adb.locked)
        assertEquals(setOf("${PRIVATE}com.app", "$root/Android/data/com.app/cache/x"), adb.nodes.flatMap { it.leaves() }.map { it.key }.toSet())
        assertEquals(0, at(Level.NORMAL, tap = true).locked)
    }

    @Test fun overAdbInnerCachesGoTogetherOrStay() {
        fun app(n: String) = Node(n, n, children = listOf(Node("$PRIVATE$n", "Inside", 10), Node("/$n", "f", 1)))
        val root = Node("r", "", children = listOf(app("a"), app("b")))
        val all = root.set(emptySet(), true)
        val some = root.children[0].set(all, false)
        assertEquals(0, stuck(root, all, emptySet(), Level.ADB, false))
        assertEquals(10, stuck(root, some, emptySet(), Level.ADB, false))
        assertEquals(20, stuck(root, all, setOf("pkg:x"), Level.ADB, false))
        assertEquals(0, stuck(root, some, emptySet(), Level.ADB, true))
        assertEquals(0, stuck(root, some, emptySet(), Level.ROOT, false))
        assertEquals(20, stuck(root, all, emptySet(), Level.NORMAL, false))
    }

    @Test fun logsLeaveDocumentsAlone() {
        val keys = logs(index(file("DCIM/.thumbnails/1.jpg"), file("app/a.log"), file("Documents/a.log"), file("LOST.DIR/1.tmp"), file("Download/x.tmp"), dirs = listOf("app", "empty", "empty/in", "DCIM", "Android", "Android/data")))
            .flatMap { it.leaves() }.map { it.key }
        assertEquals(listOf("$root/DCIM/.thumbnails/1.jpg", "$root/app/a.log", "$root/empty/in/", "$root/empty/"), keys)
    }

    @Test fun chatFilesAreSorted() {
        val media = "Android/media/com.whatsapp/WhatsApp/Media"
        val found = chats(index(
            file("$media/WhatsApp Images/a.jpg"), file("$media/WhatsApp Images/Sent/b.jpg"), file("$media/WhatsApp Voice Notes/2024/c.opus"),
            file("$media/WhatsApp Documents/d.jpg"), file("$media/WhatsApp Images/.nomedia"), file("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db"),
            file("Android/data/org.telegram.messenger/files/Telegram/Telegram Video/v.mp4"), file("Pictures/Telegram/p.jpg"),
        ))
        val second = "Android/media/com.whatsapp/WhatsApp/accounts/1006/Media/WhatsApp Video/Sent/v.mp4"
        assertTrue(chats(index(file(second))).single().files.single().sent)
        assertTrue(ok(second, Kind.CHATS))
        val whatsapp = found.first { it.app.name == "WhatsApp" }.files
        assertEquals(4, whatsapp.size)
        assertEquals(1, whatsapp.count { it.sent })
        assertEquals(Type.DOCUMENT, whatsapp.first { it.entry.name == "d.jpg" }.type)
        assertEquals(2, found.first { it.app.name == "Telegram" }.files.size)
    }

    @Test fun leftoversSpareDrawingsInstallFilesAndLiveNeighbours() {
        val clutter = Clutter("""[{"pkgs":["com.old"],"mrks":[{"loc":"SDCARD","path":"old"}]},{"pkgs":["com.app"],"mrks":[{"loc":"SDCARD","path":"old/shared"}]},
            {"pkgs":["com.old"],"mrks":[{"loc":"SDCARD","path":"old/saved","flags":["keeper"]}]}]""")
        val nodes = leftovers(index(file("old/a.dat"), file("old/shared/b.dat"), file("old/saved/c.dat"), dirs = listOf("old", "old/shared", "old/saved")), clutter, installed)
        assertEquals(listOf("$root/old/a.dat"), nodes.flatMap { it.leaves() }.map { it.key })
        for (name in listOf("drawing.png", "notes.txt", "app.apk")) {
            val own = leftovers(index(file("Android/data/com.old/files/$name"), file("Android/data/com.old/files/x.dat")), clutter, installed)
            assertTrue(name, defaultPicks(listOf(Group(Kind.LEFTOVERS, own))).isEmpty())
        }
    }

    @Test fun correctedFolderOwners() {
        val clutter = Clutter(asset("clutter"))
        assertNull(clutter.removedOwner(".gameloft", setOf("com.gameloft.android.ANMP.GloftA8HM")))
        assertNull(clutter.removedOwner("zFont/Fonts", setOf("com.pky.mifontinstaller")))
        assertNull(clutter.removedOwner("com.pky.mifontinstaller", emptySet()))
    }

    @Test fun installFilesAreNeverCache() {
        val rule = CacheRule("x", setOf(Area.SDCARD), emptySet(), listOf("junk/"), emptyList(), emptyList(), emptyList())
        val found = caches(index(file("junk/a.apk"), file("junk/a.bin")), listOf(rule), emptyList(), Level.NORMAL, false, emptyMap(), 100_000_000)
        assertEquals(listOf("$root/junk/a.bin"), found.nodes.flatMap { it.leaves() }.map { it.key })
    }

    @Test fun elevatedRemovalStaysInPlaceAndReportsOnlyWhatIsGone() {
        val base = Files.createTempDirectory("z").toRealPath().toFile()
        val outside = Files.createTempDirectory("out").toRealPath().toFile()
        val odd = File(base, "a \$(id);'b").apply { writeText("x") }
        val kept = File(outside, "kept").apply { writeText("x") }
        Files.createSymbolicLink(File(base, "link").toPath(), outside.toPath())
        val out = ProcessBuilder("sh", "-c", com.zsk.zcleaner.access.Access.REMOVE, "sh", odd.path, "$base/link/kept", "$base/missing/x").start().inputStream.bufferedReader().readText()
        assertEquals(odd.path + "\n", out)
        assertFalse(odd.exists())
        assertTrue(kept.exists())
    }

    @Test fun everyChatAppGetsItsOwnFiles() {
        val found = chats(index(
            file("Pictures/Instagram/a.jpg"), file("DCIM/Snapchat/b.mp4"), file("Pictures/Signal/c.jpg"), file("Download/AyuGram/d.pdf"),
            file("Pictures/InstagramLayouts/x.jpg"), file("Android/data/com.instagram.android/files/x.db"),
        ))
        assertEquals(setOf("Instagram" to 1, "Snapchat" to 1, "Signal" to 1, "Telegram" to 1), found.map { it.app.name to it.files.size }.toSet())
    }

    @Test fun theOriginalIsKeptAndNeverOffered() {
        val camera = DupePhoto(file("DCIM/Camera/a.jpg", time = 9))
        val copy = DupePhoto(file("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/a.jpg", time = 1))
        val set = DupeSet(listOf(copy, camera).sortedWith(bestFirst), Match.EXACT)
        assertEquals(camera, set.files.first())
        val leaves = set.node(index(camera.entry, copy.entry)).leaves().toList()
        assertEquals(listOf(copy.entry.path), leaves.map { it.key })
        assertEquals(camera.entry.path, leaves.single().keep)
    }

    @Test fun lookalikesMatchAndStrangersDoNot() {
        fun picture(f: (Int, Int) -> Double) = IntArray(4096) { i -> f(i % 64, i / 64).toInt().coerceIn(0, 255).let { it shl 16 or (it shl 8) or it } }
        fun print(px: IntArray) = PHash.of(px).let { Print("", 0, 0, a = it.a, b = it.b, looks = it.variance >= 100) }
        val one = print(picture { x, y -> 128 + 60 * sin(x / 7.0) + 50 * sin(y / 11.0 + x / 19.0) })
        val brighter = print(picture { x, y -> 134 + 58 * sin(x / 7.0) + 50 * sin(y / 11.0 + x / 19.0) })
        val other = print(picture { x, y -> 128 + 60 * sin(y / 4.0) * sin(x / 13.0 + 1) + 40 * sin((x + y) / 5.0) })
        assertTrue(one.looks)
        assertTrue("${PHash.similarity(one, brighter)}", PHash.similarity(one, brighter) > .9)
        assertTrue("${PHash.similarity(one, other)}", PHash.similarity(one, other) < .8)
        assertFalse("a blank picture is not compared", print(picture { _, _ -> 200.0 }).looks)
    }

    @Test fun shellOutputCannotSmuggleInOtherPaths() {
        val dir = "$root/Android/data"
        val text = "10 5 $dir/com.app/cache/a b.jpg\n10 5 $root/DCIM/Camera/x.jpg\n10 5 $dir/com.app/cache/../../../DCIM/x\nnoise\n1 1 $dir/com.app/cache/x"
        assertEquals(listOf("$dir/com.app/cache/a b.jpg", "$dir/com.app/cache/x"), Index.parseStat(text, dir).map { it.path })
    }

    @Test fun rootListingKeepsOnlyTopCacheFolders() {
        val out = parseInside("40\t/data/user/0/com.app/cache/pics\n44\t/data/user/0/com.app/cache\n8\t/data/user/0/com.app/code_cache/x\n9\t/data/user/0/com.app/files/x\ndu: denied")
        assertEquals(listOf("/data/user/0/com.app/cache/pics", "/data/user/0/com.app/code_cache/x"), out.getValue("com.app").map { it.path })
        assertEquals(40 * 1024L, out.getValue("com.app").first().size)
    }

    @Test fun runningAppsAreReadFromARealPhone() {
        val lru = """
            |  #197: fg       TOP  LCMNFUATI 5137:com.android.launcher3/u0a119 act:activities
            |  #191: hvy  +35 CAC  -------TI 27228:com.zsk.zawake/u0a45 act:activities|recents
            |  #190: prcp + 1 IMPB -------TI 9859:com.google.android.inputmethod.latin/u0a153 act:treated
            |  #187: hvy  +56 CEM  -------TI 29729:com.facebook.services:iab_sandboxed_process1:com.facebook.x/u0a432i1
            |  #182: cch  + 5 CEM  -------T- 8020:com.android.filemanager:powerConnection/u0a498
            |  #181: fg   + 5 CEM  -------T- 8021:com.android.filemanager/u0a498
            |  #172: vis      IMPF -------TI 10994:com.vivo.ai.agent/1000
            |  #100: cch  + 5 CEM  -------TI 500:com.clone/u999a12""".trimMargin()
        val ps = "  PID    RSS\n 5137 1000\n27228 2000\n8020 10\n8021 20\n"
        val apps = Apps.parseRunning(lru, ps, 0)
        assertEquals(2_048_000L to true, apps["com.zsk.zawake"])
        assertEquals(30_720L to false, apps["com.android.filemanager"])
        assertEquals(false, apps.getValue("com.google.android.inputmethod.latin").second)
        assertFalse("com.vivo.ai.agent" in apps); assertFalse("com.clone" in apps)
    }

    @Test fun bubblesNeverOverlap() {
        val circles = pack(listOf(1f, .9f, .8f, .5f, .5f, .4f, .35f, .32f, .32f, .32f, .32f))
        for (i in circles.indices) for (j in 0 until i)
            assertTrue(hypot(circles[i].x - circles[j].x, circles[i].y - circles[j].y) >= circles[i].r + circles[j].r)
    }

    private fun app(pkg: String, size: Long = 0, used: Long = 0, installed: Long = 0, system: Boolean = false) =
        AppInfo(pkg, pkg, system, false, size, 0, 0, used, installed)

    @Test fun sizesAreTheSameWithAndWithoutAdb() {
        val apps = listOf(app("com.whatsapp", 50))
        val seen = arrayOf(
            file("DCIM/Camera/a.jpg", 10), file("Download/b.zip", 20), file("c.txt", 1),
            file("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/i.jpg", 7), file("WhatsApp/Media/WhatsApp Images/o.jpg", 3), file("Telegram/Telegram Video/v.mp4", 4),
        )
        val normal = measure(index(*seen), apps, true, 500)
        val adb = measure(index(*seen, file("Android/data/com.whatsapp/files/x", 1000), file("Android/obb/com.whatsapp/y", 1000)), apps, true, 500)
        assertEquals(normal, adb)
        assertEquals(mapOf("total" to 500L, "usage" to 1L, "app:com.whatsapp" to 53L, "dir:DCIM/Camera" to 10L, "dir:Download" to 20L, "dir:" to 1L, "chat:Telegram" to 4L), normal)
        assertEquals(10L, measure(index(*seen), apps, false, 500)["app:com.whatsapp"])
    }

    @Test fun growthComparesOnlyWhatWasMeasured() {
        val mb = 1_000_000L
        val old = mapOf("total" to 9 * mb, "app:a" to 5 * mb, "dir:X" to 5 * mb, "dir:Y" to 9 * mb, "usage" to 1L)
        val now = mapOf("total" to 10 * mb, "app:a" to 8 * mb, "app:new" to 2 * mb, "dir:X" to 5 * mb + 1, "usage" to 1L)
        assertEquals(listOf("app:a" to 3 * mb, "app:new" to 2 * mb, "dir:Y" to -9 * mb), grew(old, now).map { it.name to it.by })
        assertEquals(listOf("dir:Y"), grew(old - "usage", now).map { it.name })
        assertEquals(null, baseDay(listOf(10), 7))
        assertEquals(9L, baseDay(listOf(9, 10), 7))
        assertEquals(12L, baseDay(listOf(9, 12, 15, 20), 7))
    }

    @Test fun chatRulesTakeOnlyWhatTheySay() {
        val day = 86_400_000L
        val now = 1000 * day
        val dir = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp"
        val found = chats(index(
            file("$dir Images/old.jpg", time = now - 61 * day), file("$dir Images/new.jpg", time = now - 59 * day), file("$dir Images/undated.jpg", time = 0),
            file("$dir Video/old.mp4", time = now - 90 * day), file("Telegram/Telegram Images/old.jpg", time = now - 90 * day), file("DCIM/Camera/old.jpg", time = now - 90 * day),
        ))
        val rule = Rule.parse("WhatsApp|PHOTO|60")!!
        assertEquals(listOf("old.jpg"), rule.due(found, emptySet(), now).map { it.entry.name })
        assertEquals("com.whatsapp", rule.due(found, emptySet(), now).single().entry.path.split('/')[6])
        assertEquals(2, rule.copy(types = setOf(Type.PHOTO, Type.VIDEO)).due(found, emptySet(), now).size)
        for (never in listOf("pkg:com.whatsapp", "chat:WhatsApp", "$root/$dir Images")) assertEquals(never, 0, rule.due(found, setOf(never), now).size)
        assertEquals(rule, Rule.parse(rule.toString()))
        for (bad in listOf("", "WhatsApp|PHOTO", "WhatsApp||60", "WhatsApp|PHOTO|0", "WhatsApp|PHOTO|x", "WhatsApp|WHAT|60")) assertNull(bad, Rule.parse(bad))
    }

    @Test fun unusedAppsLeaveNewAndNeededOnes() {
        val day = 86_400_000L
        val now = 1000 * day
        val apps = listOf(app("old", 1, now - 70 * day), app("never", 2), app("fresh", 3, 0, now - day), app("used", 4, now - day), app("sys", 5, system = true), app("keyboard", 6))
        assertEquals(listOf("never", "old"), unused(apps, setOf("keyboard"), 60, now).map { it.pkg })
    }

    @Test fun decksAndBlur() {
        val files = index(
            file("DCIM/Screenshots/a.jpg", time = 2), file("Pictures/Screenshot_1.png", time = 3), file("DCIM/Camera/c.jpg"), file("Movies/v.mp4", 60_000_000),
            file("Movies/small.mp4"), file("Android/media/x/v.mp4", 60_000_000), file("DCIM/.hidden/Screenshot_2.png"),
        )
        assertEquals(listOf("Screenshot_1.png", "a.jpg"), deck(files, Deck.SHOTS).map { it.name })
        assertEquals(listOf("c.jpg"), deck(files, Deck.BLURRY).map { it.name })
        assertEquals(listOf("v.mp4"), deck(files, Deck.VIDEOS).map { it.name })
        fun grey(v: Int) = v shl 16 or (v shl 8) or v
        val sharp = IntArray(10_000) { if (it % 100 / 5 % 2 == 0) grey(30) else grey(220) }
        val soft = IntArray(10_000) { grey((128 + 90 * sin(it % 100 / 16.0)).toInt()) }
        assertTrue(sharpness(sharp, 100, 100) > 45)
        assertTrue(sharpness(soft, 100, 100) < 45)
    }

    @Test fun videoFactsAreRead() {
        assertEquals(1_706_702_400_000, taken("20240131T120000.000Z"))
        assertNull(taken("19040101T000000.000Z"))
        assertNull(taken(null))
        assertEquals(12.5f to -78.25f, place("+12.5000-078.2500/"))
        assertNull(place(null))
        val video = Video(file("v.mp4", 100_000_000), 60_000)
        assertEquals(100_000_000 - 46_500_000L, video.saves(Quality.HIGH))
        assertEquals(0, Video(file("v.mp4", 50_000_000), 60_000).saves(Quality.HIGH))
    }

    @Test fun watchedFoldersActLikeChatApps() {
        val day = 86_400_000L
        val now = 1000 * day
        val all = arrayOf(
            file("GBWhatsApp/Media/GBWhatsApp Images/a.jpg", 2_000_000, now - 90 * day), file("GBWhatsApp/Media/GBWhatsApp Video/b.mp4", 1, now),
            file("GBWhatsApp/Databases/msgstore.db.crypt14", 9_000_000, now - 90 * day), file("GBWhatsApp/Backups/old.zip", 9_000_000, now - 90 * day), file("GBWhatsApp/wa.db", 5),
            file("GBWhatsApp2/x.jpg"), file("Android/media/com.whatsapp/WhatsApp/Media/Stickers/s.webp", 8_000_000), file("DCIM/Camera/c.jpg", 5_000_000), file("Android/media/com.instander/Insta/i.jpg", 3_000_000), file("Pictures/Instagram/k.jpg", 4_000_000),
        )
        assertEquals(listOf("Android/media/com.instander" to 3_000_000L, "GBWhatsApp" to 2_000_001L), likelyFolders(index(*all)))
        val own = Index(roots, all.toList(), emptyList(), ChatApp.with(setOf("GBWhatsApp", "GBWhatsApp/Media/GBWhatsApp Video")))
        val found = chats(own).associate { it.app.title to it.files.map { f -> f.entry.name } }
        assertEquals(mapOf("Instagram" to listOf("k.jpg"), "GBWhatsApp" to listOf("a.jpg"), "GBWhatsApp Video" to listOf("b.mp4")), found)
        assertEquals(listOf("a.jpg"), Rule.parse("GBWhatsApp|PHOTO,DOCUMENT|60")!!.due(chats(own), emptySet(), now).map { it.entry.name })
        assertEquals(listOf("Android/media/com.instander"), likelyFolders(own).map { it.first })
    }

    @Test fun watchedFoldersOpenOnlyThemselvesForCleaning() {
        val apps = ChatApp.with(setOf("Android/data/com.gbinsta/files"))
        fun ok(rel: String, kind: Kind = Kind.CHATS) = Safety.allowed("$root/$rel", kind, roots, installed, apps)
        assertTrue(ok("Android/data/com.gbinsta/files/a.jpg"))
        assertFalse(ok("Android/data/com.gbinsta/files/Databases/a.jpg"))
        assertFalse(ok("Android/data/com.gbinsta/other/a.jpg"))
        assertFalse(ok("Android/data/com.gbinsta/files/a.jpg", Kind.LARGE))
        for (bad in listOf("", "Android", "Android/data", "Android/media", "a|b")) assertFalse(bad, canWatch(bad))
    }

    @Test fun pickerListsFoldersWithSizes() {
        val i = index(file("A/x/1.jpg", 5), file("A/2.jpg", 7), file("top.txt", 9), file("B/3.jpg", 1), dirs = listOf("A", "A/x", "A/empty", "B"))
        assertEquals(listOf("A" to 12L, "B" to 1L), folders(i, ""))
        assertEquals(listOf("A/x" to 5L, "A/empty" to 0L), folders(i, "A"))
        assertEquals(emptyList<Any>(), folders(i, "A/x"))
    }

    @Test fun watchedFolderIsNoLeftover() {
        val clutter = Clutter("[]")
        val gone = file("Android/data/com.old/files/x.dat")
        val own = Index(roots, listOf(gone), emptyList(), ChatApp.with(setOf("Android/data/com.old/files")))
        assertEquals(1, leftovers(index(gone), clutter, installed).size)
        assertEquals(0, leftovers(own, clutter, installed).size)
    }

    @Test fun renamedChatBackupsAreKept() {
        val backups = listOf("GBBackups/GBWhatsApp.zip", "Databases/msgstore.db.crypt14", "FMDatabases/x.bin", "wa_backup_1.zip", "msgstore.bak", "a/wa.db").map { file("GBWhatsApp/$it", 30_000_000) }
        assertEquals(emptyList<Any>(), likelyFolders(Index(roots, backups, emptyList())))
        val own = Index(roots, backups + file("GBWhatsApp/Media/a.jpg"), emptyList(), ChatApp.with(setOf("GBWhatsApp")))
        assertEquals(listOf("a.jpg"), chats(own).single().files.map { it.entry.name })
        // Left behind by a removed app: listed, but never ticked, or a widget would delete it for good.
        val clutter = Clutter("""[{"pkgs":["com.gone"],"mrks":[{"loc":"SDCARD","path":"gone"}]}]""")
        fun ticked(name: String) = leftovers(index(file("gone/$name"), dirs = listOf("gone")), clutter, installed).single().children.single().tick
        assertFalse(ticked("Databases/msgstore.db.crypt14"))
        assertFalse(ticked("GBBackups/x.bin"))
        assertTrue(ticked("cache/x.bin"))
    }
}
