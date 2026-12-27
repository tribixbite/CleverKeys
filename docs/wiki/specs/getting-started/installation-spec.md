---
title: Installation - Technical Specification
user_guide: /wiki/getting-started/installation/
status: implemented
version: v2.0.0
---

# Installation Technical Specification

## Overview

CleverKeys distribution through F-Droid, GitHub, and Obtainium with per-ABI APK builds.

## Source Location Reference

All facts in the [Installation wiki page](../../getting-started/installation.md) are sourced from:

| Fact | Source File | Line(s) | Value |
|------|------------|---------|-------|
| minSdk 24 | `build.gradle` | 237 | `minSdk 24` |
| targetSdk 34 | `build.gradle` | 238 | `targetSdkVersion 34` |
| compileSdk 34 | `build.gradle` | 228 | `compileSdk 34` |
| Version 2.0.0 | `build.gradle` | 149-151 | `VERSION_MAJOR=2, MINOR=0, PATCH=0` |
| Version code scheme | `build.gradle` | 154-156, 164 | `MAJOR*10000 + MINOR*100 + PATCH` |
| ABI codes | `build.gradle` | 184 | `armeabi-v7a:1, arm64-v8a:2, x86_64:3` |
| VIBRATE permission | `AndroidManifest.xml` | 5 | `android.permission.VIBRATE` |
| READ_USER_DICTIONARY | `AndroidManifest.xml` | 17 | `android.permission.READ_USER_DICTIONARY` |
| RECORD_AUDIO (voice input, runtime permission, off by default) | `AndroidManifest.xml` | 14 | `android.permission.RECORD_AUDIO` |
| No INTERNET permission | `AndroidManifest.xml` | 7 | Comment confirms no internet |
| No storage permission | `AndroidManifest.xml` | 31 | SAF/scoped storage only |
| Application ID | `build.gradle` | 233 | `tribixbite.cleverkeys` |

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| Manifest | `AndroidManifest.xml` | App metadata and permissions |
| Build Config | `build.gradle` | Version codes, signing, ABI splits |
| F-Droid Metadata | `fastlane/metadata/android/` | Store listing content |
| Release Workflow | `.github/workflows/release.yml` | Automated per-ABI APK builds |
| Release Notes | `RELEASE_NOTES.md` | Single source of truth for changelogs |

## Requirements

| Requirement | Value | Source |
|-------------|-------|--------|
| **Min SDK** | 24 (Android 7.0 Nougat) | `build.gradle:237` |
| **Target SDK** | 34 (Android 14) | `build.gradle:238` |
| **APK Size** | 25.7 MB (arm64-v8a, 25,723,500 bytes) | Release dry run, `docs/audit/2026-12-27-v2.0-pre-tag-audit.md` |
| **Architectures** | arm64-v8a, armeabi-v7a, x86_64 (split APKs) | `build.gradle:184` |

## Version Scheme

| Field | Format | Example | Source |
|-------|--------|---------|--------|
| **versionName** | `MAJOR.MINOR.PATCH` | `2.0.0` | `build.gradle:173` |
| **versionCode** | `MAJOR*10000 + MINOR*100 + PATCH` | `20000` | `build.gradle:164` |
| **ABI versionCode** | `base*10 + abiCode` | `200002` (arm64) | `build.gradle:156,184` |

## Distribution Channels

| Channel | Method | Auto-Update |
|---------|--------|-------------|
| GitHub Releases | Manual APK download | No |
| Obtainium | GitHub release polling | Yes |
| F-Droid | Builds from source | Yes |

## Related Specifications

- [Setup Specification](setup-spec.md)
