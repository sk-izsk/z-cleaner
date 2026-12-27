# z-cleaner plan

Status: built. What is tested and what is not is listed at the end.

## What it is

An Android cleaner that works on a normal phone, does more with ADB, and does the most with root. No ads, no account, no paywall. It shows what it will remove before it removes it, and your own files can be undone.

- Package `com.zsk.zcleaner`, Android 8.0 (API 26) and newer, target API 37
- Licence GPL-3.0, because it reuses SD Maid SE code
- Meant for a signed APK on GitHub, like z-azan and z-awake

## What each access level can do

| Job | Normal | ADB (Shizuku) | Root |
|---|---|---|---|
| Chat media, duplicates, large files, old APKs, empty folders | Yes | Yes | Yes |
| Leftovers from removed apps | Shared storage | Also `Android/data` and `Android/obb` | Also private app data |
| App caches, shared part | One Android prompt for all apps | No prompt | No prompt |
| App caches, private part | Optional auto-tap (accessibility) | Android's cache trim for all apps, then checked | Deleted directly, one app at a time |
| Memory: see totals | Yes | Yes | Yes |
| Memory: see and close other apps | No, opens App info instead | Yes | Yes |
| Freeze or uninstall apps | Uninstall only | Freeze, and remove preinstalled apps for your user | Same as ADB |
| System logs, crash reports | No | No | Yes |

Android limits that shape this:

- **Memory.** Since Android 14 a normal app cannot close other apps. The Memory screen says so and offers ADB. Android also reopens what it needs, so the app never promises a faster phone.
- **App caches over ADB.** Android's trim command can report success and free nothing, and there are reports of this on Android 16 and 17. The app measures cache size before and after and shows only what was really freed.
- **Auto-tap.** Android 17 blocks accessibility for cleaners when Advanced Protection is on. It stays an optional fallback.
- **Chat apps differ.** WhatsApp media is reachable normally. Most of Telegram's sits in `Android/data`, so it needs ADB. Signal keeps media encrypted inside the app, so only its cache can be cleared.

## Features

**Version 1**
1. Scan and clean: caches, leftovers, install files, logs, empty folders. Safe items are ticked. Your own files never are.
2. Chat media: WhatsApp, WhatsApp Business, Telegram, Messenger, Viber, WeChat. Split by photos, videos, voice notes and documents. Filter by age, size and sent.
3. Duplicates: exact, close and similar, across gallery and chat folders. Keeps the best copy, and you can pick another.
4. App caches: every app by size, with apps you can exclude.
5. Memory: usage, idle apps, close selected.
6. Apps tab: size, last used, uninstall, freeze, clear cache.
7. Storage tab: what fills the phone, and large files.
8. Bin: your files go here for 30 days with undo. Space is freed when the bin is emptied, and the app says so.
9. Widgets: large, square memory, four quick buttons and a strip, plus two Quick Settings tiles. They clean only the safe group.
10. Scheduled scan with a notification. Automatic cleaning of the safe group is off by default.
11. Settings: theme, access, excluded folders and apps, schedule.

**Later, if you want them:** video and photo compression, swipe to sort photos, cloud backup of settings.
**Left out:** antivirus, battery or game "boosters", ads, analytics.

### Choosing what to clean

Every kind of clutter opens the same way, as deep as Android lets us see:

- **Group, item, part, file.** For example App caches, Instagram, Videos, then the single files. Chats go app, type, file. Duplicates go group, photo.
- Tick or untick at any level. A dash means only part of it is picked, and the total updates at once.
- All and None on every list. Long-press a file to preview it before deciding.
- **Never clean this** on any app, folder or file. It is remembered for every scan, widget and schedule, and can be undone in Settings.
- Choices are optional. Pressing Clean without opening anything removes only the safe group.

Limit: an app's private cache cannot be opened without root. Auto-tap can still clear it app by app. Android's trim over ADB hits all apps at once, so it runs only when no app is unticked or set to never clean; otherwise z-cleaner uses auto-tap or leaves the private part alone and says so.

## Design

Same family as z-awake: Material 3 Expressive, Google Sans Flex, grouped rows, wavy progress.

