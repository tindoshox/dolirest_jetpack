# Changelog

All notable changes to Dolirest are documented here.

## [2.02] - 2026-12-09

### Added

- Customer/supplier toggles for invoices and quotations, shown when suppliers exist.
- Supplier invoice synchronization and supplier-invoice detail support.
- Persistent list filters, search state, and scroll positions across navigation and recreation.
- Quotation status filtering.

### Fixed

- Supplier client details now load associated invoices and quotations.
- Improved invoice and quotation association matching for third-party identifiers.

## [2.01] - 2026-12-07

### Added

- Automatic GitHub Release checks and APK update download/install support.
- Manual update checks and settings to control automatic checks and downloads.
- Searchable reports and improved client and invoice list filtering.
- Offline payment queueing with retry handling.

### Changed

- Improved offline-first synchronization, including resumable paginated downloads and
  reconciliation of deleted or inactive records.
- Improved invoice, invoice-line, payment, and quotation caching and refresh behavior.
- Added safer payment and invoice-date handling, duplicate checks, and clearer failure reporting.
- Added support for Android 10 and newer.

## [2.0] - 2026-12-01

### Added

- Dolirest Android client built with Jetpack Compose.
- Dolibarr workspace connection using an API key and encrypted local credentials.
- Offline-first dashboard, customers/suppliers, invoices, payments, quotations, and reports.
- Biometric unlock, dark theme, pull-to-refresh, and local cache management.

[2.01]: https://github.com/tindoshox/dolirest_jetpack/releases/tag/v2.01
[2.02]: https://github.com/tindoshox/dolirest_jetpack/releases/tag/v2.02
[2.0]: https://github.com/tindoshox/dolirest_jetpack/releases/tag/v2.0
