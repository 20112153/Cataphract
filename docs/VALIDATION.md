# Validation and known limitations

Suite v0.1: original phone 135, watch 133, gymface 14, intelligence 5, optional legacy fieldface 100. Android version names and codes remain unchanged. The suite release tag is v0.1.

- Compact export: 11 real-snapshot tests, 12 archive regression checks, 13 historical import checks passed. Reconstructed JSON byte-identical to legacy. Fresh live unified ZIP verified on Xiaomi Watch 2 Pro and Redmi Note 15 Pro 5G.
- Phone 135: 14 presentation checks, 12 archive checks, 13 history checks passed. Assembly/lint zero errors (warnings remain), in-place installation, startup, actual screen hierarchy and earlier ZIP checksum verified. Full physical UI navigation and share still require manual confirmation; Android denied input injection.
- Actual source histories and date filtering checked; personal test datasets deliberately omitted.
- Doze may defer fresh watch jobs. Vendor live records may be absent despite permissions; official exports require confirmation. Optional Google Health upstream publication not verified reliably.
- All retained original APKs checked with apksigner and SHA-256. Debug-signed early-access builds, not production-signed. No private signing keys, account secrets, personal exports, backups or device logs are published.
- Recovery/fatigue/cardio are proxies, no universal battery or animation performance guarantee.
- Historical tags are archival documentation commits made at publication time, not invented chronological source commits. Missing original binaries cannot be reconstructed as originals. Current source is the latest suite.
- Publication source whitelist independently assembled all five modules and ran tracker, phone and intelligence lint using Gradle 8.9 offline. The included CI workflow is configured but has not yet run on GitHub.
