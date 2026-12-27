# Clipboard Privacy

> **Note:** As of v1.4.0, the canonical version of this specification lives at
> [`docs/wiki/specs/clipboard/privacy-spec.md`](../wiki/specs/clipboard/privacy-spec.md) and renders at <https://cleverkeys.app/specs/clipboard/privacy-spec/>.
> This file is preserved for cross-references but may not be kept in sync.

## Overview

CleverKeys includes privacy features for the clipboard history system, primarily automatic exclusion of clipboard entries from password managers. When enabled, CleverKeys skips storing clipboard content when it can tell that the foreground app is a known password manager. That detection is best effort: the manifest does not request usage access (`PACKAGE_USAGE_STATS`), so Android rarely reveals the foreground app, and the setting's own description says to rely on the sensitive-content flag (`clipboard_respect_sensitive_flag`, Android 13+).

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/Config.kt` | `Defaults.PASSWORD_MANAGER_PACKAGES` | Set of excluded package names |
| `src/main/kotlin/tribixbite/cleverkeys/clipboard/ClipboardHistoryService.kt` | `getForegroundAppPackage()` | Detects current foreground app |
| `src/main/kotlin/tribixbite/cleverkeys/clipboard/ClipboardHistoryService.kt` | `isPasswordManagerApp()` | Checks if package is excluded |
| `src/main/kotlin/tribixbite/cleverkeys/clipboard/ClipboardHistoryService.kt` | `addCurrentClip()` → `captureClip()` | Skips storage if excluded app |
| `src/main/kotlin/tribixbite/cleverkeys/ui/settings/sections/ClipboardSection.kt` | Clipboard section | UI toggle for feature |

## Architecture

```
Clipboard Change Event (onPrimaryClipChanged)
       |
       v
+----------------------+
| ClipboardHistory     | -- System notifies of clipboard change
| Service              |
+----------------------+
       |
       v
+----------------------+
| getForegroundApp     | -- Detect which app copied
| Package()            |
+----------------------+
       |
       v
+----------------------+
| isPasswordManager    | -- Check against exclusion list
| App()                |
+----------------------+
       |
       v
+----------------------+
| IS_SENSITIVE flag    | -- Android 13+ sensitive content check
| (API 33+)           |
+----------------------+
       |
       v (if NOT excluded)