- **The clutter shape.** Each bump is one kind of clutter, sized by how much there is. Scanning grows the bumps, unticking sinks one, cleaning flattens them. A clean phone is a plain circle.
- **Colour.** Follows the wallpaper on Android 12 and newer. Otherwise Soap (default), Sky, Leaf, Sand.
- **Brightness.** Auto (default) follows the phone's light or dark setting and changes with it. Light and Dark stay fixed. "Pure black when dark" uses true `#000000` for AMOLED and works with Auto too. Widgets follow the same choice.
- **Mint means done.** It appears only when something is really finished or connected.
- **Motion by screen:** the Scan card grows to fill the screen, cache bubbles pop and close the gap, duplicates slide into the kept photo, memory bars drop, access rings grow by level.
- **Widgets move in steps.** Android widgets cannot run free animation, so the shape changes frame by frame.
- **Accessibility.** With "Remove animations" on, everything jumps to its end state. 48dp targets, TalkBack labels, large text.

## Reusing SD Maid SE

[SD Maid SE](https://github.com/d4rken-org/sdmaid-se) is about 185,000 lines in 26 modules.

| Way | Trade-off |
|---|---|
| Fork it and change the look | Most features at once, but every screen needs rebuilding and we carry all 26 modules |
| **New app, take its engines (chosen)** | Our own small app and design, with the parts that took them years |
| Write everything ourselves | Allows another licence, but the app database alone is not worth redoing |

What we take:

- The database that says which folder belongs to which app (3,335 entries)
- The rules for hidden caches, thumbnails, ads, analytics and crash files
- Path rules for WhatsApp, Telegram, Viber and WeChat
- The similar-photo comparison
- The way it checks that a cache trim really worked
- The auto-tap steps for each phone brand, starting with your phone's brand

Rules we must follow: z-cleaner's source stays public under GPL-3.0, copied files keep a note of origin and what changed, and Settings and README credit SD Maid SE and d4rken. Its icons, mascot, animations, documentation, store texts and translations are not covered by the licence, so we take none of them.

## How it is built

One module, plain Kotlin and Compose, wired by hand like z-azan. No Hilt.

- Same versions as z-awake: AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00, Material 3 1.5.0, Navigation 3, Glance, WorkManager, DataStore, Room
- One new library: the Shizuku API (MIT). Root uses the phone's own `su`
- Room holds two things: the bin's contents, and photo fingerprints so a second scan is fast
- One `clean(items)` function does every deletion, so the safety rules live in one place

```
com.zsk.zcleaner
  scan/     one file per kind of clutter
  clean/    deletion, bin, safety rules
  access/   normal, Shizuku, root
  ui/       theme, clutter shape, one file per screen
  widget/   widgets and Quick Settings tiles
```

### Safety rules, tested before any screen uses them

- Delete only paths a scan returned, and check each again right before deleting
- Never follow links out of a folder. Never touch a storage root, `DCIM` itself or another app's non-cache data
- Personal files go to the bin. Only caches, logs and leftovers are deleted at once
- Never close the keyboard, launcher, phone, playing media or z-cleaner itself
- At least one photo in every duplicate group always stays
- Commands for ADB and root get paths as separate arguments, never pasted into a command line

## What testing on a phone changed

Tested on a vivo I2401 with Android 17, not rooted.

- `pm clear --cache-only` hangs and frees nothing over ADB, so it is not used. Every command has a time limit.
- WhatsApp with more than one account keeps media in `WhatsApp/accounts/<id>/Media`. Both layouts are read.
- `LOST.DIR` can hold the only copy of a rescued file, so it is never treated as junk.
- Install files go to the bin like personal files, because some cannot be downloaded again.

## Tested and not tested

| Part | State |
|---|---|
| Scan, clean, bin, undo, chats, duplicates | Tested on the phone inside a folder of dummy files |
| Scan of real storage | Tested, read only |
| Themes, 150% text, landscape, widgets, Clean tile | Tested on the phone |
| Single ADB commands (close, freeze, list, delete) | Tested from a computer |
| Shizuku inside the app: scan, delete one cache, close, freeze, chat files in `Android/data` | Tested on the phone with a dummy app and dummy files |
| Android's cache prompt and cache trim | Not run, they clear every app |
| Auto-tap | Not tested, needs accessibility access |
| Root | Not tested, no rooted phone |

## Before a public release

- Back up the release key and `keystore.properties` (see README)
- Google is rolling out developer verification for apps installed outside Play, worldwide in 2027. Register once as a developer, or install over ADB
- Google Play is not a goal. Its rules for all-files and accessibility access are strict, and approval is not certain
