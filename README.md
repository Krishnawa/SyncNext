# SyncNest

**Your personal cloud. Your files. Your server.**

Copies files from an Android tablet to an Ubuntu home server over SFTP, one module at a time.
Version 2.0 of Telegram Jellyfin Sync: same app ID (`com.homelab.tgsync`) and signing key.
Android 8.0 or newer.

| Module | Suggested source | Server folder | Types |
|---|---|---|---|
| Movies | Download/Telegram (top level only) | /srv/media/Movies/ | mkv mp4 avi mov wmv m4v webm mpeg mpg ts |
| Music | Music | /srv/media/Music/ | flac wav mp3 m4a aac ogg opus alac aiff ape wma |
| Photos | a folder, or all photos on the device | /srv/media/Photos/ | jpg jpeg png webp heic heif gif bmp tiff dng |
| Documents | Documents | /srv/media/Documents/ | pdf doc docx xls xlsx ppt pptx txt csv rtf epub |
| Custom (any number) | any folder | you choose | chosen types, or all files |

## Upgrading from Telegram Jellyfin Sync

1. Download `SyncNest-apk` from **Actions > Build APK** and install `app-release.apk` over the old app.
   **Do not uninstall first**, or settings and history are lost.
2. Your server login, trusted server key, Telegram folder, schedule and upload history carry over to
   the Movies module. The app is now called SyncNest.
3. Open **Settings**, check the Tailscale address, and tap **Save and test connection**.
4. Choose folders for the other modules. They do nothing until you do.

## Server setup

```bash
sudo mkdir -p /srv/media/{Movies,Music,Photos,Documents,Custom}
sudo apt install acl
sudo setfacl -R -m u:my:rwX /srv/media/{Movies,Music,Photos,Documents,Custom}
sudo -u jellyfin ls /srv/media/Movies      # Jellyfin must be able to read it
```

Uploaded files get mode 0644 and new folders 0755, so other accounts on the server can read them.
If documents or photos should be private: `sudo chmod 750 /srv/media/Documents` and grant access with ACLs.

## Away from home (Tailscale)

- Install Tailscale on the server and the tablet, signed in to the same tailnet.
  `tailscale ip -4` on the server should show the address in Settings.
- The app tries the local address first, then Tailscale, then the MagicDNS name if you enter one.
- Do not forward port 22 on your router. The app refuses public IP addresses.
- Leave Tailscale SSH (`tailscale up --ssh`) off. It replaces normal SSH on the Tailscale address
  and presents a different server key.
- Automatic sync stays on Wi-Fi unless a module allows mobile data. "Sync now" works on any network.

## How syncing behaves

- One transfer at a time; other modules wait in the Queue.
- Uploads go to a hidden `.tgsync-*.part` file and get their real name only when complete.
- Nothing on the server is overwritten and nothing on either side is deleted
  (except the app's own `.part` files).
- With SHA-256 verification on (the default), each upload is checked against the original. Large movies
  take longer because they are read twice and hashed on the server. It can be turned off per module.
  Checksums use `sha256sum` over SSH; an SFTP-only account falls back to downloading each file again.
- A file with the same name but different content is reported as **CONFLICT** and left alone. This
  includes a document you edited after it was synced: the server keeps the first version.
- Files changed within the last minute wait for the next run.
- **Pause** keeps the partial upload. **Cancel** during a transfer removes it. Cancelling a module that
  is already paused leaves its hidden `.part` file on the server.
- Folder layout options (artist/album, genre, year/month) apply to new uploads only.
- Android decides when background jobs run, and Android 15+ limits background transfers to about
  6 hours a day. For large files set the app's battery usage to **Unrestricted**.

## Code layout and extending

- `core/` - transfer engine and SFTP, plain Kotlin, no Android. A new module type is one entry in
  `ModuleType`, plus adding it to the defaults in `data/Profiles.kt` if it should appear by itself.
- `app/data` - profiles, settings (Keystore-encrypted secrets), Room history, file sources.
- `app/sync` - the queue, WorkManager jobs and notifications.
- `app/ui` - Compose screens.

Not built yet: remote file browser, downloads, offline sync, Jellyfin refresh, Immich, server search,
backup verification, several servers or users, storage alerts, integrity reports, and a Backups module
(a custom folder with a blank type list copies everything).

## Build and tests

GitHub Actions builds the APK (`.github/workflows/build.yml`), or run
`./gradlew :app:assembleRelease`. CI runs the engine tests against a real SSH server, and on an
Android 14 emulator an upgrade from version 1 plus app tests (`ci/emulator-test.sh`).
The signing key in `signing/` lets updates install. Keep this repository private.
