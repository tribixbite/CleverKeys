export const site = {
  name: 'CleverKeys',
  tagline: 'Tap, swipe or dictate. Open source. Offline.',
  description:
    'An open-source Android keyboard with no internet permission. Autocorrect and next-word suggestions, clipboard manager, terminal keys, 246 assignable commands, 88 layouts, 49 themes, optional swipe typing and offline voice input.',
  url: 'https://cleverkeys.app',
  repo: 'https://github.com/tribixbite/CleverKeys',
  mlRepo: 'https://github.com/tribixbite/CleverKeys-ML',
  fdroid: 'https://f-droid.org/packages/tribixbite.cleverkeys',
  releases: 'https://github.com/tribixbite/CleverKeys/releases/latest',
  // SHA-256 of the release signing certificate. F-Droid pins the same value
  // (metadata/fdroid/tribixbite.cleverkeys.yml AllowedAPKSigningKeys); users check it
  // once after the first install, after which Android enforces it on every update.
  signerSha256: '3c70de8852fca5bb279c9998d558ea7606131f1f937af35cc943eee1aedfb97e',
  appVerifier: 'https://github.com/soupslurpr/AppVerifier',
  // Obtainium tracks GitHub releases directly, so users get updates the moment
  // the release pipeline publishes — no 24–48h F-Droid lag. Keep this identical to the
  // README badge link: it needs verifyLatestTag=true, or Obtainium reports "Could not find
  // a suitable release" while dev pre-releases fill the first page (baaf89366).
  obtainium:
    'https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22tribixbite.cleverkeys%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ftribixbite%2FCleverKeys%22%2C%22author%22%3A%22tribixbite%22%2C%22name%22%3A%22CleverKeys%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22filterReleaseTitlesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22filterReleaseNotesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22verifyLatestTag%5C%22%3Atrue%2C%5C%22dontSortReleasesList%5C%22%3Afalse%2C%5C%22useLatestAssetDateAsReleaseDate%5C%22%3Afalse%2C%5C%22trackOnly%5C%22%3Afalse%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%22%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%2C%5C%22releaseDateAsVersion%5C%22%3Afalse%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Afalse%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22autoApkFilterByArch%5C%22%3Atrue%2C%5C%22appName%5C%22%3A%5C%22CleverKeys%5C%22%2C%5C%22exemptFromBackgroundUpdates%5C%22%3Afalse%2C%5C%22skipUpdateNotifications%5C%22%3Afalse%2C%5C%22about%5C%22%3A%5C%22On-device%20gesture%20keyboard%20for%20Android%5C%22%7D%22%7D',
  icon: 'https://raw.githubusercontent.com/tribixbite/CleverKeys/main/res/mipmap-xxxhdpi/ic_launcher.png',
  license: 'GPL-3.0',
  author: 'tribixbite',
  basedOn: 'Julow/Unexpected-Keyboard',
} as const

export type NavItem = { label: string; href: string; external?: boolean }

export const primaryNav: NavItem[] = [
  { label: 'Wiki', href: '/wiki/' },
  { label: 'Demo', href: '/demo/' },
  { label: 'Specs', href: '/specs/' },
  { label: 'GitHub', href: site.repo, external: true },
]

export type Feature = {
  title: string
  blurb: string
  glyph: 'brain' | 'lock' | 'clipboard' | 'gesture' | 'terminal' | 'source' | 'globe' | 'waveform'
  accent?: string
}

export const features: Feature[] = [
  {
    title: 'Autocorrect and suggestions',
    blurb:
      'Typos fixed as you tap, suggestions while you type and next-word prediction, all on by default. Backspace undoes a correction.',
    glyph: 'brain',
  },
  {
    title: 'Clipboard manager',
    blurb:
      'Unlimited, persistent history with search, pins, a to-do list, tags, drag-to-reorder and media. It survives reboots without root.',
    glyph: 'clipboard',
  },
  {
    title: 'Every key does more',
    blurb:
      '8 short swipes per key: 208 on the letter keys alone. Assign any of 246 built-in commands, a text macro or an app shortcut.',
    glyph: 'gesture',
  },
  {
    title: 'Terminal keys',
    blurb:
      'Ctrl, Fn and arrows on the standard layout; Alt, Meta, Esc and Tab as extra keys. Termux and other terminals are detected and never autocorrected.',
    glyph: 'terminal',
  },
  {
    title: 'Private by design',
    blurb:
      'No internet permission. No analytics, telemetry or cloud sync. One switch controls everything the keyboard learns.',
    glyph: 'lock',
  },
  {
    title: 'Layouts, languages, themes',
    blurb:
      '88 layouts, dictionaries for 21 languages and 49 themes, with an in-app key editor and a theme creator for your own.',
    glyph: 'globe',
  },
  {
    title: 'Swipe typing, optional',
    blurb:
      'An on-device swipe engine that works on any layout: 33–56 ms from finger up to word typed on three test phones. One switch turns it off.',
    glyph: 'gesture',
  },
  {
    title: 'Offline voice input',
    blurb:
      'Dictation recognised on the phone by a Moonshine speech model you import once as a voice pack (English). Off by default; audio is never stored or sent anywhere.',
    glyph: 'waveform',
  },
  {
    title: 'Fully open source',
    blurb:
      'GPL-3.0. The app, the swipe model, its training code, datasets and test harness are all public.',
    glyph: 'source',
  },
]

export const bundledLanguages = [
  'English',
  'Spanish',
  'French',
  'Portuguese',
  'Italian',
  'German',
  'Swedish',
]
// Same order as README.md "Downloadable Language Packs" (14 languages).
export const downloadableLanguages = [
  'Dutch',
  'Russian',
  'Ukrainian',
  'Greek',
  'Bulgarian',
  'Macedonian',
  'Hebrew',
  'Persian',
  'Arabic',
  'Turkish',
  'Indonesian',
  'Malay',
  'Tagalog',
  'Swahili',
]

export const stats = [
  { label: 'Key commands', value: '246' },
  { label: 'Layouts', value: '88' },
  { label: 'Languages', value: '21' },
  { label: 'Network perms', value: '0' },
]
