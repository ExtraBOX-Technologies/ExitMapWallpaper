# Exit Map Wallpaper

A small, zero-telemetry Android app for GrapheneOS (and any Android 12+ device) that watches your **internet exit point**: the public IP and country the rest of the internet sees. Whenever it changes (a VPN connects, disconnects, or switches servers, or you roam between Wi-Fi and cellular), Exit Map Wallpaper:

1. looks up the new exit IP and its geolocation,
2. renders a dark map **wallpaper** centred on that location, with a pin and an optional status stamp,
3. applies it to your lock screen, home screen, or both, and
4. alerts you with a heads-up notification if the exit **country** changed (or any IP change, if you choose).

You can tell at a glance, on the lock screen, where your traffic leaves the network.

## Features

- **Detects changes immediately, even with the screen off.** A `ConnectivityManager.NetworkCallback` watches every network, VPN tunnels included (`NET_CAPABILITY_NOT_VPN` is removed from the request). Events are debounced by 2.5 s so routes and WireGuard handshakes settle before the lookup. A short wake lock keeps the phone from falling asleep between the event and the new wallpaper, so a change that happens in your pocket is already on the lock screen when you turn it on.
- **Right the moment the screen turns on.** The new pin and info card go up before the map: with the screen off they're drawn over cached tiles (or the slate grid), and the missing tiles download as soon as the screen comes on, about 3 s on a 2018 mid-range phone. When the change is only discovered at screen-on, the card shows about 2 s after the check starts and the full map about 1.5 s later.
- **Fallback checks.** The app checks immediately when monitoring starts, at least every 30 minutes while the phone is awake (for exit changes Android can't see), and when the screen turns on if the last check is more than 2 minutes old, because some VPN server switches are invisible to Android. Screen-on is detected from the display state, which arrives several hundred milliseconds before Android's screen-on broadcast. A lookup that fails mid-switch (DNS or tunnel not up yet) is retried after 5 s, 30 s, and 2 min.
- **No pointless lookups.** Network events fire for more than exit changes: a background cellular network rotating its IPv6 address, DNS changes, a phone unlock. Before each automatic lookup the app compares the network state that can change your exit (the network in use, its interface and addresses, which networks exist) with the state at the last lookup, and skips the request if nothing moved.
- **No false alarms from provider fallback.** ipinfo.io and ipapi.co sometimes place the same VPN IP in different countries. If the IP is unchanged and only the answering provider changed, Exit Map Wallpaper keeps the earlier location instead of raising an alert.
- **Map wallpaper.** Standard OpenStreetMap tiles in a 3×5 grid, darkened on the device with a colour matrix and stitched at your panel's real resolution with the exit coordinate centred exactly. A black overlay sits between the map and everything on top of it, heaviest behind the status bar and the app grid and dock, so place names stay in the background instead of competing with app labels. The pin has a translucent halo, a white ring, and a `#00E676` core.
- **Info card (optional).** A translucent card just below the pin, clear of the notifications the lock screen stacks under its clock: `🇬🇧 LONDON, GB • 185.x.x.x • ISP` plus the time the wallpaper was last updated. With both screens selected, only the lock screen gets the card; the home screen gets the same map without it, so launcher widgets such as clocks and weather don't draw over it.
- **Works offline.** If tiles can't be fetched, the wallpaper falls back to a dark slate grid where they're missing. If the IP lookup fails, the status says *Lookup failed / Offline* and the last good wallpaper stays.
- **Two notification channels.** `Exit status` (silent, ongoing): `Exit: London, GB • 185.x.x.x`, with *Check now* / *Stop* actions. `Exit changes` (high importance, sound and vibration): `Exit Node Changed: London, GB`. Neither puts a dot on the app icon.
- **Settings.** Zoom 4–11, alert on country change or any IP change, wallpaper target (both / lock / home), info card on/off, start on boot.

## Privacy

| | |
|---|---|
| Analytics / crash reporting | **None.** No Firebase, no Google Play Services, no third-party SDKs. |
| Dependencies | Kotlin stdlib, `androidx.core:core-ktx`, `androidx.appcompat:appcompat`, `com.google.android.material:material`. HTTP is plain `HttpURLConnection` and JSON is `org.json`. |
| Backups | Disabled (`allowBackup=false` and data-extraction rules exclude everything). The wallpaper is also set with the system wallpaper backup turned off, because it shows your IP. |
| Cleartext traffic | Disabled. All requests are HTTPS. |
| Storage | Settings, the last exit, and the rendered PNG stay in app-private storage. Map tiles are cached in the app cache dir as long as the tile server's cache headers allow (7 days if it sends none), kept up to 30 days for cheap revalidation. |

**Servers Exit Map Wallpaper contacts**, all with `User-Agent: ExitMapWallpaper-Android/1.0` and no identifiers, cookies, or API keys:

| Host | When | What it learns |
|---|---|---|
| `ipinfo.io` | every check | your exit IP (that's the point) |
| `ipapi.co` | only if ipinfo.io fails or rate-limits | your exit IP |
| `tile.openstreetmap.org` | when a new wallpaper is rendered while the screen is on and the tiles aren't cached | your exit IP plus which map tiles were requested, i.e. the area around the exit IP's geolocation |

These requests go through whatever route your device is using, so with a VPN up they go through the tunnel. That is how Exit Map Wallpaper sees the VPN's exit.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET` | IP lookup and map tiles. On GrapheneOS this is the per-app **Network** toggle, which must stay on. |
| `ACCESS_NETWORK_STATE` | Receive network / VPN change callbacks. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | The long-running monitor. It uses `specialUse` because Android 15+ caps `dataSync` services at 6 hours per 24 hours. |
| `POST_NOTIFICATIONS` | Status and exit-change alerts (asked at runtime on Android 13+). |
| `RECEIVE_BOOT_COMPLETED` | Resume monitoring after reboot (if *Start on boot* is on) and after app updates. |
| `WAKE_LOCK` | Keep the CPU awake for the few seconds between a network change and the updated wallpaper (released as soon as it's applied, 60 s at most). |
| `SET_WALLPAPER` | Apply the rendered map. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Lets the in-app banner open the system "allow background usage" prompt. |

## Installing on GrapheneOS

### Option A: Obtainium (automatic updates)

1. In [Obtainium](https://github.com/ImranR98/Obtainium): *Add App* → paste `https://github.com/ExtraBOX-Technologies/ExitMapWallpaper`.
2. Install the latest release. Each release has one signed APK, `ExitMapWallpaper-<version>.apk`, and Obtainium offers updates as new releases appear.

To publish a release, bump `versionName` (and `versionCode`) in `app/build.gradle.kts` and push a matching tag, such as `v1.0.0`. The [release workflow](.github/workflows/release.yml) refuses to publish if the tag doesn't match or the signing secrets are missing. See [Release signing](#release-signing).

### Option B: adb

```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

The debug build installs as `tech.extrabox.exitmapwallpaper.dev`, alongside a release build.

### First-run setup

1. Open Exit Map Wallpaper and tap **Allow** on the notifications banner.
2. Tap **Exempt** on the battery banner and choose *Allow*. You can also go to *Settings → Apps → Exit Map Wallpaper → App battery usage → **Unrestricted***. Without this, Android may delay checks in Doze or refuse to restart the monitor in the background.
3. On GrapheneOS, check *Settings → Apps → Exit Map Wallpaper → Permissions → **Network*** is allowed.
4. Turn on **Monitoring**, then tap **Check & Refresh Now** to render the first wallpaper.

Material You derives system colours from the wallpaper, so your theme will pick up the map's dark palette.

## How it works

```
NetworkCallback (INTERNET, NOT_VPN removed)
  onAvailable / onLost / onLinkPropertiesChanged
        │  debounce 2.5 s (newer events cancel the pending check, keeping its reasons)
        ▼
single-thread ScheduledExecutorService ◄── immediate check on start
        │                              ◄── timer tick every 5 min
        │                              ◄── screen on
        │                              ◄── "Check & Refresh Now" / notification action (never skipped)
        ▼
CheckPolicy  look up only if: start or retry · network state changed · last check failed
             · screen on, 2 min since the last check · timer, 30 min since the last check
             otherwise, screen on with an unfinished map: just fetch its missing tiles
        ▼
IpLookupClient  ipinfo.io ──(fail / 429 / bad body)──► ipapi.co
        │  both failed → retry in 5 s / 30 s / 2 min (unless a newer event already queued a check)
        ▼
ChangeDetector  same IP but different provider? keep previous geo
                country changed? ip changed? moved > ~1 km?
        ├─► Notifier: heads-up alert (country, or any IP in "Any IP" mode)
        └─► TileMapRenderer → current_exit_map.png → WallpaperApplier
```

### Map tiles

Tiles come from the OpenStreetMap Foundation's servers, so Exit Map Wallpaper follows the [tile usage policy](https://operations.osmfoundation.org/policies/tiles/):

- **Downloads only while the screen is on.** The policy forbids fetching tiles nobody is looking at. If the exit changes while the screen is off, the wallpaper is redrawn from cached tiles (any age up to 30 days, since that costs the servers nothing), or slate grid where none are cached, and the screen-on check fills in the rest.
- **At most 15 tiles per render, over 4 connections** (a browser opens up to 6), with the app's own User-Agent.
- **HTTP caching.** Freshness comes from the server's `Cache-Control` / `Expires` headers (7 days if absent), and stale tiles are revalidated with `If-None-Match` / `If-Modified-Since`, so a repeat visit costs 304 responses, not downloads.
- **Attribution** ("© OpenStreetMap contributors") is drawn at the bottom of the wallpaper.

OSM serves 256-pixel tiles only, so on a dense screen the map is scaled up about 2× and looks slightly soft. The labels stay readable, which a higher zoom level with more tiles would not.

The wallpaper is re-rendered only when the exit IP or location actually changes, when you change a visual setting, or when the previous render was missing tiles. In that last case it is re-applied only if more tiles came through. Re-applying a wallpaper also re-runs the system's Material You colour extraction, so Exit Map Wallpaper avoids doing it needlessly.

### Source layout

```
app/src/main/java/tech/extrabox/exitmapwallpaper/
├── model/ExitInfo.kt          exit observation + flag emoji / country helpers
├── data/Prefs.kt              SharedPreferences wrapper (settings + last state)
├── network/IpLookupClient.kt  HttpURLConnection client, ipinfo → ipapi fallback, JSON parsers
├── map/WebMercator.kt         slippy-map math + 3×5 tile grid planner (pure Kotlin, unit-tested)
├── map/TileSource.kt          OSM tile download + HTTP-header disk cache
├── map/TileCachePolicy.kt     Cache-Control / Expires freshness rules (unit-tested)
├── map/DarkTileFilter.kt      colour matrix that turns light OSM tiles dark (unit-tested)
├── map/MapScrim.kt            overlay between the map and the pin, card and launcher (unit-tested)
├── map/TileMapRenderer.kt     Canvas compositing: tiles, overlay, pin, card, attribution
├── wallpaper/WallpaperApplier.kt
├── wallpaper/WallpaperPlan.kt  which screens get which image, with or without the card (unit-tested)
├── core/ChangeDetector.kt     pure "should we alert / re-render" logic
├── core/CheckPolicy.kt        pure "is this check worth an IP lookup" logic + network snapshot
├── core/ExitChecker.kt        process-wide engine on one executor
├── core/Notifier.kt           channels + notifications
├── service/ExitMonitorService.kt
├── receiver/BootReceiver.kt
└── ui/MainActivity.kt
```

## Building

Requirements: JDK 17 and an Android SDK with `platforms;android-36` and `build-tools;37.0.0`. Gradle 9.6.1 comes via the wrapper.

```bash
./gradlew testDebugUnitTest      # JVM unit tests (Mercator math, JSON parsing, fallback, change detection)
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release-unsigned.apk (or app-release.apk if signed)
```

To try a build on an older phone (shipped builds need Android 12+), lower minSdk for that build only. Android 10 (API 29) has been checked on a Samsung Galaxy A6+:

```bash
./gradlew -Pexitmapwallpaper.minSdk=29 assembleDebug
```

### Release signing

Release APKs are signed in CI from three repository secrets. Generate the key once (keytool's default PKCS12 format uses one password for the store and the key):

```bash
keytool -genkeypair -v -keystore exitmapwallpaper-release.jks -alias exitmapwallpaper \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -i exitmapwallpaper-release.jks | gh secret set SIGNING_KEYSTORE_BASE64 --repo ExtraBOX-Technologies/ExitMapWallpaper
gh secret set SIGNING_STORE_PASSWORD --repo ExtraBOX-Technologies/ExitMapWallpaper   # prompts for the value
gh secret set SIGNING_KEY_ALIAS --repo ExtraBOX-Technologies/ExitMapWallpaper --body exitmapwallpaper
```

For local signed builds, create a git-ignored `keystore.properties` in the repo root with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`.

Keep the keystore safe and backed up. Android only installs updates signed with the same key, so losing it means every user has to uninstall and reinstall. Debug APKs built on CI use a fresh debug key on every run, so they can't update each other.

## Limitations

- **Some VPN server switches are invisible to Android.** If a VPN client changes servers inside the same tunnel interface without changing addresses or routes, no network event fires. The screen-on check (2 minutes after the last one), the 30-minute check, or *Check & Refresh Now* will catch it.
- **Deep sleep pauses the 30-minute timer.** The timer counts only while the CPU is awake, so a check that came due during sleep runs when the screen turns on.
- **Geolocation is only as good as the IP database.** VPN exit IPs are sometimes placed in the wrong city, or even the wrong country.
- **The previous wallpaper isn't restored.** Switching the target from *Both* to *Lock only* leaves the last map on the home screen until you change it.

## Credits

Map data and tiles © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), served by the [OpenStreetMap Foundation](https://osmfoundation.org/). The attribution is drawn on the wallpaper. IP geolocation by [ipinfo.io](https://ipinfo.io) and [ipapi.co](https://ipapi.co).

## License

[MIT](LICENSE). Map tiles and data are © OpenStreetMap contributors under the [ODbL](https://www.openstreetmap.org/copyright).
