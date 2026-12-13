# SyncNest

**Your personal cloud. Your files. Your server.**

SyncNest is an Android app that copies your files to your own Ubuntu server over SFTP, and shows how
that server is doing. There is no cloud account and no extra service to run: it uses the SSH server
you already have.

**Latest version: 2.1.0** · Android 8.0 or newer · app ID `com.homelab.tgsync`

## Contents

- [Goals and features](#goals-and-features)
- [What SyncNest does and does not do](#what-syncnest-does-and-does-not-do)
- [Screenshots](#screenshots)
- [Architecture](#architecture)
- [Server setup](#server-setup)
- [Installing the app](#installing-the-app)
- [Connecting](#connecting)
- [File synchronization](#file-synchronization)
- [Server Health Dashboard](#server-health-dashboard)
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
- Server disk space and folder sizes
- Server Health Dashboard: CPU, temperatures, memory, disks, network, battery, power, services,
  with graphs over 1 hour to 7 days
- Works on your home network and, away from home, over Tailscale

## What SyncNest does and does not do

| | What it means | In SyncNest? |
|---|---|---|
| File synchronization | Copying files from the device to the server | **Yes**, one way: device to server. Nothing is deleted or downloaded. |
| Remote file browsing | Opening and managing files that are on the server | **No.** The Storage page shows only folder sizes and file counts. |
| Server monitoring | Reading the server's health | **Yes**, read-only. It cannot restart, configure or control anything. |
| Media streaming | Playing your movies and music from the server | **No.** Use a media server such as [Jellyfin](https://jellyfin.org) and point it at the synced folders. |

## Screenshots

Placeholders: add images to `docs/screenshots/` with these names.

| Screen | File |
|---|---|
| Home | `docs/screenshots/home.png` |
| A sync module | `docs/screenshots/module.png` |
| Queue and history | `docs/screenshots/queue.png` |
| Server health overview | `docs/screenshots/health-overview.png` |
| Health graphs | `docs/screenshots/health-graphs.png` |
| Settings | `docs/screenshots/settings.png` |

## Architecture

```
Android device                                             Ubuntu server
┌──────────────────────────────────────────┐              ┌───────────────────────────┐
│ app  Compose UI · WorkManager · Room     │              │ OpenSSH (port 22)         │
│      Keystore-encrypted credentials      │   SSH/SFTP   │  ├─ SFTP subsystem  ◀─ files
│ core sync engine · SFTP client           │─────────────▶│  ├─ sha256sum   ◀─ verification
│      monitor client · parser · rates     │  LAN or      │  └─ python3 -   ◀─ health script
│      syncnest_monitor.py (sent to server)│  Tailscale   │        reads /proc, /sys  │
└──────────────────────────────────────────┘              └───────────────────────────┘
```

| Path | Contents |
|---|---|
| `core/` | Plain Kotlin, no Android: transfer engine, SSH/SFTP, monitor script, parsing, rates, graph statistics |
| `app/…/data` | Profiles, settings and secrets, sync history database, health history database, file sources |
| `app/…/sync` | Upload queue, background jobs, notifications |
| `app/…/health` | Health readings and the 15-minute background sampler |
| `app/…/ui` | Screens and graphs |
| `ci/`, `.github/` | Tests on a throwaway server and emulator, and the release job |

**Technology:** Kotlin 2.0, Jetpack Compose (Material 3, light and dark), WorkManager, Room,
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

1. Open the latest [release](../../releases/latest) and download `SyncNest-<version>.apk` on the device.
2. Open it and allow your browser or file manager to install apps when Android asks.
3. **Updating: install over the existing app. Do not uninstall**, or settings and history are lost.

To check the download: `sha256sum -c SyncNest-<version>.apk.sha256`.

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

## Security

- SSH host keys are pinned: you accept the fingerprint once, and a different key is refused.
- Password, private key and passphrase are encrypted with an AES-GCM key held in the Android Keystore.
- Public IP addresses are rejected. Nothing new is exposed on the server.
- The only commands the app runs are `sha256sum -- <file>` (the file name is shell-quoted) and the
  fixed `python3 -` health command. There is no way to type a command in the app.
- The health script only reads. It does not use root, change permissions, or touch fans or thermal
  settings.
- Choose a strong password or a key. Anyone who has your login has whatever that account can do, not
  only what SyncNest does with it; consider a separate account without `sudo`.
- The signing key in `signing/` is what lets updates install over each other. **Keep this repository
  private.** Anyone with that key can build an app that Android accepts as an update.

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

Requires JDK 17 and the Android SDK (API 35).

```bash
./gradlew :core:test              # tests; SSH tests need SFTP_TEST_PORT, SFTP_TEST_USER, SFTP_TEST_KEY
./gradlew :app:assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

GitHub Actions does this on every push: engine and monitor tests against a real SSH server, then on an
Android 14 emulator an upgrade from the earlier versions and the app tests.

**Publishing a release:** set `versionName` and `versionCode`, add `docs/release-notes/vX.Y.Z.md`, and
on GitHub open **Actions → Build APK → Run workflow** on `main` with **publish** ticked. Pushing a tag
`vX.Y.Z` does the same. The release is created only after all tests pass.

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

## Known limitations

- One server and one user
- One-way sync; no downloading, browsing or deleting of server files
- Android decides when background work runs, and Android 15+ limits background transfers to about
  6 hours a day
- Drive wear and SMART health need root and are not read; only NVMe temperature, model and state
- Health history exists only for the times the device took a reading, and is not shared between devices
- Automated tests use a virtual server and an Android 14 emulator, which have no battery or
  temperature sensors; those parts are tested with sample Linux data
- Pausing and then cancelling can leave a hidden `.part` file on the server

## Roadmap

Ideas, **not implemented**: remote file browser and downloads, two-way or offline sync, Jellyfin
library refresh, temperature or disk alerts, SMART health through an opt-in privileged helper,
several servers, a Backups module.

## License

No license has been chosen. This is a private project and all rights are reserved by its owner.
