# RouteBook

An offline-first courier app. The courier opens the app to today's stops and marks each one
**Delivered** or **Failed**. Everything works with no network; changes sync on their own when the
connection returns.

---

## Build and run

- Open the project in **Android Studio** (Koala / Ladybug or newer), let Gradle sync.
- Run the `app` configuration on a device or emulator (**minSdk 26**, targetSdk 36).
- A debug APK is at `app/build/outputs/apk/debug/app-debug.apk` after `./gradlew assembleDebug`.

No backend to run — the "server" is faked inside the app (see below).

### Try the offline behaviour
1. Launch online once so the 12 stops load.
2. Turn on **airplane mode**. The offline banner appears; the list still shows instantly.
3. Mark two or three stops. Each shows a *not-synced* cloud icon. Force-stop the app and reopen —
   the changes and markers are still there.
4. Turn airplane mode off. Within a couple of minutes the pending changes reach the server and the
   markers clear, **without opening the app** (WorkManager).

---

## Architecture

```
Compose UI  ──observes──►  ViewModel (StateFlow)  ──►  StopRepository  ──►  Room (SOURCE OF TRUTH)
                                                               │
                                                               ├─► RouteApi (FakeRouteApi: json file)
                                                               └─► WorkManager (SyncWorker) pushes pending
```

**Single source of truth.** Screens read only from Room. The network never writes to the UI
directly — results are written to the DB first and the UI updates from there. This is why the app
renders instantly and fully offline.

**Writes are optimistic.** `markDelivered` / `markFailed` update the Room row immediately with a
`PENDING` flag and enqueue a sync. The courier never waits on the network; there is no spinner.

## Sync design (the important part)

**What is stored.** Each stop row carries the server data plus local sync bookkeeping:
`syncState` (SYNCED / PENDING), `pendingRequestId` (idempotency key), `clientUpdatedAt`,
`syncAttempts`, and `localRevision` (bumped on every edit).

**When the worker runs.** Every local change enqueues a `OneTimeWorkRequest` (`SyncWorker`) under one
unique name with a `CONNECTED` network constraint and exponential backoff, using
`ExistingWorkPolicy.APPEND_OR_REPLACE`. A request made while a worker is already running is
*chained behind it* instead of dropped (`KEEP` would drop it, and a change made after the running
worker read its list could then sit unsynced). Offline, the chain just waits on its constraint and
flushes when the network returns. The worker drains **all** pending rows, loops until none are left,
and only reports success when the DB really has nothing pending. The fake server fails ~1 in 5
calls; any failed push returns `Result.retry()` (never `failure`, which is terminal in a chain). On
app start `resumePendingSync()` re-queues a sync if anything is still pending.

**Concurrency rules (each is one atomic SQL statement, so there is no read-modify-write window).**
Whole-row `update/upsert` was removed from the DAO on purpose; replacing a row from a stale copy is
how local changes get lost. Instead:

- *Merge rule (criterion 7)* — `applyServerSnapshotIfSynced` has `WHERE syncState = 'SYNCED'`. A
  refresh can never overwrite a PENDING row, even if the courier marks the stop between "check" and
  "write" (there is no gap). Unknown stops are added with `insertIfAbsent`.
- *Edits during a push* — every row has a `localRevision`, bumped on each edit. A push remembers
  the revision it sent and `acknowledgePush` only marks the row SYNCED `WHERE localRevision = :sent`.
  If the courier changed the stop mid-push the ack matches nothing, the newer edit stays PENDING, and
  the worker's loop pushes it next. Failure counting uses the same revision check.
- *Idempotency keys* — every **edit** gets a fresh `requestId`; every **retry** of the same edit
  reuses it. Reusing one id across edits would let the server answer "already applied" and silently
  drop the newer edit while we mark it synced (this can happen when a push reached the server but
  its response was lost).
- *Read-only after sync* — `recordLocalChange` is guarded by `status = 'PENDING' OR syncState =
  'PENDING'`, so the "synced stops are read-only" rule holds in the data layer, not just the UI.
- *Failures are contained* — one bad row (malformed response, unknown stop…) increments its own
  attempt counter and is skipped; it never crashes the worker or blocks other rows. Cancellation is
  always re-thrown so WorkManager can stop the worker.

**Database migration.** `localRevision` arrived in schema v2 with a real `Migration(1, 2)`; pending
offline changes are never wiped by an upgrade (covered by a test).

