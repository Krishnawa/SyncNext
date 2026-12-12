# Telegram Jellyfin Sync

Copies videos from the tablet's Telegram download folder to a Jellyfin movies folder over SFTP.
Android 8.0 or newer. Kotlin, Jetpack Compose, WorkManager, JSch (maintained fork).

## 1. Build the APK

**Option A: GitHub (nothing to install)**
1. Create a **private** GitHub repository.
2. Upload the contents of this folder to it. `.github` is a hidden folder, so check it arrived.
   If not, use *Add file > Create new file*, name it `.github/workflows/build.yml` and paste the contents.
3. Open **Actions > Build APK**. When the run is green, download `TelegramJellyfinSync-apk`,
   unzip it, and copy `app-release.apk` to the tablet.

**Option B: Android Studio**
Open this folder, let Gradle sync, then run `./gradlew :app:assembleRelease`.
The APK is at `app/build/outputs/apk/release/app-release.apk`.

The signing key in `signing/` lets every build update the installed app. Keep the repository private.

## 2. Prepare the Ubuntu server

```bash
sudo apt install openssh-server acl
sudo setfacl -m u:my:rwx /srv/media/Movies     # let user "my" add files
sudo -u jellyfin ls /srv/media/Movies          # Jellyfin must be able to read it
ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub   # fingerprint to compare in the app
```

Uploaded files get mode 0644 so Jellyfin can read them.

Optional SSH key login instead of a password (run on any computer, then import the private key file
`tablet_key` into the app and delete other copies):

```bash
ssh-keygen -t ed25519 -f tablet_key
ssh-copy-id -i tablet_key.pub my@192.168.1.200
```

## 3. First run on the tablet

1. Install the APK (allow installing from unknown sources) and allow notifications.
2. **Settings > Choose folder**: select `Download/Telegram` and tap *Use this folder*.
3. Enter the password or key, then **Save and test connection**. Compare the fingerprint, tap **Trust**.
4. **Dashboard > Sync Now** (this is the start-sync button).
5. For large background uploads, set the app's battery usage to **Unrestricted**.

## How it behaves

- Automatic sync runs on app launch and every 6 hours (configurable), on Wi-Fi/Ethernet only unless
  mobile data is allowed. **Sync Now works on any network**, because you asked for it.
- Only the listed video extensions, and only files directly in the chosen folder (no subfolders).
- A file changed within the last minute is left for the next run, in case it is still being written.
- Same name and size on the server: skipped. Same name, different size: reported as a conflict and
  left alone. Nothing on the server is overwritten and nothing on the tablet is changed.
- Already uploaded files stay skipped even if you later move them on the server.
  *History > Clear history* allows them to be uploaded again.
- Uploads go to a hidden `.tgsync-*.part` file, renamed only once the size matches.
  Resume compares the last 256 KB of the partial file; there is no full-file checksum.
- **Pause** keeps the partial file. **Cancel** during an upload removes it. Automatic sync may
  upload that file again later; turn it off in Settings if you don't want that.
- Publishing uses a hard link so it cannot overwrite. On filesystems without hard links (exFAT, SMB)
  it checks and then renames, which leaves a very small race if something else creates the same name.
- Android controls background timing, and Android 15+ limits background data-transfer services to
  about 6 hours per day. An interrupted upload resumes on a later run or when you open the app.

## Tests

`core/` holds the transfer logic and its tests, which run against a real SSH server.
See `.github/workflows/build.yml` for the environment variables they need.
