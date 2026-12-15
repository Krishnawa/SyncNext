# SyncNest

**Your personal cloud. Your files. Your server.**

SyncNest copies your files to your own Ubuntu server over SFTP, lets you manage the files on it, and
shows how that server is doing. It runs on **Android, Windows and Linux**. There is no cloud account
and no extra service to run: it uses the SSH server you already have.

**Latest version: 2.3.0** · Android 8.0+ · Windows 10/11 (x64) · Linux x64 (.deb, .rpm or portable)

[**Download the latest release**](../../releases/latest)

## Contents

- [Goals and features](#goals-and-features)
- [What SyncNest does and does not do](#what-syncnest-does-and-does-not-do)
- [Screenshots](#screenshots)
- [Architecture](#architecture)
- [Server setup](#server-setup)
- [Installing the app](#installing-the-app)
- [Desktop app (Windows and Linux)](#desktop-app-windows-and-linux)
- [Connecting](#connecting)
- [File synchronization](#file-synchronization)
- [File manager](#file-manager)
- [Server Health Dashboard](#server-health-dashboard)
- [Web Desktop (server)](#web-desktop-server)
- [Themes](#themes)
- [Security](#security)
- [Permissions and privacy](#permissions-and-privacy)
- [Building](#building)
- [Troubleshooting](#troubleshooting)
- [Known limitations](#known-limitations)
- [Roadmap](#roadmap)
- [License](#license)

## Goals and features

Goals: keep a copy of the files on your phone or tablet on hardware you own, never damage either
copy, and make the server's condition visible without installing a monitoring stack.

- Sync modules for Movies, Music, Photos, Documents and any number of custom folders
- Resumable uploads through temporary files, with optional SHA-256 verification
- Manual, on-launch and scheduled sync; a queue with pause and cancel; history; notifications
- **File manager** for the server: browse, copy, cut, paste, move, rename, new folder, delete,
  upload and download, without ever overwriting a file
- Server disk space and folder sizes
- Server Health Dashboard with **animated round gauges** for CPU, RAM, temperatures, disk, network
  and battery, plus graphs (1 hour to 7 days on Android, live charts on desktop)
- **19 colour themes**, dark and light, with smooth transitions and animations
- **Desktop app** for Windows and Linux with the same engine, a system tray and timed sync
- **Web Desktop** built in: open the server's own graphical desktop from any of the apps, signed in
  for you and with no certificate warning
- Works on your home network and, away from home, over Tailscale

## What SyncNest does and does not do

| | What it means | In SyncNest? |
|---|---|---|
| File synchronization | Copying files from the device to the server | **Yes**, one way: device to server. Sync never deletes anything; downloads are done by hand in Files. |
| Remote file management | Browsing and organising files that are on the server | **Yes**, in the Files tab: copy, cut and paste, move, rename, new folder, delete (after confirmation), upload, download. Never overwrites. |
| Server monitoring | Reading the server's health | **Yes**, read-only. It cannot restart, configure or control anything. |
| Remote desktop | Using the server's own graphical desktop | **Yes, optional**: install the [Web Desktop](#web-desktop-server) on the server once, then open it from any SyncNest app (Android: Server → Desktop; Windows/Linux: Desktop). |
| Media streaming | Playing your movies and music from the server | **No.** Use a media server such as [Jellyfin](https://jellyfin.org) and point it at the synced folders. |

## Screenshots

Screens below are from the automated tests against a throwaway test server (so no temperature
sensors or battery are shown).

### Desktop (Windows and Linux)

| Home, with sync and gauges | Server health |
|---|---|
| ![Desktop home](docs/screenshots/desktop-home.jpg) | ![Desktop health](docs/screenshots/desktop-health.jpg) |
| **File manager** | **Light theme (GitHub Light)** |
| ![Desktop files](docs/screenshots/desktop-files.jpg) | ![Desktop health, light theme](docs/screenshots/desktop-health-light.jpg) |
| **Web Desktop screen** | **The server's desktop, opened from it** |
| ![Desktop Web Desktop screen](docs/screenshots/desktop-webdesktop.jpg) | ![Web Desktop window](docs/screenshots/desktop-webdesktop-window.jpg) |

### Android

| Files | Selecting to copy, cut or delete | Health gauges |
|---|---|---|
| ![Android files](docs/screenshots/android-files.jpg) | ![Android selection](docs/screenshots/android-files-selected.jpg) | ![Android health](docs/screenshots/android-health.jpg) |

| Web Desktop inside the app (Server → Desktop) |
|---|
| <img src="docs/screenshots/android-webdesktop.jpg" alt="Android Web Desktop" width="300"> |

| Home | Queue & History | Settings |
|---|---|---|
| ![Home](docs/screenshots/home.png) | ![Queue and History](docs/screenshots/history.png) | ![Settings](docs/screenshots/settings.png) |

## Architecture

```
Android / Windows / Linux                                  Ubuntu server
┌──────────────────────────────────────────┐              ┌───────────────────────────┐
│ app      Android: WorkManager · Room     │              │ OpenSSH (port 22)         │
│ desktop  Compose Desktop · tray · keyring│   SSH/SFTP   │  ├─ SFTP subsystem  ◀─ files
│ shared-ui  gauges · themes · file manager│─────────────▶│  ├─ cp, mv, sha256sum ◀─ file ops
│ core  sync engine · SFTP · file ops      │  LAN or      │  └─ python3 -   ◀─ health script
│       monitor client · parser · rates    │  Tailscale   │        reads /proc, /sys  │
└──────────────────────────────────────────┘              └───────────────────────────┘
```

| Path | Contents |
|---|---|
| `core/` | Plain Kotlin, no Android: transfer engine, SSH/SFTP, file manager operations, monitor script, parsing, rates, graph statistics |
| `shared-ui/` | Compose screens used by both apps: round gauges, themes and theme picker, file manager, health details |
| `desktop/` | The Windows and Linux app (Compose Multiplatform): settings, keyring, sync folders, tray |
| `app/…/data` | Profiles, settings and secrets, sync history database, health history database, file sources |
| `app/…/sync` | Upload queue, background jobs, notifications |
| `app/…/health` | Health readings and the 15-minute background sampler |
| `app/…/ui` | Screens and graphs |
| `ci/`, `.github/` | Tests on a throwaway server and emulator, and the release job |

**Technology:** Kotlin 2.0, Jetpack Compose and Compose Multiplatform 1.7 (Material 3), WorkManager, Room,
Android Keystore, [JSch (mwiede fork)](https://github.com/mwiede/jsch) with Bouncy Castle.
Gradle 8.9, compile and target SDK 35, minimum SDK 26.

## Server setup

### Requirements

- Ubuntu Server (developed for 26.04 LTS) or another Linux with OpenSSH
- A normal user account. **Root is not needed by the app.**
- For the health dashboard: `python3` (preinstalled on Ubuntu Server) and a shell account.
  Optional: `tailscale`, `systemd`, `ip` (`iproute2`)
- For temperatures: kernel sensor drivers. `sudo apt install lm-sensors && sudo sensors-detect`
  helps load them; SyncNest reads them from `/sys`.

### Folders

Replace `youruser` with your account:

```bash
sudo apt install openssh-server acl
sudo mkdir -p /srv/media/{Movies,Music,Photos,Documents,Custom}
sudo setfacl -R -m u:youruser:rwX /srv/media/{Movies,Music,Photos,Documents,Custom}
sudo -u jellyfin ls /srv/media/Movies      # only if you use Jellyfin: it must be able to read
```

Uploaded files get mode 0644 and new folders 0755. To keep a folder private, for example
`sudo chmod 750 /srv/media/Documents`, and grant access with ACLs.

### SSH and SFTP

Ubuntu's default OpenSSH configuration is enough. Recommended:

1. Use a long password or, better, a key:
   ```bash
   ssh-keygen -t ed25519 -f syncnest_key          # on a computer
   ssh-copy-id -i syncnest_key.pub youruser@SERVER_LAN_IP
   ```
   Copy `syncnest_key` (the private file) to the device, import it in **Settings → SSH key**, then
   delete the copy.
2. Note the server's key fingerprint, to compare when the app first connects:
   ```bash
   ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
   ```

An SFTP-only account (`ForceCommand internal-sftp`) can sync files, but cannot run the health script,
and checksums then require downloading each file again.

## Installing the app

1. Open the latest [release](../../releases/latest) and download `SyncNest-<version>-android.apk` on the device.
2. Open it and allow your browser or file manager to install apps when Android asks.
3. **Updating: install over the existing app. Do not uninstall**, or settings and history are lost.

> **Coming from 2.1 or older?** Version 2.2.0 is signed with a new key, so Android will not install it
> over the old app. Uninstall the old SyncNest once, install 2.2.0, and enter your server settings
> again. Updates after 2.2.0 install over it normally.

To check a download, compare it with `SHA256SUMS.txt` from the release: `sha256sum -c --ignore-missing SHA256SUMS.txt`.

**First run:** open **Settings**, enter the addresses, user name and password or key, tap
**Save and test connection**, compare the fingerprint and tap **Trust**. Then choose a source folder
in each module you want.

Example values (use your own):

| Setting | Example |
|---|---|
| Local address | `192.168.x.y` |
| Tailscale address | `100.x.y.z` |
| MagicDNS name (optional) | `myserver.example-tailnet.ts.net` |
| Port | `22` |
| User name | `youruser` |
| Password | `use-a-long-passphrase-here` |

## Desktop app (Windows and Linux)

The desktop app does what the Android app does, on a PC: sync folders to the server, manage server
files, and watch its health.

| System | Download | Install |
|---|---|---|
| Windows 10/11 | `SyncNest-<version>-windows-x64.msi` | Double-click. Installs for your user only, no admin needed. Windows SmartScreen may warn because the installer is not code-signed: **More info → Run anyway**. |
| Windows, no install | `SyncNest-<version>-windows-x64-portable.zip` | Unzip anywhere and run `SyncNest\SyncNest.exe`. |
| Ubuntu 22.04+, Debian 12+, Mint 21+ | `SyncNest-<version>-linux-amd64.deb` | `sudo apt install ./SyncNest-<version>-linux-amd64.deb`, then start SyncNest from the menu. |
| Fedora, openSUSE | `SyncNest-<version>-linux-x86_64.rpm` | `sudo dnf install ./SyncNest-<version>-linux-x86_64.rpm` |
| Any x64 Linux | `SyncNest-<version>-linux-x64-portable.tar.gz` | `tar xzf …` and run `SyncNest/bin/SyncNest`. |

Java is bundled; nothing else is needed.

**First run:** open **Settings**, enter the server address (and Tailscale address if you have one),
user name, and a password or an SSH key file, then **Save and test connection** and **Trust** the
fingerprint, as on Android. Then add folders under **Sync**.

- **Sync folders:** pick a folder on the PC, a kind (Movies, Music, Photos, Documents or Custom) and
  the server folder. **Sync all** or each folder's ▶ uploads new files. The same rules as Android
  apply: files are only read, nothing is overwritten, uploads resume.
- **Automatic sync:** Off, every 15 minutes, hourly, every 6 hours or daily. While it is on, closing the
  window keeps SyncNest in the system tray; use **Quit** in the tray menu to stop it.
- **Passwords** are stored in the system keyring (Windows Credential Manager, or GNOME Keyring /
  KWallet on Linux). Where no keyring is available they go to a file only your user can read, and
  Settings says which.
- **Settings folder:** `%APPDATA%\SyncNest` on Windows, `~/.config/syncnest` on Linux
  (`config.json` and `history.jsonl`).
- **Keyboard (Files):** Ctrl+C copy, Ctrl+X cut, Ctrl+V paste, Ctrl+A select all, F2 rename,
  Delete, F5 refresh, Esc clear selection.

## Connecting

**At home (LAN).** The device and server must be on the same network. Find the server's address with
`ip -4 addr`, and give it a fixed lease in your router so it does not change.

**Away from home (Tailscale).**

1. Install [Tailscale](https://tailscale.com/download) on the server and the device, in the same tailnet.
2. Enter the server's `tailscale ip -4` address in Settings.
3. **Do not forward port 22 on your router.** The app refuses public IP addresses.
4. Leave Tailscale SSH (`tailscale up --ssh`) off: it replaces OpenSSH on the Tailscale address and
   presents a different server key.

In **Automatic** mode the app tries the local address, then Tailscale, then MagicDNS.

## File synchronization

1. The module's source folder is scanned (you grant access with Android's folder picker).
2. Files already recorded in the history, or already identical on the server, are skipped.
3. Each file is uploaded to a hidden `.tgsync-*.part` file, verified, then given its real name.
4. The result is recorded in the history and shown in a notification.

| Module | Suggested source | Server folder | File types |
|---|---|---|---|
| Movies | Download/Telegram (top level only) | /srv/media/Movies/ | mkv mp4 avi mov wmv m4v webm mpeg mpg ts |
| Music | Music | /srv/media/Music/ | flac wav mp3 m4a aac ogg opus alac aiff aif ape wma |
| Photos | a folder, or all photos on the device | /srv/media/Photos/ | jpg jpeg png webp heic heif gif bmp tif tiff dng |
| Documents | Documents | /srv/media/Documents/ | pdf doc docx xls xlsx ppt pptx txt csv rtf epub |
| Custom | any folder | you choose | chosen types, or all files |

Rules:

- Nothing on the device is modified or deleted. Nothing on the server is overwritten or deleted,
  apart from the app's own `.part` files.
- A file with the same name but different content is reported as **CONFLICT** and left alone. An
  edited document therefore does not replace the version already on the server.
- Files changed in the last minute wait for the next run. One transfer runs at a time.
- **Pause** keeps the partial upload; **Cancel** during a transfer removes it.
- Scheduled sync stays on Wi-Fi unless a module allows mobile data.
- Music can be arranged by artist/album or genre, photos by year/month. This applies to new uploads.

## File manager

The **Files** tab (Android and desktop) shows the server's folders, starting in `/srv/media` (change
it in Settings).

- **Open** a folder by tapping it; the bar at the top jumps back to any parent folder.
- **Select** with a long press (Android) or by clicking a file; a bar with Copy, Cut, Rename, Download
  and Delete slides up.
- **Copy** or **Cut**, open the target folder, then **Paste here**. Cut and paste moves the items.
- **⋮** on any item: open, copy, cut, paste into a folder, rename, download, properties, delete.
- **Upload** sends files from the device into the open folder; **Download** saves files to a folder
  you pick on the device.
- **Search** filters the folder by name; the menu sorts by name, size or date and shows hidden files.

Safety rules:

- Nothing is ever replaced. A pasted, uploaded or downloaded item whose name is taken gets a free
  name such as `Holiday (2).mkv`, and renaming onto an existing name is refused.
- Uploads and copies go to a hidden `.part` file first and only get their name when complete, so
  Jellyfin never sees half a file. A cancelled upload is removed.
- **Delete is permanent**: there is no recycle bin on the server. SyncNest always asks first and lists
  what will go.
- Copies and moves use the server's own `cp` and `mv` when the account has a shell (fast, no traffic
  through the device). Accounts limited to SFTP still work: copies are streamed through the device.
- Links are shown but never followed when deleting.

## Server Health Dashboard

Open the **Server** tab (or **Server health** on Home). It has two pages: **Health** and **Storage**.

### How it works

The app logs in with the same SSH settings as sync and runs the fixed command `python3 -`, sending
[`syncnest_monitor.py`](core/src/main/resources/syncnest_monitor.py) as its input. The script reads
`/proc` and `/sys`, runs `ip`, `systemctl show` and `tailscale status`, prints one JSON report and
exits. Nothing is installed or left running on the server, no port is opened, and nothing typed in
the app becomes part of a command.

While the page is visible a reading is taken every 5 or 10 seconds over one reused session.

### CPU, temperature, memory and storage

- CPU: usage overall and per thread, model, cores and threads, average frequency, load 1/5/15 min
- Temperatures: CPU package, per core, NVMe, and every other sensor the kernel exposes
- Memory: total, used (total minus available), available, free, percentage, swap total/used/free
- Each mounted disk filesystem: mount point, size, used, available, percentage, filesystem type,
  SSD or hard disk, read and write speed; NVMe model and state

### Network, battery and power

- Speeds are calculated from the difference between two readings of the interface byte counters.
  Totals are **since the server booted**.
- Interface name, state, local address, Tailscale address
- Battery: percentage, status, voltage, current, watts, health (full charge compared with design),
  cycles, and an estimated time to empty or full
- AC adapter state, uptime, boot time

**Measured or estimated?** Temperatures, voltage, current and charge are what the hardware reports.
Watts are marked *calculated* when the battery reports only voltage and current. Remaining time is an
estimate. **System power** is only estimated while running on battery, from the discharge rate; on AC
a laptop has no unprivileged sensor for it, so it shows *Unavailable*.

A value the server does not expose is shown as **Unavailable**, never as 0.

### System and services

Ubuntu version, kernel, host name, architecture, uptime, load, and whether SSH, Jellyfin, Samba and
Tailscale are running, stopped, failed or not installed. A service running outside systemd (for
example in Docker) is detected by its process name.

### Graphs and history

CPU usage, CPU and NVMe temperature, RAM, network, disk activity, root filesystem usage and battery,
over 1 h, 6 h, 24 h or 7 days, each with current, minimum, maximum and average.

History is stored **on the device** and covers only the times a reading was taken: while the Health
page is open, and, if the switch is on (default), about every 15 minutes in the background. Android
may delay background readings. Gaps stay gaps. Data older than 7 days is removed. When the server is
unreachable the graphs still work and the last values are shown, marked as old.

## Web Desktop (server)

An optional full graphical desktop of the server, in your browser: log in with a generated password
and you get a real XFCE desktop with a menu, windows, a file manager, a terminal and any Linux GUI app
you install, running on the server as your account. Like a VMware or VirtualBox console, but in a
browser tab, from any PC, tablet or phone on your network.

![Web Desktop in a browser](docs/screenshots/web-desktop.jpg)

**Install** (Ubuntu or Debian with systemd), on the server:

```bash
curl -fsSLO https://raw.githubusercontent.com/Krishnawa/SyncNext/main/server/web-desktop/syncnest-desktop.sh
sudo bash syncnest-desktop.sh install
```

It installs the desktop from your distribution's packages and prints the address and password:

```
SyncNest Web Desktop is running. Open one of these in a browser on your network:
    https://192.168.1.20:6080        (home network)
    https://100.101.102.103:6080        (Tailscale)

    User name: youruser
    Password:  k7mq-2xfa-rw9d-hp3c-tz8e
```

**From the SyncNest apps (easiest).** Android: **Server → Desktop**. Windows and Linux: **Desktop** in
the side bar. The app finds the Web Desktop over its SSH login, shows its address, and asks once for
the password. **Open** shows the desktop inside the app on Android, and in a window of its own on
Windows and Linux (Edge, Chrome, Chromium or Brave in app mode; otherwise your default browser).
There is no certificate warning and no login box: the app checks the server's certificate itself
(read over SSH, so it cannot be faked) and signs in for you. See [how the apps connect](#how-the-apps-open-the-web-desktop).

**From any browser.** Open the address, accept the certificate warning once (the server made its own
certificate), and sign in. The desktop fits the browser window; resize the window and the desktop follows. The panel on
the left edge has clipboard, full screen, and keys such as Ctrl+Alt+Del.

| Command | What it does |
|---|---|
| `sudo syncnest-desktop password` | Make a new password. The old one stops working at once. |
| `sudo syncnest-desktop status` | Is it running, and its addresses |
| `sudo syncnest-desktop restart` | Restart the desktop (open apps close) |
| `sudo syncnest-desktop uninstall` | Remove it. Packages and your files stay. |

Install options: `--user NAME` (the account the desktop runs as; default is the one that ran `sudo`),
`--port 6080`, `--listen ADDRESS`, `--size 1920x1080`, `--with-firefox` (a browser inside the desktop).
Install more apps from the desktop's terminal with `sudo apt install ...`, as on any Ubuntu PC.

How it works and how it is protected:

- An XFCE session runs on a virtual screen (TigerVNC `Xvnc`) as a systemd service, so it starts with
  the server and keeps running when you close the tab: open it again and your windows are still there.
  **Log Out** in the menu starts a fresh desktop.
- The virtual screen has **no network port**. It listens only on a socket that only your account can
  open. The single open port is HTTPS (noVNC served by `websockify`), and it serves nothing, not even
  the page, until the user name and password are right. Wrong passwords are slowed down.
- The password is 20 random characters (about 100 bits). Only a salted PBKDF2 hash is stored, in
  `/etc/syncnest-desktop/`, readable only by that account. It is never in this repository.
- If the `ufw` firewall is on, the port is opened only for home networks and Tailscale. **Do not
  forward this port on your router**: anyone who gets in has your account, including `sudo`. For
  access away from home, use Tailscale.
- No sound, and no file drag-and-drop between your PC and the desktop: use SyncNest's Files tab for
  files.

### How the apps open the Web Desktop

- The app reads `/etc/syncnest-desktop/desktop.conf` (port, user name) and the desktop's HTTPS
  certificate over your pinned SSH login. If your SSH account cannot read the certificate (the desktop
  runs as another account), the app shows its fingerprint once for you to compare with
  `sudo openssl x509 -noout -fingerprint -sha256 -in /etc/syncnest-desktop/tls/cert.pem`.
- It then runs a small relay on this device, on `127.0.0.1` only. The relay talks HTTPS to the server,
  accepts only the pinned certificate, and adds your login to each request. The page reaches the relay
  only through a one-time link that gives it a random cookie; requests without that cookie, for another
  host name, or from another web site are refused.
- The Web Desktop password is stored like your SSH password: Android Keystore encryption on Android,
  the system keyring (or a private file) on Windows and Linux. A wrong password shows a message, not a
  login box.

## Themes

**Settings → Theme** has live previews. Switching fades every colour across instead of flashing.

| Dark | Light |
|---|---|
| SyncNest Midnight (default) | SyncNest Daylight (default) |
| Dracula | Catppuccin Latte |
| Nord | GitHub Light |
| Catppuccin Mocha | Solarized Light |
| Tokyo Night | Nord Snow |
| Gruvbox Dark | Gruvbox Light |
| One Dark | Rosé Pine Dawn |
| Rosé Pine | Sakura |
| Solarized Dark | Mint |
| AMOLED Black | |

**Follow system** picks Midnight or Daylight to match the device's dark mode. The colours come from the
published palettes of those editor themes ([Dracula](https://draculatheme.com),
[Nord](https://www.nordtheme.com), [Catppuccin](https://catppuccin.com),
[Tokyo Night](https://github.com/folke/tokyonight.nvim), [Gruvbox](https://github.com/morhetz/gruvbox),
[One Dark](https://github.com/atom/one-dark-ui), [Rosé Pine](https://rosepinetheme.com),
[Solarized](https://ethanschoonover.com/solarized/), [GitHub Primer](https://primer.style)).

## Security

- SSH host keys are pinned: you accept the fingerprint once, and a different key is refused.
- Password, private key and passphrase are encrypted with an AES-GCM key held in the Android Keystore.
- Public IP addresses are rejected. Nothing new is exposed on the server, unless you install the
  optional [Web Desktop](#web-desktop-server), which opens one HTTPS port behind a generated password.
- The only commands the apps run are `sha256sum`, `cp` and `mv` on files you chose (every argument
  is shell-quoted and preceded by `--`), and the fixed `python3 -` health command. There is no way to
  type a command in the app.
- The health script only reads. It does not use root, change permissions, or touch fans or thermal
  settings.
- Choose a strong password or a key. Anyone who has your login has whatever that account can do, not
  only what SyncNest does with it; consider a separate account without `sudo`.
- The Android signing key is **not** in this repository. Release builds read it from encrypted
  GitHub Actions secrets (see [Building](#building)). The key used up to 2.1 was in the repository and
  is retired; that is why 2.2.0 needs a one-time reinstall.
- Desktop passwords are kept in the operating system's keyring, never in `config.json`.

## Permissions and privacy

| Permission | Why |
|---|---|
| Internet, network state | Reach your server; respect the Wi-Fi setting |
| Notifications | Progress and results |
| Foreground service (data sync) | Continue a large upload |
| Folder access (picker) | Read the folders you choose |
| Photos, media location (optional) | Only for the "all photos" source |

SyncNest has no analytics, ads or third-party server. Your files and server readings go only between
your device and your server. App data is excluded from Android cloud backup.

## Building

Requires JDK 17. The Android app also needs the Android SDK (API 35).

```bash
./gradlew :core:test                 # tests; SSH tests need SFTP_TEST_PORT, SFTP_TEST_USER, SFTP_TEST_KEY
./gradlew :app:assembleRelease       # Android: app/build/outputs/apk/release/app-release.apk
./gradlew :desktop:run               # run the desktop app
./gradlew :desktop:packageDeb        # or packageRpm on Linux, packageMsi on Windows
```

To build only the desktop app on a machine without the Android SDK, set `SYNCNEST_DESKTOP_ONLY=1`.

GitHub Actions does this on every push: engine, file manager and monitor tests against a real SSH
server; the app tests on an Android 14 emulator; Windows and Linux packages; and the Linux desktop app
run against a test server, checking that a sync uploads.

**Signing.** Without a key, Android builds are signed with a throwaway debug key, which cannot update an
installed release. Release builds need four repository secrets (**Settings → Secrets and variables →
Actions**): `SYNCNEST_KEYSTORE_BASE64` (the keystore file, base64-encoded), `SYNCNEST_KEYSTORE_PASSWORD`,
`SYNCNEST_KEY_ALIAS` and `SYNCNEST_KEY_PASSWORD`. Keep a private backup of the keystore: if it is lost,
later versions cannot update the installed app.

**Publishing a release:** set `versionName` and `versionCode` in `app/build.gradle.kts` and `appVersion`
in `desktop/build.gradle.kts`, add `docs/release-notes/vX.Y.Z.md`, and on GitHub open **Actions → Build →
Run workflow** on `main` with **publish** ticked. Pushing a tag `vX.Y.Z` does the same. The release is
created only after all tests pass and only with the release key.

## Troubleshooting

| Problem | What to check |
|---|---|
| Server unreachable | Is the server on? At home: same network. Away: Tailscale connected on the device. |
| Login failed | User name and password or key; `sudo journalctl -u ssh` on the server |
| Different server key | Compare with `ssh-keygen -lf …`. Trust it only if you reinstalled the server. |
| Permission denied | The folder is not writable by your user: see [Folders](#folders) |
| "Python 3 was not found" | `sudo apt install python3` |
| "did not run the health report" | The account is limited to SFTP, or its shell is disabled |
| Temperatures unavailable | Run `sensors` on the server; load drivers with `sudo sensors-detect` |
| No battery shown | `ls /sys/class/power_supply/`; the firmware may not expose it |
| Services show "Unknown" | `systemctl` could not be queried by your user |
| Graphs have gaps | The app was closed or Android delayed the background reading |
| Large upload stops | Set the app's battery usage to **Unrestricted** |
| Android says "App not installed" when updating to 2.2.0 | The signing key changed: uninstall the old version once, then install |
| Web Desktop in the app: "Not installed" | Install it on the server (see [Web Desktop](#web-desktop-server)), then **Check again** |
| Web Desktop in the app: "certificate changed" | Expected after reinstalling the Web Desktop; compare the fingerprint and trust it again |
| Web Desktop on Windows/Linux opens in a normal browser tab | No Edge, Chrome, Chromium or Brave was found; it works the same in a tab |
| Linux: `Depends: libasound2t64 ... not installable` | That was 2.2.0 on Ubuntu 22.04 / Debian 12 / Mint 21. Install 2.2.1 or newer, or use the portable `tar.gz` |
| Windows SmartScreen blocks the installer | **More info → Run anyway**; the installer is not code-signed |
| Desktop: passwords not remembered on Linux | No keyring service is running; Settings shows where they are stored instead |
| Desktop: no tray icon on Linux | Your desktop has no system tray (some GNOME setups need the AppIndicator extension); closing then quits |
| Paste says the name is taken, or adds "(2)" | By design: SyncNest never overwrites a file |
| Web Desktop: page does not open | `sudo syncnest-desktop status`; both lines must say `active`. Use `https://`, not `http://`. Logs: `journalctl -u syncnest-desktop -u syncnest-desktop-web` |
| Web Desktop: password lost | `sudo syncnest-desktop password` makes a new one |

## Known limitations

- One server and one user
- One-way sync; the file manager downloads only files you pick, not whole folders
- Deleting on the server is permanent; there is no recycle bin
- The desktop app has no history graphs over days yet (live charts only), and runs sync only while
  it is open or in the tray
- The Windows installer and app are not code-signed
- Android decides when background work runs, and Android 15+ limits background transfers to about
  6 hours a day
- Drive wear and SMART health need root and are not read; only NVMe temperature, model and state
- Health history exists only for the times the device took a reading, and is not shared between devices
- Automated tests use a virtual server and an Android 14 emulator, which have no battery or
  temperature sensors; those parts are tested with sample Linux data
- Pausing and then cancelling can leave a hidden `.part` file on the server

## Roadmap

Ideas, **not implemented**: folder downloads, a server recycle bin, two-way or offline sync, Jellyfin
library refresh, temperature or disk alerts, SMART health through an opt-in privileged helper,
several servers, a Backups module, macOS build.

## License

MIT License