**Sync status is self-updating.** The offline banner, the per-row not-synced marker and the
"Last synced" time are all driven by flows (connectivity callback, Room, a stored timestamp), so they
update on their own with no manual refresh.

**Rotation / process death.** Half-typed input (recipient name, failure note, chosen reason) lives in
`SavedStateHandle`, so it survives rotation and the system killing the app. Offline changes are in
Room, so they survive a force-stop.

## The fake backend

`FakeRouteApi` implements the two-method `RouteApi` and behaves like a slow, unreliable network:
600–1500 ms delay per call, ~20% `IOException`, throws `IOException` when the device is offline
(so airplane mode affects it like a real API), and persists its state to its **own** `fake_server.json`
in `filesDir` — never the Room DB. It seeds 12 stops with Indian names/addresses on first run and
treats `requestId` as an idempotency key.

## Library choices (where the brief left it open)

- **kotlinx.serialization** for the fake server's JSON persistence — modern, no reflection, no extra
  codegen step beyond the compiler plugin.
- **Manual DI (`AppContainer`)** instead of Hilt. The brief doesn't ask for a DI framework and this is
  a single module, so a hand-rolled container keeps the dependency graph obvious and easy to explain,
  with nothing hidden behind annotation processing. `SyncScheduler` is an interface so the repository
  is unit-testable without a real WorkManager.
- **No Retrofit/OkHttp** — the "network" is an in-process fake, so a real HTTP client would add nothing.
  The app still talks to it only through the `RouteApi` interface, exactly as it would a real one.

## Tests

`./gradlew testDebugUnitTest` — 40 tests, all JVM (no device needed).

- `StopRepositoryTest`, `StopsListViewModelTest` — the original merge-rule, optimistic-write,
  retry and list-state tests.
- `StopRepositorySyncTest` — regression tests that reproduce each race: an edit mid-push, an edit
  after a lost response, a mark landing while a pass runs, a refresh racing a mark, a poisoned row,
  cancellation.
- `StopDaoTest` — runs the **real SQL** on a real in-memory Room/SQLite DB (Robolectric), so the
  guarded `WHERE` clauses are verified, not just mirrored by the in-memory fake DAO.
- `RouteBookMigrationTest` — builds a genuine v1 database with a pending change and opens it with v2.
- `WorkManagerSyncSchedulerTest` — real WorkManager: requests are chained, not dropped, and carry
  the network constraint.
- `SyncWorkerTest` — the real worker returns success / retry and never fails terminally.

I checked the tests bite by temporarily re-introducing each bug (no revision check, key reuse, no
merge guard, `KEEP` policy, single-pass sync, narrow exception handling): each made tests fail.
Not covered: a Compose UI test (see below) and real-device WorkManager timing.

## Optional extra included

**Retry feedback** — a row whose push has failed 3+ times shows "Sync failed, retrying…".

## Scope / what I'd do with another day

- **Conflicts (HTTP 409):** I left this out. I'd have the fake return 409 when a stop is already closed
  server-side, add a `CONFLICT` sync state, surface those rows, and let the courier accept the server's
  version — a natural extension of the same merge logic.
- The failure note currently reuses the stop's `note` field; with more time I'd store the delivery note
  and the failure note separately.
- An instrumented Compose test for the Mark-delivered flow (the core is covered by unit tests).

## Time spent

Roughly one focused working day (~8 hours).


## Refresh vs. unsynced local changes

One SQL statement decides it (`StopDao.applyServerSnapshotIfSynced`): it writes only
`WHERE syncState = 'SYNCED' AND localRevision = <revision seen before the fetch>`. The first condition
protects unsynced edits; the second discards a snapshot that is older than the row (an edit that was made
and pushed while a slow fetch was in flight). Tests: `StopRepositorySyncTest`, `StopDaoTest`.

## First load and connectivity

- The list screen tries a fetch immediately. If it fails, `StopRepository.load()` hands the job to
  `RefreshWorker` (WorkManager: network-constrained, exponential backoff, unique work with KEEP), so the
  first load completes even if the courier closes the app. The UI only observes Room, so the list appears
  on its own when the worker succeeds. `resumePendingSync()` re-queues it on app start if nothing is stored.
- New stops are saved as one batch (`insertAllIfAbsent`) so the list appears whole instead of row by row.
- "Online" is read from `ConnectivityManager` (internet + validated capability). The UI banner uses a
  network callback flow; background jobs rely on WorkManager's `CONNECTED` constraint.
