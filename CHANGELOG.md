# Changelog

## v3.2.3

- **Set default properties on every launch.** Default event, user, and consent properties now last until the app process ends and are no longer written to storage, the same as on our other mobile SDKs. Attribution from a deep link applies to the launch that opened it.
- `$ae_crashed_reason` is now only the exception's type, such as `java.lang.IllegalStateException`, without its message.
- Uploads work again when gzip is turned on.
- Automatic uploads now wait as long as the server asks after an error.
- The visitor ID created by `optOutTracking()` is now marked as manually set, the same as after `reset()`.
- Logs no longer contain event names, event data, exception messages, or URLs.
- Initializing the SDK no longer leaves idle threads behind.

## v3.2.2

- The SDK no longer adds any libraries to your app: the unused `androidx.core` and `androidx.annotation` dependencies are gone. If your app uses either without declaring it, add it to your own dependencies.

## v3.2.1

- When the SDK is initialized after an activity is already showing, events are now flushed the first time the app goes to the background.

## v3.2.0

- Apps can use the SDK with `compileSdk` 36 and Android Gradle plugin 8.9.1 or later again; 3.1.2 and 3.1.3 required `compileSdk` 37 and AGP 9.1.
- With `optedOutByDefault(true)`, the default is no longer stored as an opt-out. It applies on each launch until the app opts in or out, and the configured `visitorId` and default properties are kept.
- `$distinct_id` passed in event properties is sent as an ordinary property; identity comes from `setVisitorId` and `identify`.
- Deep links with empty tracking parameters no longer clear the visitor ID or record empty attribution.

## v3.1.3

- Treat HTTP redirects from the ingest endpoint as retryable instead of as a successful upload, so batches are no longer dropped.
- Keep uploading to a custom `serverURL` when the default host is blocked on the device's network.

## v3.1.2

- Ignore invalid screen labels without throwing and log a warning.

## v3.1.1

- Fix visitor identity handling after reset while preserving queued events' original identities.

## v3.1.0

- Opt into canonical `$mobile_*` lifecycle events with `trackAutomaticEvents(true)`; call `trackScreen(name)` for explicit screen views, including custom navigation.
- **Crash capture migration:** pass `trackAutomaticCrashes(true)` to continue receiving legacy `$ae_crashed`; enabling lifecycle events alone no longer enables exception capture.
- Existing installs migrate without a new first-open; queued events survive identity reset, expired sessions end at last activity, and clock recovery keeps the queue moving.
- Tracking and lifecycle persistence run on a background worker; storage failures log and drop the affected operation.
- Successful proxy responses acknowledge batches; permanent ingest failures report sanitized rejection codes, and malformed indexed acknowledgments have a bounded retry count.
- `$mobile_*` event names are reserved for SDK telemetry and ignored by manual `track()` calls.
- For Mobile Analytics, migrate counts from legacy `$ae_*` and `$app_open` to canonical `$mobile_*` events; legacy lifecycle events continue during migration.

## v3.0.0

- **Breaking:** raise the minimum Android version from API 21 to API 23.
- **Build requirement:** consuming apps need `compileSdk` 36 or later.
- Compile and target Android API 36.
- Upgrade AGP, Gradle, Kotlin, Compose, and AndroidX dependencies.
- Add demo lint, JVM tests, emulator UI tests, and recorded payload checks in CI.

## v2.0.0

Breaking changes — see README → Migration from 1.x for upgrade instructions.

- Removed People/Group analytics API
- Removed super-properties API
- Removed timed-events API
- Removed multi-instance (named `getInstance`) support
- Updated ingest endpoint
- Renamed AndroidManifest meta-data keys (`MPConfig` → `Config`)

## v1.0 (original)

Initial release.
