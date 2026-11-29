# Dolirest for Android

A native Jetpack Compose port of the Flutter Dolirest app, a client for **Dolibarr ERP/CRM**.
It keeps the original look, logo and behaviour.

## Features

- HTTPS workspace connection (plain HTTP only for `localhost`/`10.0.2.2` in debug builds), API key and PIN
  stored encrypted with the Android Keystore; PIN and optional fingerprint/face unlock; 60 s background auto-lock.
- Offline-first cache with full and per-screen pull-to-refresh sync. Global sync fetches only payments newer
  than the highest cached payment ID, falling back to a full payment refresh if the server rejects the filter.
  Clients, invoices and quotations are refreshed as full snapshots.
- Dashboard, customers/suppliers (create, edit, delete, customer statements), invoices (create, validate, PDF,
  payments, set to paid), payments by month (record a payment by selecting an open invoice with an outstanding
  balance), quotations (create, validate, PDF), and reports (when the module is enabled).
- Settings menu: dark theme, uppercase text fields, biometric unlock, About, and log out (clears all local data).
- A 401/403 response from Dolibarr clears saved credentials and data and returns to the connect screen.
- Every HTTP call is logged under the `DolirestHttp` Logcat tag (the API key is never logged).

## Build

Open this directory in Android Studio, or run `./gradlew :app:assembleDebug` with a suitable JDK and Android SDK.
Run unit tests with `./gradlew :app:testDebugUnitTest`. To build and test together:
`./gradlew --no-configuration-cache :app:testDebugUnitTest :app:assembleDebug`.