+------ text? --------+------- URI? ---------+
|                      |                      |
v                      v                      |
addClip(text)          Dispatchers.IO         |
                       processClipUri(uri)    |
                            |                 |
                   +--------+--------+        |
                   | text/* | media  |        |
                   v        v        |        |
              readTextFromUri  check media    |
                            toggles           |
                            |                 |
                   clipboard_media_enabled?   |
                   clipboard_text_only?       |
                            |                 |
                   (if both pass)             |
                   saveMedia() + addMediaClip |
+------------------------------------------+
```

### Media Privacy Gating

Media capture is gated by two independent settings:
- `clipboard_media_enabled` (default: true) — master toggle for media capture
- `clipboard_text_only` (default: false) — hides media from display AND blocks capture

Both must allow media for it to be captured. Media files are stored in app-private `filesDir/clipboard_media/` and excluded from Android Auto Backup.

## Configuration

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `clipboard_exclude_password_managers` | Boolean | true | Skip clipboard from password managers |
| `clipboard_respect_sensitive_flag` | Boolean | true | Honor Android 13+ IS_SENSITIVE flag |
| `clipboard_media_enabled` | Boolean | true | Enable media clipboard capture |
| `clipboard_text_only` | Boolean | false | Hide media, block media capture |

## Implementation Details

### Supported Password Managers

Package names recognized (defined in `Config.kt`):

| App | Package Name |
|-----|--------------|
| Bitwarden | `com.x8bit.bitwarden` |
| 1Password | `com.onepassword.android`, `com.agilebits.onepassword` |
| LastPass | `com.lastpass.lpandroid` |
| Dashlane | `com.dashlane` |
| KeePass2Android | `keepass2android.keepass2android`, `keepass2android.keepass2android_nonet` |
| KeePassDX | `com.kunzisoft.keepass.free`, `com.kunzisoft.keepass.pro`, `com.kunzisoft.keepass.libre` (#86) |
| OpenKeePass | `de.slackspace.openkeepass` |
| Enpass | `io.enpass.app` |
| NordPass | `com.nordpass.android.app.password.manager` |
| RoboForm | `com.siber.roboform` |
| Keeper | `com.callpod.android_apps.keeper` |
| Proton Pass | `proton.android.pass` |
| SafeInCloud | `com.safeincloud` |
| mSecure | `com.msecure` |
| Zoho Vault | `com.zoho.vault` |
| Sticky Password | `com.stickypassword.android` |
| Browsers (#86, credentials copied from a browser's password manager) | `com.android.chrome`, `com.chrome.beta`, `com.chrome.dev`, `com.chrome.canary`, `com.microsoft.emmx`, … (see `Config.PASSWORD_MANAGER_PACKAGES`) |

(Table re-derived from `Config.PASSWORD_MANAGER_PACKAGES` on 2026-10-23; the set in `Config.kt` is authoritative.)

### Foreground App Detection

Primary method uses `UsageStatsManager`. It returns a package only when usage access has been
granted, which CleverKeys never requests (abridged):

```kotlin
private fun getForegroundAppPackage(): String? {
    val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE)
        as UsageStatsManager
    val endTime = System.currentTimeMillis()
    val startTime = endTime - 5000  // Last 5 seconds

    val usageStats = usageStatsManager.queryUsageStats(
        UsageStatsManager.INTERVAL_DAILY, startTime, endTime
    )
    return usageStats.maxByOrNull { it.lastTimeUsed }
        ?.takeIf { it.lastTimeUsed > startTime }?.packageName
}
```

Fallback uses `ActivityManager.getRunningTasks` (deprecated; on current Android it reports only the
caller's own tasks). A `SecurityException` from either call is caught and read as "unknown":

```kotlin
private fun getForegroundAppPackageFallback(): String? {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE)
        as ActivityManager
    val runningTasks = activityManager.getRunningTasks(1)
    return runningTasks.firstOrNull()?.topActivity?.packageName
}
```

### Exclusion Check

```kotlin
private fun isPasswordManagerApp(packageName: String?): Boolean {
    if (packageName == null) return false
    return Defaults.PASSWORD_MANAGER_PACKAGES.contains(packageName)
}

// captureClip(), abridged
if (capture.excludePasswordManagers) {
    val foregroundApp = getForegroundAppPackage()
    if (isPasswordManagerApp(foregroundApp)) {
        return  // Skip storage
    }
}
// then the IS_SENSITIVE check, then text / URI handling
```

### Settings UI

```kotlin
SettingsSwitch(
    title = stringResource(R.string.clipboard_exclude_password_managers_title),   // "Exclude Password Managers"
    description = stringResource(R.string.clipboard_exclude_password_managers_desc),
    checked = clipboardExcludePasswordManagers,
    onCheckedChange = {
        clipboardExcludePasswordManagers = it
        saveSetting("clipboard_exclude_password_managers", clipboardExcludePasswordManagers)
    }
)
```

### Security Considerations

- **Detection Timing**: Foreground app checked at moment clipboard changes
- **False Positives**: Very low - package names are specific
- **False Negatives**: Apps not in list won't be excluded, and neither is a listed app whenever
  Android does not reveal the foreground app (the usual case without usage access)
- **Privacy**: Detection is purely local, no data leaves device

### Limitations

- Needs usage access to see the foreground app; CleverKeys does not request it, so the exclusion
  rarely fires. The IS_SENSITIVE flag (Android 13+) is the dependable filter
- New password managers must be added to the package list manually
- Does not analyze clipboard content - only checks source app

## Private Copy (#156)

> **Canonical spec:** [`docs/wiki/specs/clipboard/private-copy-spec.md`](../wiki/specs/clipboard/private-copy-spec.md)
> (renders at <https://cleverkeys.app/specs/clipboard/private-copy-spec/>).
> **User guide:** [`docs/wiki/clipboard/private-copy.md`](../wiki/clipboard/private-copy.md).
> **Design doc:** [`docs/history/audits/remediation-plans/156-private-copy-paste.md`](../history/audits/remediation-plans/156-private-copy-paste.md).
> This section is an engineering-notes summary; see the canonical spec for full detail.

Private copy adds a copy path that stores selected text directly into `ClipboardDatabase`
with an `is_private` marker and **never** calls `ClipboardManager`. It complements the
password-manager exclusion above: exclusion prevents *capture* of OS-clipboard content from
sensitive apps, while private copy provides a *deliberate* capture route that bypasses the OS
clipboard entirely.

### Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `activities/PrivateCopyProcessTextActivity.kt` | `onCreate` → `handle()` | Exported (but `android:enabled="false"`) `ACTION_PROCESS_TEXT` selection-toolbar receiver; entry point B |
| `clipboard/PrivateCopyIntentParser.kt` | `parse()` | Pure-JVM validation; the only intent-reading code (no `Intent` param, so no `clipData`/URI reachable) |
| `clipboard/PrivateCopyRateLimiter.kt` | `tryAcquire()` | Sliding-window 10/caller/min + 30/min global |
| `ClipboardHistoryService.kt` | `addPrivateClip()`, `privateCopy()`, `storeClip()` | Shared core with `addClip`; private path passes `rewriteOsClipboard = false` (never `systemClipboardRewrite`) |
| `ClipboardDatabase.kt` | `PrivateClipMergeRule`, `onUpgrade` (V4→V5), `exportToJSON(includePrivate)` | V5 schema, sticky-privacy dedup, export exclusion |
| `ClipboardHistoryView.kt` | `copyEntryToSystemClipboard()`, `privateBadge` | Confirm gate + lock badge |
| `KeyValue.kt` | `Editing.COPY_PRIVATE`, `"copy_private"` (key-font glyph U+E039; was the text `🔒⎘` until 2026-10-08) | In-IME editing key; entry point A |
| `ui/settings/sections/ClipboardSection.kt` | toggle + `setPrivateCopyToolbarComponentEnabled()` | Settings toggle flips the manifest-disabled component |

### Schema V5

`DATABASE_VERSION = 5`. O(1) `ALTER TABLE ADD COLUMN` on all three tables
(`clipboard_entries`, `pinned_entries`, `todo_entries` — pin/todo COPY semantics carry the marker):

- `is_private INTEGER NOT NULL DEFAULT 0`
- `source_package TEXT` (nullable) — provenance (`EditorInfo.packageName`, `getCallingPackage()`, or `"direct-launch"`)

Dedup is sticky: `is_private` ORs across duplicate copies; `source_package` most-recent-non-null wins.

Pin and Add to To-dos take the marker and source from the ROW being copied, and
`ClipboardDatabase.pinEntry` / `addTodoEntry` OR in any private row with the same text
(`getPrivateMarker`: exact text, then trimmed). They store the text verbatim, like an edit does, so
a private row edited to start or end with whitespace keeps both its text and its marker.
`historyEntryIsPrivate`, asked before a saved edit is put on Android's clipboard, considers text
rows only and answers private when any row with the text is; an unreadable answer counts as private.

### Export policy (option B)

`exportToJSON(includePrivate)` excludes private entries from **plaintext** exports (counted in the
summary) and includes them in **encrypted (CKENC)** exports with the marker round-tripping through
restore.

### Threat model

The PROCESS_TEXT activity is exported but ships disabled (`android:enabled="false"`); the settings
toggle flips the component. It is strictly inbound (text in → local row + toast → `finish()` with
`RESULT_CANCELED`), never returns a result, never reads a URI, is rate-limited (before the
"too large" message as well as before storing), and records
kernel-attested provenance. See the design doc §6 for the full exported-surface analysis.

### Tests

Pure JVM: `PrivateCopyIntentParserTest` (14), `PrivateCopyRateLimiterTest` (9),
`PrivateClipMergeRuleTest` (9). MockK: `PrivateCopyServiceTest` (7, the entry point and the
write-back gate), `PrivateCopyOsClipboardTest` (3, pins `verify(exactly = 0) { setPrimaryClip }`
for a private copy of a link the sanitizer cleans, write-back on). Instrumented:
`PrivateCopyProcessTextActivityTest` (10), `ClipboardDatabaseV5MigrationTest` (11),
`PrivateCopyEditingKeyTest` (5), `ClipboardPanelPrivateBadgeTest` (14). (`@Test` counts at 2.0.0.)
