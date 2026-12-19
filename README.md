> **This is Sedate TV**, an unofficial fork of [Tiviate](https://github.com/Amitk2108/tiviate) by Amitk2108, kept
> by rburns51. It is not made or supported by Tiviate's developer: please do not send him reports
> about Sedate TV. Like Tiviate, it is free software under the GNU GPL v3.0 (see [LICENSE](LICENSE)); all credit for
> Tiviate itself, below, stays with its author and contributors. Sedate TV builds with `gradle -Psedate`.

<div align="center">

# Tiviate

**A fast, modern live-TV player for Android TV, Fire TV, phones and tablets — for your own IPTV subscription.**

Free and open-source IPTV player · a TiviMate alternative where every feature is free

TV, phone and tablet · remote and touch · M3U links · Xtream Codes · Stalker portals · full TV guide · 41 languages · every feature free

[![GitHub stars](https://img.shields.io/github/stars/Amitk2108/tiviate?style=flat&logo=github&label=stars&color=yellow)](https://github.com/Amitk2108/tiviate/stargazers)
[![Downloads](https://img.shields.io/github/downloads/Amitk2108/tiviate/total?label=downloads&color=brightgreen)](https://github.com/Amitk2108/tiviate/releases)
[![Latest release](https://img.shields.io/github/v/release/Amitk2108/tiviate?label=latest&color=blue)](https://github.com/Amitk2108/tiviate/releases/latest)
[![Forks](https://img.shields.io/github/forks/Amitk2108/tiviate?style=flat&label=forks)](https://github.com/Amitk2108/tiviate/network/members)
[![Licence: GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue.svg)](LICENSE)
![Platform: Android TV · Fire TV · Phone · Tablet](https://img.shields.io/badge/platform-Android%20TV%20%C2%B7%20Fire%20TV%20%C2%B7%20Phone%20%C2%B7%20Tablet-3ddc84.svg)
![Min Android 7.0](https://img.shields.io/badge/Android-7.0%2B-informational.svg)
[![Made by Amit Kumar](https://img.shields.io/badge/made%20by-Amit%20Kumar-ff69b4.svg)](https://github.com/Amitk2108)
[![Follow @Amitk2108 on GitHub](https://img.shields.io/github/followers/Amitk2108?label=follow%20%40Amitk2108&style=social)](https://github.com/Amitk2108)

Used on thousands of TVs and phones. If Tiviate is useful to you, **[give it a ⭐ on GitHub](https://github.com/Amitk2108/tiviate)**: it helps
others find it.

[![Watch Tiviate in 60 seconds](docs/video/tiviate-launch.jpg)](https://amitk2108.github.io/tiviate/video/tiviate-launch.mp4)

**▶ [Watch Tiviate in 60 seconds](https://amitk2108.github.io/tiviate/video/tiviate-launch.mp4)**

[Website](https://amitk2108.github.io/tiviate/) · [Download](#-download) · [Features](#-features) · [Screenshots](#-screenshots) · [Remote control](#-remote-control) · [Build](#-building-from-source) · [Community](#-community) · [Support](#-support-tiviate) · [Contributing](CONTRIBUTING.md) · [Legal](#%EF%B8%8F-legal)

</div>

> [!IMPORTANT]
> **Tiviate is a player only.** It does not provide, sell, host or store any channels, playlists, streams or
> subscriptions, and it never did. You add the subscription you already have from your own provider.
> Everything you watch — channels, guide data and logos — comes straight from that provider to your TV.
> See [Legal](#%EF%B8%8F-legal).

---

## 📸 Screenshots

All screenshots were taken on an Android TV emulator with Tiviate's **test playlist**: made-up channels
("Aurora News", "Beacon Sports"…), the project's own test video and a generated guide. No real broadcaster
content is shown. Movies & Series shows the Blender Foundation's open films (CC-BY) with drawn posters, and
Sports a made-up scoreboard.

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/18-sports.png" alt="Sports with scores"><br><sub><b>Sports</b> (new) — live scores, your teams first, the channels that show each game</sub></td>
    <td align="center"><img src="docs/screenshots/20-settings-sports.png" alt="Settings, Sports"><br><sub><b>Settings → Sports</b> (new) — scores on or off, your leagues and teams</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/13-movies-series.png" alt="Movies & Series"><br><sub><b>Movies &amp; Series</b> — the highlighted title, Continue watching</sub></td>
    <td align="center"><img src="docs/screenshots/15-film-page.png" alt="A film's page"><br><sub><b>Film page</b> — ratings, cast, Resume, Trailer, My list</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/16-series-page.png" alt="A series' page"><br><sub><b>Series page</b> — seasons and episodes with pictures</sub></td>
    <td align="center"><img src="docs/screenshots/17-library-groups.png" alt="Manage groups"><br><sub><b>Manage groups</b> (new) — hide the films and series groups you don't want</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/screenshots/19-app-icon.png" width="50%" alt="App icon"><br><sub><b>App icon</b> (new) — eight to choose from</sub></td>
  </tr>
</table>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/02-tv-guide.png" alt="TV guide with live preview"><br><sub><b>TV guide</b> — live preview, minutes left, playing channel marked in green</sub></td>
    <td align="center"><img src="docs/screenshots/06-player-options.png" alt="Player options"><br><sub><b>Player options</b> (OK) — current value under every tile</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/03-groups.png" alt="Groups"><br><sub><b>Groups</b> (Left) — icons and channel counts</sub></td>
    <td align="center"><img src="docs/screenshots/05-fullscreen-info.png" alt="Info bar"><br><sub><b>Info bar</b> — now/next, progress, stream badges</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/07-channel-list.png" alt="Channel list"><br><sub><b>Channel list</b> with what's on now</sub></td>
    <td align="center"><img src="docs/screenshots/04-menu.png" alt="Side menu"><br><sub><b>Side menu</b> (Left again) — Search, TV, Settings</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/09-settings-playlists.png" alt="Playlists"><br><sub><b>Playlists</b> — account status, expiry, connections</sub></td>
    <td align="center"><img src="docs/screenshots/10-settings-appearance.png" alt="Appearance settings"><br><sub><b>Appearance</b> — colours, fonts, clock, screens</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/11-settings-playback.png" alt="Playback settings"><br><sub><b>Playback</b> — buffer, decoders, subtitles, surround</sub></td>
    <td align="center"><img src="docs/screenshots/12-about.png" alt="About"><br><sub><b>About</b> — who made it, licence and legal notice</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/01-welcome.png" alt="Welcome"><br><sub><b>First start</b> — add your playlist</sub></td>
    <td align="center"><img src="docs/screenshots/08-settings-general.png" alt="General settings"><br><sub><b>General settings</b></sub></td>
  </tr>
</table>

---

### 📱 On phones and tablets

<table>
  <tr>
    <td align="center"><img src="docs/img/phone-home.webp" width="200" alt="Phone: video on top, groups and channel list"><br><sub><b>Phone</b> — video, groups, channels</sub></td>
    <td align="center"><img src="docs/img/phone-guide.webp" width="200" alt="Phone TV guide"><br><sub><b>Touch TV guide</b></sub></td>
    <td align="center"><img src="docs/img/phone-programme.webp" width="200" alt="Programme details with Watch"><br><sub><b>Tap a programme</b> → Watch</sub></td>
    <td align="center"><img src="docs/img/phone-settings.webp" width="200" alt="Phone settings"><br><sub><b>Settings</b> on a phone</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/img/phone-library.webp" width="200" alt="Movies & Series on a phone"><br><sub><b>Movies &amp; Series</b> on a phone (new)</sub></td>
    <td align="center" colspan="2"><img src="docs/img/phone-sports.webp" width="200" alt="Sports on a phone"><br><sub><b>Sports</b> with scores, at the top of Search (new)</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/img/tablet-home.webp" width="300" alt="Tablet held upright"><br><sub><b>Tablet</b> — what's next beside each channel</sub></td>
    <td align="center" colspan="2"><img src="docs/img/phone-options.webp" width="420" alt="Fullscreen with every player option"><br><sub><b>Fullscreen</b> — every player option, as on TV</sub></td>
  </tr>
</table>

---

## 📥 Download

Get the latest signed APK from the **[Releases page](https://github.com/Amitk2108/tiviate/releases)**
(`Tiviate-<version>.apk`). One APK runs on Fire TV (Fire OS 7 and 8), Android TV / Google TV boxes and
TVs, and Android phones and tablets. Each gets its own layout: the TV app with the remote, and touch layouts on
phones and tablets that change when you turn the device.

### Install on a Fire TV or Android TV

**With the Downloader app (no computer):**
1. On the TV: *Settings → My Fire TV → Developer options* → turn on **Apps from unknown sources** (for
   Downloader). If Developer options is missing: *Settings → My Fire TV → About* → press OK on the device
   name 7 times.
2. Install **Downloader** from the Amazon Appstore, open it and enter the code **`5556077`** (or the address
   **`amitk2108.github.io/tiviate/apk`**). Both always download the newest Tiviate.
3. Install, then open **Tiviate** from your apps.

**With a computer (adb):**
1. On the TV, also turn on **ADB debugging**, and note the IP address (*Settings → My Fire TV → About → Network*).
2. On the computer:
   ```bash
   adb connect <TV-IP>:5555
   adb install -r Tiviate.apk
   ```
   Accept the "Allow USB debugging?" prompt on the TV the first time.

### First start

Pick how your provider gave you the playlist — **M3U link**, **Xtream Codes** (server, username,
password) or a **local `.m3u` file** — and Tiviate loads the channels, groups and TV guide by itself.
Your login is saved on the TV only and can be edited or removed in *Settings → Playlists*.

Typing with the remote is slow: **Easier with your phone** on the same screen shows a QR code. Scan it with your
phone (same Wi-Fi), and send the login, a link or an M3U file from the phone; the playlist then loads on the TV.

---

## ✨ Features

Every feature is free. There is no premium version, no account, no activation and no ads.

### 🆕 Watch more
- **Catch-up**: programmes that already aired play from the provider's archive (↺ in the TV guide, a clock after the
  channel's name in the channel list); Huawei/ZTE
  `playseek` links, and an option to try catch-up on channels whose playlist doesn't announce it
- **Sports**: the games on now and later today from your TV guide, one OK from playing (or a reminder); turn on
  **scores and fixtures** (Settings → Sports, off by default) for live scores, yesterday to tomorrow, in the leagues
  you pick, with the channels that show each game (*SHOWING IT* / *MAYBE*), and follow your teams; football down to
  the lower divisions, cups and international tournaments, rugby, golf, NASCAR and more; **game details** (line-ups,
  goals and cards, form, the league table), **spoiler-free scores**, **best quality first** and a **preview** of a game
  while you choose (each off until you turn it on); your provider's **event channels** (LIVE EVENTS, PPV) named after
  their game, and **Live events only**; don't watch sports? **Show Sports** off takes it out of the menus
- **Radar**: what started in the last half hour and what starts in the next two, across your channels, by kind
  (sports, movies, series, news, kids, documentaries), from your own TV guide
- **Movies & Series** for Xtream accounts and M3U links from Xtream panels: a large picture of the highlighted
  title, rows (Continue watching, Recently added, My list, Favorites, one per group), search, sorting and genres;
  pages with backdrop, trailer, cast, seasons and episodes with pictures; resume where you stopped, **Continue
  watching offers the next episode** (hold OK to remove a card), the next episode plays by itself (with *Still
  watching?* after three in a row), skip intro, "New episodes" badges, **hide the groups you don't want** or **put them in your own order**, and the
  sound and subtitles you chose are kept per title; **download** films and episodes, and a **Speed** button (0.5×–2×, with 1.1×, 1.15× and 1.2×; also for archive programmes)
  (both off until you turn them on)
- **Play from another playlist**: a channel that can't play plays from the same channel in your other playlists
- **Optional extras with your own free keys** ([how to get them](docs/API_KEYS.md)): IMDb and Rotten Tomatoes
  ratings, cast pages, **Top 10 today**, **Because you watched…** and subtitles from the internet
- **Recording**: the channel you watch, or programmes from the TV guide, to the device or a **USB drive**, starting
  early and ending late by the minutes you choose
- **Rewind live TV** on any channel (off by default): Tiviate keeps the last 15 minutes to 2 hours on the device
- **Profiles** (off by default): each person's own favourites, recent channels, Continue watching, My list and teams,
  and a **kids profile** that shows only the groups you choose and needs the PIN to leave
- **Multi-view**: up to **four channels** at once, as four equal pictures or **one big and three small** (*Make main
  picture* swaps them); the selected one has the sound; never more streams than your account allows
- **Parental control**: a PIN for chosen channels, groups and Settings; stay unlocked for a while or ask every time,
  a pause after five wrong PINs, and a **recovery word** for a forgotten PIN
- **Reminders** for programmes still to come (1–15 minutes early, with a countdown; Settings lists them); **search**
  finds later programmes, the archive, films and series, keeps your recent searches and the programmes you watched
  (replay them from catch-up), with a **voice search** button where the device can listen
- **TV guide time offset** for guides in the wrong time zone
- **DRM channels**: Widevine, ClearKey and PlayReady from `#KODIPROP` lines (the provider's licence server or keys
  from your playlist), and **DASH (.mpd)** streams

### 📱 Phones and tablets
- **Touch everywhere**: tap, long-press and scroll on every screen, with haptic feedback
- The layout follows the device: **TV**, **phone** or **tablet**, and changes when you turn it
- **Phones**: video on top, what's on now, and below it **Channels · This channel · TV guide** (the video keeps
  playing while you browse; tap a channel's logo for its programmes), and a bottom bar (Live, TV guide, Search,
  Settings); turn the phone for **fullscreen**, even with auto-rotate off if you like (Settings → Playback)
- **Touch TV guide**: drag through time, tap a programme for details and *Watch*
- **Options** on the video opens every player option, as on TV
- **Tablets**: upright like a phone with what's next beside each channel; sideways like the TV app, with touch
- Works with **gesture navigation** and **three-button navigation**; edge to edge, clear of the camera cut-out

### 📺 Playback
- Media3 (ExoPlayer) engine with **hardware decoding** and automatic software fallback
- **AC3 / E-AC3 / DTS** sound on TVs that can't decode it, through the bundled FFmpeg audio decoder
- **Keep playing in the background** on phones and tablets (off by default), with play/pause and stop in the notification
- **Fast channel start**; the last picture stays on screen while the next channel loads (or a black screen, if you prefer)
- **One video surface for the whole app** — no black flash between fullscreen and the guide; the picture glides between the two
- **Auto-reconnect** with backoff, a frozen-stream watchdog and clear error messages (channel down at the provider, account busy elsewhere, access denied, no connection, unsupported format) with *Try again / Next channel / Other player*
- **Buffer size** (small → very large), software video and audio decoders, tunnelled playback, refresh-rate matching,
  an **audio passthrough** switch and a **UDP proxy** (udpxy) for multicast channels
- **Pause live TV**, then *Back to live*
- **Audio tracks**, "use this language for all channels", **surround** preference
- **Subtitles**: per channel or for all channels, follow the TV's caption style, **closed captions (CC)** on channels that carry them; **English channels get subtitles by default**, Hindi and other channels don't (switchable)
- **Audio sync** (−500 to +500 ms), per channel or for all
- **Display mode** (Fit, Stretch, Fill, 16:9, 4:3) and **zoom**, per channel or for all
- **Video quality** (automatic or a fixed resolution), **stats** overlay (codec, bitrate, buffer, dropped frames)
- **Sleep timer**, **picture-in-picture** (option card, or on the Home button), always-open-in-another-player
- **Screen off** for music channels: the picture goes black, the sound goes on, any button brings it back
- **Android TV home screen rows**: your **Favorites** and **Recent** channels on the home screen; pick one to start watching it;
  films and episodes you haven't finished in the **Watch Next** row (off by default)

### 🧭 Browsing
- **TV guide** with a live preview, the programme on now, **minutes left**, descriptions and images; the playing channel has a **green "live" border**
- The guide **keeps up with the clock** and returns to *now*; past days kept (1–7) and the future as far as your provider publishes; **fetched again automatically** when it is about to run out
- **Groups column** (Left) with icons and channel counts, **side menu** (Left again), where the **playlist's name** switches to another one
- **Channel list** with what's on now, optional preview window, autoplay while browsing, "stay on the list"
- **Guide over the video** (overlay mode) as an option, or a **smaller video preview** for more rows of the guide
- **Favorites** (numbered from 1 if you like, sorted by your order, name or number), **Global favorites** (from all playlists), **Recent** channels (count and delay adjustable), **your own groups**,
  and a **Catch-up** group with every channel that has an archive (off by default)
- **Search** over channels and the programmes on now, with the playing channel still in view
- **Previous channel** key and option card, and up to three **Recent channel** cards after it; **peek** at the next/previous channel's programme from the info bar (Info, then Left/Right)
- Opens on the **last group** you used (Favorites, Recent, your own groups included); **no autoplay** on start — OK plays

### 🗂️ Organising
- **Long-press OK** on any channel: hide, rename / restore name, **your own channel number** (a taken one swaps), add to favorites, add to your groups, **assign the guide by hand** (with what's on now, or *No guide*), **guide time** for that channel, see the programme description
- **Organise from your phone**: hide, rename and move groups and channels from a phone on the same Wi-Fi, add a guide
  link, and copy the whole setup from one TV to another
- **Manage visibility** (with *Invert*), **reorder** channels and groups (and *Reset order*), hide or rename groups;
  **Show Favorites only**; remove several favourites one after another; remove a channel from Recent
- **Names editor**: strip prefixes and suffixes like `UK:` or `| FHD` from channel names; **tidier names** turn
  styled letters like ⓋⒾⓅ plain and hide separator rows like `##### UK SPORTS #####` (off by default)
- **Choose countries**: keep the countries you watch and hide the other countries' groups in one step
- **Sort**: playlist order, name, number, newest, most watched or your own order
- **Option cards**: choose which player options show and in what order

### 📥 Playlists and guide
- **M3U / M3U8 links**, **Xtream Codes** (account status, expiry with days left, connections), **Stalker portals**
  (the portal address and the MAC your provider registered, plus a serial number and device ID for portals that check
  them), **local `.m3u` files** with a built-in file browser
- Several playlists; switch between them in Settings → Playlists (*Use this playlist*) or from the groups column;
  turn a playlist off, put them in your order, and update one when you switch to it
- **Update playlists** when Tiviate starts, every day, week or month; the guide every 6/12/24 hours
- **XMLTV guides**: found automatically from the playlist, plus your own links (plain, `.gz`, `.xz`); rename, remove
  order and turn off sources, **clear guide data**, list the **channels without a guide**, leave out descriptions on big guides
- Channel matching by `tvg-id`, then by name; **match more loosely** (off by default): `&` as *and*, names one letter
  apart, and a channel without a guide takes its other copy's; or **match by channel id only** (off by default), for a
  guide made for your list
- **What to load** per account: Live TV, Movies and Series, so a live-only account skips thousands of films
- **Logos**: playlist logo → guide icon → letter tile (or the guide's first), pictures from your own **logos folder**; saved on the device, remembered links, pre-loaded, crisp on 4K screens
- Per-playlist and default **User-Agent**

### 🎨 Look and feel
- Modern TV design: accent glow focus, rounded panels, icons, pill switches, info chips
- **12 accent colours**, 3 backgrounds, **font size**, panel transparency, logo style, two-line names and titles
- **Choose the app icon**: eight styles (TV, retro TV, play buttons, satellite, mono and the classic one)
- Clock size, date and position, clock over the video; show or hide *All channels*, *Favorites* and *Recent*
- Animations on/off (everything stays light on low-memory TV boxes)
- **41 languages**, following the TV's language or chosen in Settings

### ⚙️ System
- Start Tiviate when the TV turns on, open the last channel fullscreen on start, confirm exit
- **Remote buttons**: give any button your own action in fullscreen for a press, a double press and a hold (next /
  previous playlist included); advanced mode adds OK, the arrows and CH±, and holding Back for 5 seconds always brings
  the normal keys back
- **Loop lists**: Down on the last channel goes back to the first; **OK shows the info bar** if you like; headphone,
  Bluetooth and car steering-wheel **media buttons change channel** (optional)
- Keep the channel playing while Settings is open (a small picture beside the sections)
- **Hold Back** on any screen to return to the player; optionally **Back in the TV guide returns to the channel**, and
  **Exit Tiviate** is in the player options on every screen size
- **Air mouse and other pointers** on TV boxes: click in the TV guide, lists, option cards and text fields
- **Updates inside the app**: Tiviate checks this project's GitHub Releases once a day (or when you choose
  *Check for updates*), shows what's new, downloads the APK and opens the installer; *Later* skips that
  version, and the check can be turned off
- **Backup and restore**: playlists (with their logins), favorites, recent channels, your own groups, hidden /
  renamed / reordered channels, guide links, where you stopped in films and episodes, watched marks and all settings in one file in `Download/Tiviate` (or Tiviate's own folder on TVs that don't allow it); restore from
  the list, pick any backup file, or open one from a file manager, for example after reinstalling
- **Sync between devices** (Settings → Sync): playlists, favorites, groups, watch progress and settings stay the same on
  your TVs and phones, with no account with us: over the same Wi-Fi (no server), through a hidden folder in your own
  Google Drive (with your own free key, see [API_KEYS.md](docs/API_KEYS.md)), a WebDAV folder (Nextcloud, a NAS) or a
  folder another app keeps in step (Syncthing, Dropbox, a USB drive); a change on one device and a different change on
  the other are both kept
- **Send a report to the developer** straight from Settings → About (add an email or a Reddit or GitHub name if you
  want an answer), and **automatic crash and problem reports**
  (off by default); or **Send logs** as a file. Links are cut down to their server and logins taken out
- **Automatic stream fallback**: when a channel fails as `.ts`, Tiviate tries the `.m3u8` link (or the other
  way round) and remembers the one that worked
- **Quick start-up**: a baseline profile ships with the app, so it opens fast from the first launch
- No accounts, no ads, no analytics, no tracking — nothing leaves your TV except the requests to your own
  provider, the update check and what you turn on yourself (your API keys, sports scores, a bug report you
  choose to send: see [PRIVACY.md](PRIVACY.md))

---

## 🎮 Remote control

Everything works with a basic Fire TV remote.

| Key | Fullscreen | Channel list | TV guide |
|---|---|---|---|
| **OK** | Player options (Channels, TV guide, Pause, Audio, Subtitles, Display, Zoom, Quality, Audio sync, Stats, Sleep…), or the channel list with *OK opens the channel list* on | Play the channel | Play in the preview; OK again → fullscreen |
| **Hold OK** | Player options | Channel menu (hide, rename, favorite, groups, guide) | Channel and programme menu |
| **Up / CH+** | Next channel | Move | Move (CH± pages); on the top row → *TV guide · This channel* (Left/Right switch) |
| **Down** | Player options (or previous channel, if you choose "Up and Down: change channel") | Move | Move |
| **CH−** | Previous channel in the list | — | Page |
| **Left** | Channel list with groups | Groups | Earlier programme; on *now* → groups, again → menu (with *Left goes back to aired programmes* on: aired programmes on channels with an archive, hold Left for groups) |
| **Right / Guide** | TV guide | — | Later programme (Guide: this channel's programmes, again → back to watching) |
| **Info** | Info bar; then Left/Right peek at other channels, OK switches | — | — |
| **Menu** | Player options | — | Channel and programme menu |
| **Last channel** | Previous channel | | |
| **Play / Pause** | Pause / resume | | |
| **FF / RW** | | | Jump ±2 hours |
| **0–9** | Go to a channel number | | |
| **Back** | TV guide | Close | Press twice to exit |
| **Hold Back** | Back to the player from any screen | | |

---

## 🛠️ Building from source

Requirements: **JDK 17** and the **Android SDK** (compileSdk 36). Android Studio works too.

```bash
git clone https://github.com/Amitk2108/tiviate.git
cd tiviate
./gradlew :core:test :app:testDebugUnitTest   # unit tests (JVM)
./gradlew :app:connectedDebugAndroidTest      # UI tests on an Android TV emulator or device
./gradlew :app:assembleDebug                  # debug APK
./gradlew :app:assembleRelease                # signed release APK (needs keystore.properties)
```

- **Release signing:** `keystore.properties` (git-ignored) with `storeFile`, `storePassword`, `keyAlias`,
  `keyPassword`. Every update must be signed with the same key, or TVs refuse to install it over the old one.
- **Release build** is minified with R8 (`app/proguard-rules.pro`); classes loaded by name, like the FFmpeg
  renderer, have keep rules.
- **Google Play build (TVphile):** `./gradlew :app:bundleRelease -Pplay` builds the same code as **TVphile**, the
  version on Google Play: its own name, icon (`app/src/play/res`) and package, updates through Play, and no donation
  links. `-Pfdroid` builds the F-Droid version (updates left to F-Droid).
- **README screenshots:** `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=app.tiviate.ReadmeScreenshots -Pandroid.testInstrumentationRunnerArguments.screenshots=true`, then `adb pull /sdcard/tiviate-shots/ docs/screenshots/`.
- **Optional real-provider check:** `local.test.properties` (git-ignored) with `xtream.server`,
  `xtream.username`, `xtream.password` enables `RealProviderSyncTest`. Never commit it.

### Making a release

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` and add a section to [CHANGELOG.md](CHANGELOG.md).
2. Run the unit and emulator tests, then `./gradlew :app:assembleRelease`.
3. Rename `app/build/outputs/apk/release/app-release.apk` to `Tiviate-<version>.apk`.
4. Create a GitHub Release tagged `v<version>` and attach the APK twice: as `Tiviate-<version>.apk` and as
   `Tiviate.apk` (`gh release create v<version> Tiviate-<version>.apk Tiviate.apk --notes-file <notes>`). The
   unversioned copy keeps the Downloader code `5556077` (aftv.news) and address (`docs/apk/`) working: both lead
   to `releases/latest/download/Tiviate.apk`.

### Project layout

| Path | What's inside |
|---|---|
| `core/` | Pure Kotlin: streaming M3U, XMLTV and Xtream parsers, guide matching, names editor, stable channel keys |
| `app/src/main/java/app/tiviate/data/` | Room database (with migrations), sync (WorkManager), settings (DataStore), repositories |
| `app/src/main/java/app/tiviate/player/` | Media3 engine, reconnects, sleep timer, controller |
| `app/src/main/java/app/tiviate/ui/` | Compose for TV screens: guide, player, channel list, settings, organising, onboarding |
| `app/src/main/assets/i18n/` | Translations (one JSON file per language, keyed by the English text) |
| `docs/` | Design spec, implementation plans and screenshots |

### Tech stack

Kotlin · Jetpack Compose & Compose for TV · AndroidX Media3 (ExoPlayer) · Jellyfin FFmpeg decoder · Room ·
WorkManager · DataStore · Paging · OkHttp · Moshi · Coil · XZ for Java.

---

## 💬 Community

Questions, setup help and feature ideas: use **[GitHub Discussions](https://github.com/Amitk2108/tiviate/discussions)**
or join **[r/Tiviate](https://www.reddit.com/r/Tiviate/)** on Reddit.
Found a bug? Open a [GitHub issue](https://github.com/Amitk2108/tiviate/issues), or post it on r/Tiviate with the
*Bug* flair. Please don't share playlists, links or logins in either place.

## ☕ Support Tiviate

Tiviate is free, with every feature, and stays that way. If it makes your TV evenings better, you can support
its development (also in the app: *Settings → About → Support Tiviate*):

- **PayPal**: [paypal.me/amitoo7](https://paypal.me/amitoo7)
- **UPI** (India): `amitk2108@ptyes`, or scan the code with any UPI app

<img src="docs/img/upi-qr.png" width="160" alt="UPI QR code for amitk2108@ptyes">

A ⭐ on GitHub and telling a friend help just as much. Thank you!

[![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://paypal.me/amitoo7)

## 🤝 Contributing

Bug reports, ideas, translations and pull requests are welcome — see **[CONTRIBUTING.md](CONTRIBUTING.md)**.

## 👥 Maintainer and contributors

- **[Amit Kumar](https://github.com/Amitk2108)** (@Amitk2108): creator and maintainer
- **[Ricardo Simões](https://github.com/Ricardo-Simoes)** (@Ricardo-Simoes): European Portuguese translation ([#11](https://github.com/Amitk2108/tiviate/pull/11))
- **[yuxi1989](https://github.com/yuxi1989)** (@yuxi1989): channel switching that keeps the last picture, the TextureView option, hold-to-sweep seeking, catch-up recordings, and multi-source lists (a channel's repeats as its sources, one number for repeats), no zapping behind the channel menu, smooth held scrolling, Huawei/ZTE playseek and the catch-up guess ([#23](https://github.com/Amitk2108/tiviate/pull/23), [#24](https://github.com/Amitk2108/tiviate/pull/24), [#25](https://github.com/Amitk2108/tiviate/pull/25), [#26](https://github.com/Amitk2108/tiviate/pull/26), [#27](https://github.com/Amitk2108/tiviate/pull/27), [#28](https://github.com/Amitk2108/tiviate/pull/28), [#34](https://github.com/Amitk2108/tiviate/pull/34), [#35](https://github.com/Amitk2108/tiviate/pull/35), [#36](https://github.com/Amitk2108/tiviate/pull/36), [#39](https://github.com/Amitk2108/tiviate/pull/39))

[![Contributors](https://contrib.rocks/image?repo=Amitk2108/tiviate)](https://github.com/Amitk2108/tiviate/graphs/contributors)

## ⚖️ Legal

- **Player only.** Tiviate is media-player software. It does not provide, sell, host, store, index or link
  to any channels, playlists, streams, subscriptions or other content, and has no servers of its own.
- **Your own subscription.** You add a playlist or login that you obtained yourself from your own provider.
  The channels, guide data and logos you see come directly from that provider. You are responsible for
  having the rights to the content you watch and for following the laws that apply where you live.
  The project does not support or endorse access to unauthorised streams.
- **Independent work.** Tiviate is an independent open-source project. It is **not affiliated with,
  endorsed by or connected to TiviMate, AR Mobile Dev, or any IPTV provider or broadcaster.** It contains
  **no code, images, text, icons, colours or other assets** from TiviMate or any other proprietary player;
  its code, design and texts were written for this project. Features common to TV players (a guide, a
  channel list, favorites…) are general ideas, not anyone's property.
- **Trademarks.** TiviMate, Fire TV, Android TV, ESPN and other names are trademarks of their respective owners
  and are used here only to describe compatibility, comparison or where data comes from. Tiviate is not
  affiliated with or endorsed by ESPN; its optional scores come from ESPN's public website.
- **Privacy.** No accounts, no analytics, no ads, no tracking. Your playlist logins are stored only on your
  device, and the only network requests go to the addresses you entered (your provider, guide links and
  logo hosts) and, unless you turn it off, a daily update check with GitHub (`api.github.com`) that sends
  nothing about you. Only if you enter your own keys for TMDB, OMDb or OpenSubtitles (*Settings → API keys*),
  the names of titles you open are sent to those services to look them up. Only if you turn on *Settings → Sports →
  Scores and fixtures from the internet*, Tiviate asks ESPN's public website for the scores and schedules of the
  leagues you picked, while Sports is on screen (on phones, the Search screen). ESPN then sees your IP address,
  Tiviate's and Android's versions and which leagues and days you look at; nothing about your playlists or
  channels is sent. **Easier with your phone** serves a
  page on your home network only while its screen is open, and accepts nothing without the code shown on the TV.
  Backup files contain your playlist logins: keep them private.
- **No warranty.** Tiviate is provided "as is", without warranty of any kind (see sections 15–16 of the GPL).
- **Takedown or rights questions:** please open an issue on this repository.

## 📄 Licence

Copyright © 2026 **Amit Kumar** ([@Amitk2108](https://github.com/Amitk2108)).

Tiviate is free software under the **GNU General Public License v3.0** — see [LICENSE](LICENSE). Third-party
components and their licences are listed in [NOTICE](NOTICE). (Tiviate is GPL-3.0 because it ships the FFmpeg
audio decoder for AC3/E-AC3/DTS channels.)
