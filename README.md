# Dolirest for Android 2.01

Dolirest 2.01 is a major native Jetpack Compose rewrite of the Flutter app and a client for **Dolibarr ERP/CRM**.
It keeps the original look, logo and behaviour while using native Android screens and offline-first data handling.

## Features

- HTTPS workspace connection (plain HTTP only for `localhost`/`10.0.2.2` in debug builds), API key and PIN
  stored encrypted with the Android Keystore; PIN and optional fingerprint/face unlock; 60 s background auto-lock.
- Offline-first cache with an initial full sync and per-screen pull-to-refresh. Later automatic syncs fetch
  changed clients and invoices, plus payments from the current and previous calendar months. Date filters
  overlap the previous sync by 26 hours to allow for server time zones and changes made during a sync; records
  are merged by ID. Initial and manual sync retain full client and invoice snapshots but fetch only the current
  and previous calendar months of payments; older cached payments are retained. Other datasets refresh on manual sync.
  Deletions and clients made inactive are reconciled on manual sync. Country and state dictionaries and
  third parties include only active entries; products include only items available for sale. A rejected
  active filter fails the sync rather than fetching inactive entries. Lists are downloaded in pages of 1,000
  and saved independently when complete, so an interrupted sync retains completed lists and leaves incomplete
  lists unchanged. Initial sync retries resume completed datasets and already downloaded open-invoice lines;
  an incomplete dataset is downloaded again. Initial sync closes each connection and waits 250 ms between
  requests to reduce server load. Sync continues while the app is locked, but may be interrupted if Android stops the process.
  An automatic sync runs when unlocking without a completed sync, or when the last sync is over 15 minutes old.
- Dashboard, customers/suppliers (create, edit, delete, customer statements), invoices (create, validate, PDF,
  payments, confirmed returns through a credit-note workflow, set to paid), payments by month (record a payment
  by selecting an open invoice with an outstanding balance), quotations (create, validate, PDF), and reports
  (when the module is enabled).
- Client, invoice and payment creation warn about possible duplicates; existing records are previewed and require
  confirmation before proceeding.
- Invoice details load from cache immediately and refresh the invoice in the background. Invoice lines returned
  by list requests are cached during sync; missing open-invoice lines are fetched separately. Automatic sync
  refreshes changed lines and fills missing open-invoice line caches. Its payments are refreshed
  whenever invoice details are loaded or refreshed, including payments from older months.
- Selecting an uncached payment month loads that month on demand; pull-to-refresh updates the selected month.
  If loading fails, saved payments remain visible with a warning instead of presenting a partial total as complete.
- Open invoices can be filtered by an exact due date. When recording a payment, the editable invoice due
  date defaults to the same day in the following month, or that month's last day if necessary. After the
  payment is recorded, the app updates the invoice due date; it reports an update failure separately so
  the payment is not submitted again. Invoice and payment dates cannot be in the future; due dates can be.
- Settings, accessible at the bottom of the navigation drawer or rail: dark theme, uppercase text fields,
  optional first invoice-line description for open invoices in the invoice list (up to eight characters),
  optional invoice return credit button (off by default), biometric unlock, About, and log out (clears all
  local data). Missing open-invoice lines are loaded as list items appear when online.
- A 401/403 response from Dolibarr clears saved credentials and data and returns to the connect screen.
- Every HTTP call is logged under the `DolirestHttp` Logcat tag (the API key is never logged).
- On startup, the app checks the latest public GitHub Release and offers to download and install its
  `.apk` asset. Release APKs must use the same signing key as the installed app; Android may require
  enabling installation from this source in system settings.
- Settings allow users to check for updates manually, disable automatic checks, and disable automatic
  downloads. Update and downloaded-update notifications include actions to download or install.

## Source layout

Kotlin files under `app/src/main/java/za/co/smbi/dolirest` are grouped by feature: `clients`,
`dashboard`, `invoices`, `payments`, `quotations`, `reports`, and `settings`. The `workspace`
directory contains shared connection, cache and sync code; `MainActivity.kt` and `DolirestApp.kt`
remain at the root as the application shell. Tests follow the same feature directories.
The directories share the existing `za.co.smbi.dolirest` Kotlin package; this is a file organization,
not a Clean Architecture dependency boundary.

## Build

Open this directory in Android Studio, or run `./gradlew :app:assembleDebug` with a suitable JDK and Android SDK.
Run unit tests with `./gradlew :app:testDebugUnitTest`. To build and test together:
`./gradlew --no-configuration-cache :app:testDebugUnitTest :app:assembleDebug`.

## Releases

Create a GitHub Release with a version tag such as `v2.1`, attach the signed release APK, and publish it.
The app compares the tag with its installed version and uses the first `.apk` release asset for updates.
