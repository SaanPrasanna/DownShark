# DownShark

[![Latest release](https://img.shields.io/github/v/release/SaanPrasanna/DownShark?sort=semver)](https://github.com/SaanPrasanna/DownShark/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/SaanPrasanna/DownShark/total)](https://github.com/SaanPrasanna/DownShark/releases)
[![Build](https://github.com/SaanPrasanna/DownShark/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/SaanPrasanna/DownShark/actions/workflows/build.yml)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84?logo=android&logoColor=white)](https://github.com/SaanPrasanna/DownShark/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)

Free and open-source video downloader and download manager for Android. Its built-in browser finds the video and audio on
web pages, blocks ads, runs userscripts and skips the waiting pages of link shorteners. It also downloads HLS and DASH streams and torrents.

**[Download the newest APK](https://github.com/SaanPrasanna/DownShark/releases/latest)** (Android 10 or newer). Most phones need the `arm64-v8a` file.

An open-source alternative to 1DM+. Not affiliated with or endorsed by 1DM; the name belongs to its owner.

- `engine/`: plain Kotlin, no Android code. Probing, parallel downloads, HLS and DASH, subtitles, site rules, Mega, torrents, link grabber, private DNS, userscript rules, schedule, queue, saved state. Tested on the PC.
- `app/`: Android app (Compose UI, WebView detection, foreground service, MP4 conversion, ad blocker, userscripts, backup, themes, languages).
  `HomeScreen` = start screen, `BrowserScreen`, `SettingsScreen`, `Dialogs` (download editor), `Shell` = shared bars and side panels.
- `tools/languages.tsv`: translations. Edit it, then run `python tools/languages.py`. The app shows English where a text is missing.

## Build

Needs JDK 21 and the Android SDK (path in `local.properties`).

    ./gradlew :engine:test            # engine tests (Windows: the torrent tests use the Windows library)
    ./gradlew :engine:test -Plive="https://…"   # also ask real sites; space-separated links
    ./gradlew :app:assembleRelease    # app/build/outputs/apk/release/
    adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk

Almost all phones need the `arm64-v8a` file; `universal` fits every supported processor but is larger.
A build made this way is signed with the debug key of the computer it was made on, so it cannot be installed over a
downloaded release, or the other way round.

## Releases and updates

- `.github/workflows/build.yml` runs the engine tests and builds the APKs for every push and pull request.
- `.github/workflows/release.yml` runs when a tag such as `v1.7.0` is pushed. The tag has to match `versionName`. It tests,
  builds, signs the APKs with the release key and publishes them with the notes from `CHANGELOG.md`.
- The app asks GitHub for the newest release when it opens and every 30 minutes while it is on screen, checks the SHA-256 of what it downloads, and leaves the signature
  check and the installation to Android.
- Repository secrets: `SIGNING_KEYSTORE` (base64) and `SIGNING_PASSWORD`. In a fork, use your own key
  and change `REPOSITORY` in `Updater.kt`.

Files are saved in `Download/DownShark` unless another folder is chosen in Settings.

## Licence

Copyright (C) 2026 Sandun Prasanna

DownShark is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License
as published by the Free Software Foundation, version 3. It comes with no warranty. See `LICENSE` for the full text.

Download only what you have the right to download.

## Other people's work in the app

The copyright above covers only DownShark's own work. The parts below belong to their authors. They are included with
credit, keep their own licences, and can be combined with DownShark under GPL-3.0. The licence texts are in
`app/src/main/assets/` (GPL-3.0 in `LICENSE`) and in the app under About > Licences.

| Part | Authors | Licence |
|---|---|---|
| [uBlock Origin](https://github.com/gorhill/uBlock) helper scripts and replacement files | Raymond Hill and contributors | GPL-3.0 |
| [uBlock filters](https://github.com/uBlockOrigin/uAssets) | uBlock Origin contributors | GPL-3.0 |
| [EasyList and EasyPrivacy](https://easylist.to/) | The EasyList authors | GPL-3.0 or CC BY-SA 3.0 |
| [AdGuard Mobile Ads filter](https://github.com/AdguardTeam/AdguardFilters) | AdGuard Software Ltd | GPL-3.0 |
| [AdsBypasser](https://adsbypasser.github.io/) 8.35.0, unchanged; run by `Bypass.kt` | AdsBypasser Team | BSD-3-Clause |
| [libtorrent4j](https://github.com/aldenml/libtorrent4j) | Alden Torres and contributors | MIT |
| [libtorrent](https://libtorrent.org/), inside libtorrent4j | Arvid Norberg and contributors | BSD-3-Clause |
| Boost and OpenSSL, inside libtorrent | Their contributors | BSL-1.0 and Apache-2.0 |
| OkHttp, Kotlin, kotlinx.coroutines, kotlinx.serialization, AndroidX (Compose, WebKit, Media3) | Square, JetBrains, Google and contributors | Apache-2.0 |

## Version

`versionName` (x.y.z) and `versionCode` are in `app/build.gradle.kts`. Every change users notice goes under `[Unreleased]` in
`CHANGELOG.md`; the release build stops if its version has no dated entry. Then run the engine tests, build the release and install it.

## Not supported

- DRM-protected video, by design.
- YouTube: detection is switched off there.
- Live streams that have not ended, and DASH streams with several periods.
- Media requested by a page's service worker.
- X/Twitter and Instagram have no rule of their own; only the browser's normal detection applies.
- MP3: sound is saved unchanged as M4A or WebM.
- Turning Wi-Fi off after downloading: Android 10 and later do not let apps do it.
- A login for a SOCKS5 proxy while browsing (WebView cannot send one). Downloads can.

- Not built yet: limits per website, floating window, playing a video before downloading, a list of saved
  pages, a log page, own theme colours.

## Things that are easy to break

- `MediaFinisher`: use Media3's extractor, not the platform `MediaExtractor` (it corrupts AAC from MPEG-TS), and keep
  the `AnnexB.longStartCodes` calls (without them the header or frames are damaged). Open `content:` files through a
  descriptor; through their address no samples are found. Always play or decode the result; it can look fine and be broken.
- `TsJoiner`: plain concatenation of MPEG-TS segments loses a frame or two at every join.
- `Sniffer`: a page starts at `navigating()`, not at the WebView's "page started" event, which can arrive late.
- `DownloadManager`: `save()` must not run before the saved list is loaded, and everything the `loaded` job uses must be declared above it.
- `Torrents`: an alert's contents are freed when the callback returns; copy them inside it, or the whole app crashes.
  Lookups and downloads of the same torrent must not overlap (`lookups`).
- `FilterEngine` reads EasyList and uBlock filters; `assets/adblock/page.js` applies them inside pages. Refresh the copies in
  the app with `node tools/adblock.mjs` (not needed for users: the app updates its own lists).
- `Tabs`: never load or destroy a tab inside a WebView callback that reports about it; use `later {}`. WebView crashes otherwise.
- `Sites`: these rules follow the websites and stop working when a site changes. Check them with `-Plive`.
- `MainActivity.showBrowser()` restores the saved tabs before opening one. Opening a tab first would overwrite them.
- Back: `BackHandler`s of the activity must be composed before the screens, or an open panel cannot close itself.
- Building with `-Pandroid.injected.build.abi` puts the APK in `intermediates/`, not in `outputs/`.
- `proguard-rules.pro`: the torrent library's classes are looked up by name from native code.
