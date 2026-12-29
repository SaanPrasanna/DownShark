# DownShark changelog

What changed in each version of the app, newest first.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.8.0] - 2026-12-29

### Added

- **Files made by a page.** Some sites build the file inside the page itself. DownShark can now save those too, also in private tabs.
- **Join video and sound.** Give a video link and a sound link and get one video. In the menu under More tools, and in the list of found files.
- **Hide part of a page.** Tap something on a page to remove it for good on that site. Bring it back in Site settings.
- **Userscripts.** Install scripts from Greasy Fork, a link or a file, or write your own. You see where a script runs and what it may do before it is installed.
- **Private DNS.** Cloudflare, Google, Quad9, AdGuard or your own address. Opens sites that are blocked by name, only inside DownShark and without a VPN.
- **Lock for saved logins.** Protect them with your fingerprint or screen lock. Passwords can now be shown and copied after unlocking.

### Changed

- **Livelier motion.** Pages glide over each other, lists come in row by row, numbers roll, buttons change shape with a small bounce.
- **Smoother progress bar.** The bar of a running download glides forward evenly, with a soft edge and a thin line.
- **Update message.** A new version now shows by itself in a sheet at the bottom, with what is new, the download progress and a "Later" button that hides it for a day.

### Fixed

- **Torrent files.** A download from a torrent file could start before the file was ready.
- **Number addresses.** Typing an address such as 192.168.1.1 opens it instead of searching for it.
- **Late updates.** A new version could stay unnoticed for a day. The app now looks when you open it, when you come back to it, and every 30 minutes while it is open.

## [1.7.1] - 2026-12-29

### Changed

- **Much smaller app.** The torrent engine is no longer inside the app. It is a 6 MB download the first time you open a torrent, and only if you want it.

## [1.7.0] - 2026-12-29

### Added

- **Website icons.** History, bookmarks, open tabs and address suggestions show the icon of each site. Sites visited before this version show a coloured letter until you open them again.
- **Updates.** The app looks for a new version once a day, shows what is new and installs it when you agree. You can also check on the About page, and switch the daily check off there.

### Changed

- **New name.** The app was called FetchDeck before and is now DownShark. Android sees it as a new app: make a backup in FetchDeck, restore it here, then remove FetchDeck. Saved passwords are not part of the backup.
- **More tools** is the new name of "Other stuffs" in the menu.

## [1.6.0] - 2026-12-29

### Added

- **Real ad blocker.** It now works with full filter lists (EasyList, EasyPrivacy, uBlock and AdGuard) that come with the app and update themselves. Before, it only knew about 30 ad companies.
- **Hidden ad boxes.** Empty ad spaces, banners and "sponsored" boxes disappear from pages.
- **Ad pop-ups and redirects.** Tabs that open when you tap something else are blocked, and the app asks when it is not sure.
- **Sites that detect ad blockers** get harmless replacements for the blocked files, so more of them keep working.
- **Direct links.** Tracking links lead straight to the real page.

### Fixed

- **AdsBypasser** works on sites that ask another site for the link, such as adshnk, and the script now updates itself.

## [1.5.1] - 2026-12-29

### Changed

- **Icons in the ⋮ menus.** Every item now has a matching icon, like in the left panel.

## [1.5.0] - 2026-12-29

### Added

- **Extension list.** In the download window, choose the file extension from a list or type your own.

### Changed

- **Faster downloads.** Every part now has its own connection to the server; before, many servers put all parts into one. The end of a file is shared between more connections, and new downloads use 16 parts instead of 8 unless you chose a number.
- **Full speed with the screen off.** Wi-Fi is kept out of its power saving mode while downloading.
- **AdsBypasser** is now called by its name in the browser menu and under Ad blocker in Settings.
- **Open source licence.** DownShark is now under the GNU General Public License, version 3. The About page shows the licence and those of the libraries the app uses.

## [1.4.0] - 2026-12-28

### Added

- **Skip waiting pages.** On link shorteners and file and image hosts known to AdsBypasser, the browser goes on to the real page by itself. Turn it on or off in the browser menu, or in Settings under Ad blocker.
- **About page.** Shows who made the app, its version, and what changed in every version. Open it from the menu on the downloads screen.

### Changed

- **Google by default.** Google is the search engine and the home page unless you chose another one.
- **Smoother transitions.** Changing screens, opening the browser and the + menu no longer hold up the animation.

### Fixed

- **Your own file extension.** The extension typed in the download window is now kept for video streams too. It names the file; it does not convert the video.
- **Tapping the address.** One tap selects the whole address, so you can type a new one at once. Leaving the field without going anywhere puts the address back.

## [1.3.0] - 2026-12-28

### Added

- **Colour for each state.** Finished downloads are green, paused ones orange and failed ones red, so the list can be read at a glance.
- **Smooth movement.** Screens fade into each other, progress glides, rows slide to their new place, and buttons give way under the finger. Turning animations off in the phone's settings turns these off too.

### Changed

- **New colours.** Deep blue on soft white, and gold on charcoal in the dark. Purple and the other colours are still in Settings under General settings, Colour.
- **App icon.** A gold arrow on charcoal, to match the new colours.

## [1.2.0] - 2026-12-28

### Added

- **Size of streams.** The list of found videos, the download editor and the download list show about how large a stream is. The editor shows it for every quality.

### Changed

- **New app icon.** A modern purple icon that fills its whole shape, without the white edge. The notification icon matches it.

## [1.1.0] - 2026-12-28

### Added

- **Refresh an expired link.** Open the page again from the download's menu, start the download there, and the old one continues where it stopped.
- **Redownload.** Download the same file again as a new entry.
- **Add to scheduler.** Pick a date and time for a download from its menu.
- **Skip the download editor.** A setting that starts downloads at once.
- **Remove finished downloads by themselves.** A setting that clears them from the list and keeps the files.
- **More in the browser menu.** Reader mode, page source, print, save page, add to home screen, and clear the data of one website.
- **Search in settings.** Type a word to see only the matching settings.

### Changed

- **New layout.** The app opens on the downloads, with tabs, a side drawer, a + button and menus that are quick to reach. Browser tabs open from the left and bookmarks from the right.
- **Settings in pages.** Settings are grouped into pages instead of one long list.
- **Queue order.** Downloads start in the order of the list, and Move up and Move down change it.

## [1.0.0] - 2026-12-28

### Added

- **Browser that finds videos.** It lists the video and audio files and streams of a page, with tabs, bookmarks, history, private windows and an ad blocker.
- **Fast downloads.** Up to 32 parts for each file, pause and resume, speed limits, a queue and automatic retries.
- **Streams saved as MP4.** HLS and DASH videos, with a choice of quality, sound track and subtitles.
- **Torrents.** Magnet links and torrent files, with a choice of files.
- **Automation.** Daily hours, battery and Wi-Fi rules, batch links and a link grabber.
- **Themes, languages and backup.** Light, dark and black themes, five languages, and saving or restoring your data.
