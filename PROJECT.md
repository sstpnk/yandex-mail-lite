# Я.Почта

An independent, lightweight Android client for Yandex Mail.

## Requirements

- Display name: `Я.Почта`. Release APK, locally and on GitHub: `ya.mail-<version>.apk`.
- Application ID / package: `tech.stpnk.yamail`.
- Read and manage Yandex Mail and compose and send messages.
- Notify the user when new mail arrives, including while the app is in the background.
- Keep application size, memory use, network traffic, and battery use low.
- Exclude advertising and telemetry.
- Follow the mobile web mail reference for the inbox, drawer, and composer.
- Keep mail and account management; omit the other-services bottom navigation,
  Other services, Jobs, original-app promotion, and the full-version link.
- Server rules and snoozing incoming mail are explicitly out of scope at the user's request.
- Translate message subject and body on demand through Yandex, with language selection
  and instant return to the original. Never attach mail cookies to translation requests.
- Keep `versionName` and `versionCode` unchanged until the user explicitly
  requests a version change.

## Implementation plan

See [PLAN.md](PLAN.md) for the agreed scope, implementation stages, dependencies,
and acceptance criteria. The plan includes early validation of authentication
and background delivery before the main UI implementation.

## Current state

The repository is connected to `https://github.com/sstpnk/yandex-mail-lite.git`.
Android implementation started on 25 December 2026. Native Kotlin screens use
an authenticated browser mail session. A dedicated WebView handles normal Yandex
sign-in and account selection; mail requests then run through the native transport.
No code transfer, OAuth registration, or application password is required.
The user confirmed real-device sign-in and native mail listing. New interaction
flows, outgoing delivery and background notifications still need device validation.

See [docs/IMPLEMENTATION_STATUS.md](docs/IMPLEMENTATION_STATUS.md) for implemented
features, verification, and remaining work; [docs/AUTH_SETUP.md](docs/AUTH_SETUP.md)
describes sign-in, session storage, and the private local build profile.

The UI references are stored locally in `.local/design-reference/`, excluded
from Git together with the protocol research.

## Local research

The supplied HAR, its complete request and method catalog, response schemas,
chronology, and observed call sequences are stored in `.local/har/`.
Start with `.local/har/REPORT.md` and `.local/har/SEQUENCES.md`.
This directory and HAR files are excluded from Git. Do not copy captured mail,
session credentials, or protocol research into tracked files, commits, issues,
or releases. The original capture must not be used to replay live mutations.

The capture records one browser session. It does not establish a complete API
contract or verify Android authentication, background delivery, or new-mail
notifications. Choose and validate the client integration and notification
transport before implementing them.
