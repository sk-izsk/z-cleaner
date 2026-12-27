# z-helm

Cleans and looks after your Android phone, and your other phones and TVs over Wi-Fi. For Android 8 and newer. It works on a normal phone, does more with ADB, and does the most with root. No ads, no account, no tracking.

It was called z-cleaner until version 2.0. Updates install over the old app.

<p>
<img src="docs/home.png" width="19%" alt="Home screen with free space and the Scan button">
<img src="docs/found.png" width="19%" alt="Scan result with safe items ticked">
<img src="docs/chats.png" width="19%" alt="Chat media sorted by type">
<img src="docs/duplicates.png" width="19%" alt="Three copies of a photo, one marked Keep">
<img src="docs/done.png" width="19%" alt="Result page saying 13 MB back">
</p>

## What it does

- **Scan and clean** app caches, folders left by removed apps, install files, logs and empty folders
- **Chats**: photos, videos, voice notes and documents from WhatsApp, WhatsApp Business, Telegram, Messenger, Viber and WeChat, plus what Instagram, Snapchat, Signal, Discord and Slack saved to the phone. Filter by app, type, age and size
- **Images, videos, audio and documents**: every file of one type in one list, newest or largest first. Hold one to open it
- **Duplicates**: exact, close and similar photos across the gallery and chat folders
- **Memory**: see what is idle and close it (ADB or root)
- **Apps**: size, last used, uninstall, freeze, and a list of the ones you stopped opening
- **Storage**: what fills the phone, what grew since last week, files over 100 MB, and what you got back each month
- **Swipe to clean**: screenshots, blurry photos and big videos one by one, left for the bin and right to keep
- **Shrink videos**: makes a smaller copy and keeps date, place and sound. The original waits in the bin
- **Chat rules**: old photos, videos, audio or documents of a chat app go to the bin once a day, if you turn that on
- **Watched folders**: point it at the folder of a modded or unknown app, and it is treated like any chat app. Message backups are left out
- **Low space warning** with a Clean button
- **Other devices**: connect phones and TVs on your Wi-Fi, several at once (see below)
- Four home screen widgets, two Quick Settings tiles, and a daily or weekly check

Open any list as deep as single files and choose what goes. "Never clean" on an app, folder or file is remembered everywhere.

## Other devices

Turn on Wireless debugging on a phone, or USB and Network debugging on a TV, and it shows up in Settings, Other devices. Then you can:

- scan and clean it with the same rules, with a bin on that device
- force stop, freeze or uninstall apps, preinstalled ones too, and bring them back. What the device needs to run is locked
- see all its images, videos, audio or documents, open them, copy them here or move them to its bin
- look through its folders and copy files both ways
- install APK files and bundles (`apks`, `xapk`, `apkm`)
- take a screenshot, restart it or turn it off
- on a TV: use a remote control with typing, vibration and a live picture

z-helm has Android's internet permission, because Android asks for it for any network connection. It uses it only for the devices you choose, and refuses addresses outside private networks. Turn debugging off on a device when you no longer need it.

## What it will not do

- Your own files are never ticked for you. They go to a bin for 30 days, with undo
- One photo of every duplicate group always stays
- Widgets, tiles and the schedule touch only caches, logs and leftovers. Only a chat rule you set moves chat files, and only to the bin
- Closing apps does not make a phone faster, and z-helm does not claim it does

## Access

| Job | Normal | ADB | Root |
|---|---|---|---|
| Chats, duplicates, large files, install files | Yes | Yes | Yes |
| Shared app caches | Android asks once for all apps | No question | No question |
| Private app caches | Auto-tap, one app at a time | All apps together | One app at a time |
| Files in `Android/data` | No | Yes | Yes |
| Close and freeze apps | No | Yes | Yes |
| System crash reports | No | No | Yes |

On Android 11 and newer z-helm connects to the phone's own Wireless debugging: pair once with the code Android shows, no computer and no other app needed. After a restart it turns Wireless debugging on and connects again by itself, once the phone is on a Wi-Fi you allowed for it. Without Wi-Fi there is no ADB this way. [Shizuku](https://shizuku.rikka.app) still works too, and is the way on Android 8 to 10. **Root, auto-tap and clearing the private caches of all apps together have not been tested on a phone yet.** [PLAN.md](PLAN.md) lists what has.

## Build

Needs JDK 17 or newer and the Android SDK (platform 37).

```bash
JAVA_HOME=/path/to/jdk ANDROID_HOME=/path/to/sdk ./scripts/build-apk.sh :app:testDebugUnitTest
```

The APK lands in `dist/z-helm-debug.apk`. After a change to `tools/helper/Keys.java`, run `./scripts/build-helper.sh`. For a signed release, add a `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, then run `./scripts/build-release.sh`. Git ignores that file and every keystore. Keep a backup of both: updates must use the same key.

To try the debug app without risking real files, point it at a folder that stands in for shared storage. It stays set until you pass `off`.

```bash
adb shell am start -n com.zsk.zcleaner.debug/com.zsk.zcleaner.ui.MainActivity --es sandbox /sdcard/some-test-folder
```

## Credits

z-helm reuses parts of [SD Maid SE](https://github.com/d4rken-org/sdmaid-se) by d4rken and contributors (GPL-3.0, commit `066df15`): the database of app folders, the cache rules, the chat paths and the photo comparison. The files in `app/src/main/assets/sdmaid` are copied from it, with two wrong folder owners corrected; the Kotlin that reads them was rewritten. SD Maid SE is not involved in this app and does not support it.

Other devices follows [Tellyscope](https://github.com/man15h/tellyscope) (GPL-3.0) for connecting, for its list of apps a TV needs, and for the key helper in `tools/helper`. The notes on TV apps come from [CleanMyTV](https://github.com/wingedpanther/cleanmytv) and cleanyourtv (MIT, see `app/src/main/assets/tv/LICENSE.txt`). ADB itself is [Kadb](https://github.com/flyfishxu/Kadb) (Apache 2.0) with spake2-java (GPL-3.0).

Google Sans Flex is used under the SIL Open Font License. Shizuku API is by RikkaApps (MIT).

## Licence

[GPL-3.0](LICENSE.md)
