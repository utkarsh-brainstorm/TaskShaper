# TaskShaper — Unified Android & GNOME Productivity Suite with Decentralized P2P SQLite Sync

> **Unifies *TaskMan* (Calendar Tasks & Timed Reminders) and *HabitShaper* (Sanity-Weighted Productivity & Streak Tracking) into a single cross-platform system — a native Kotlin/Compose Android app and a unified GNOME Shell Extension (45–49) synchronized directly over Wi-Fi without any central server.**

[![Android](https://img.shields.io/badge/Android-API%2026--34%20(Kotlin%20%2B%20Compose)-4ADE80.svg)](app/)
[![GNOME Shell](https://img.shields.io/badge/GNOME%20Shell-45%20%E2%80%93%2049%20(ESM%20%2B%20Python%20SQLite)-3B82F6.svg)](gnome-extension/)
[![Sync](https://img.shields.io/badge/Sync-Zero--Server%20P2P%20ChaCha20--Poly1305-FBBF24.svg)](#decentralized-two-peer-sqlite-synchronization-architecture)
[![Schema](https://img.shields.io/badge/SQLite%20Schema-v3%20(CDC%20Triggers%20%2B%20HLC)-A1A1AA.svg)](#replication-metadata--internal-table-design)

---

## 📌 Notice: Replaces Legacy `TaskMan` & `HabitShaper` Extensions

The two standalone GNOME Shell extensions — **[TaskMan](https://github.com/utkarsh-brainstorm/TaskMan)** and **[HabitShaper](https://github.com/utkarsh-brainstorm/HabitShaper)** — have been redesigned, unified, and upgraded into **[`gnome-extension/`](gnome-extension/)** inside this repository (`taskshaper@utkarsh-brainstorm.github.io`):

- **One panel extension** instead of two (`7-day habit boxes` + `task badge` + `sync indicator dot`).
- **100% SQLite schema compatibility** (`schemaVersion = 3`) with the TaskShaper Android app, including Task Categories (`Work`, `Study`, `Personal`, `Health`, `General`), Bad/Neutral/Good habit ordering, delete confirmations, protected habit/streak deletion in Preferences, and direct **Wi-Fi P2P encrypted sync**.
- **Automatic zero-loss migration**: on first launch, legacy `~/.local/share/taskman-utkarsh-brainstorm.github.io/data.json` and `~/.local/share/ProductivityTracker/{data.json,streaks.json}` are automatically imported into `taskshaper.db`.

---

## 📦 Quick Start

### 1. Android App
- Download/install the release APK (`TaskShaper.apk` — built into `/sdcard/Download/TaskShaper.apk` or GitHub Releases).
- Grant Notification permission and unrestricted background execution when prompted for timely reminders & intelligent nudges.

### 2. Unified GNOME Shell Extension (GNOME 45 – 49)
```bash
git clone https://github.com/utkarsh-brainstorm/TaskShaper.git
cd TaskShaper/gnome-extension
./install.sh
```
Then restart GNOME Shell (`Alt+F2` → `r` → `Enter` on X11, or log out/in on Wayland). See [`gnome-extension/README.md`](gnome-extension/README.md) for full desktop details and preferences.

### 3. Pairing Your Phone & Laptop (One-Time Setup)
1. Connect both your Android phone and Linux PC to the **same Wi-Fi network** (no internet or cloud server required — local hotspot or router LAN works offline).
2. Each peer reactively opens its Wi-Fi listener on connection (`UDP 47821` discovery + `TCP 47822` sync).
3. When a new peer is discovered, TaskShaper notifies you and asks: **"Connect & Pair?"** (instead of auto-syncing with unknown devices).
4. Both screens run a **2048-bit Diffie-Hellman** exchange and display an identical **6-digit SAS verification code** (e.g. `482 915`). Approve on both devices.
5. Once paired, **all future syncs happen automatically** whenever Wi-Fi connects or data changes — while any other/unpaired device on the network is strictly rejected (`UNAUTHORIZED_PEER`).
*(For campus/hostel Wi-Fi with AP client isolation blocking UDP broadcast, use **Pair by IP** with your peer's local IP & port `47822`.)*

---

## 🏗️ Decentralized Two-Peer SQLite Synchronization Architecture

This system solves decentralized bidirectional synchronization between **two autonomous SQLite instances** (Android Room DB & GNOME Python `sqlite3` DB) that operate offline independently and converge deterministically upon occasional Wi-Fi contact, under the **exclusive-use assumption** (only one device actively operated at a time, with full defensive conflict handling).

### 1. Architectural Evaluation & Trade-Offs

| Approach | Pros | Cons | Verdict |
| :--- | :--- | :--- | :--- |
| **Raw `.db` File Shipping / rsync** | Trivial transport | Overwrites concurrent/offline edits on either side; cannot merge deletions vs additions safely. | **Rejected** |
| **Updated-At Timestamp Diff Only** | Simple queries | Cannot detect `DELETE` after row vanishes; vulnerable to physical clock skew between Android & Linux. | **Rejected** |
| **Full Operation-Based CRDTs (RGA/LWW-Map)** | Handles arbitrary multi-writer concurrency | High storage/complexity overhead unnecessary when exclusive use dominates. | **Overkill** |
| **Trigger CDC + Tombstones + Causal HLC (Chosen)** | **Zero app-logic misses (captures raw SQL too), survives crashes atomically, tiny incremental deltas, handles deletes without resurrection, deterministic LWW convergence.** | Requires maintaining triggers & compaction up to `MIN(lastAckedOutSeq)`. | **Selected (Production-Ready)** |

---

### 2. Database-Level Change Data Capture (CDC) Strategy

Both Android (`AppDatabase.kt` / `SyncSchemaTriggers.kt`) and GNOME (`sqlite_sync_engine.py`) enforce **identical schemas (version 3)** across all 5 domain tables (`tasks`, `reminders`, `productivity_entries`, `streaks`, `streak_history`) and install **15 SQLite triggers** (`AFTER INSERT`, `AFTER UPDATE`, `AFTER DELETE` × 5 tables):

- Every domain table carries a globally unique UUID **`syncId`** (`UNIQUE INDEX`) and `updatedAt` timestamp so local auto-increment primary keys (`tasks.id`, `productivity_entries.id`, `streak_history.id`) never collide across peers.
- Every trigger executes inside the **same SQLite transaction** as the user mutation, guaranteeing **zero lost changes** even if the process crashes immediately afterward.
- **Echo-Loop Suppression (`sync_control`)**: Each trigger is guarded by:
  ```sql
  WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
  ```
  When applying remote changes from a peer, the sync engine sets `isApplyingRemote = 1` inside an atomic `BEGIN IMMEDIATE ... COMMIT` transaction and resets it to `0` before committing, preventing remote deltas from being re-logged as local outbound changes.

---

### 3. Replication Metadata & Internal Table Design

| Table | Purpose | Key Columns |
| :--- | :--- | :--- |
| `sync_control` | Suppresses CDC triggers while applying remote changes | `id (1)`, `isApplyingRemote` |
| `sync_local_clock` | Persistent node identity + causal Hybrid Logical Clock (HLC) | `id (1)`, `nodeId`, `deviceName`, `lastMs`, `counter`, `schemaVersion (3)` |
| `sync_peers` | Trusted paired peer credentials & watermarks | `peerId`, `peerName`, `platform`, `sharedSecretHex`, `lastHost`, `lastPort`, `lastAckedOutSeq`, `lastInSeqSeen`, `lastDigest`, `autoSyncEnabled` |
| `change_log` | Append-only local mutation stream | `seq (AUTOINCREMENT)`, `tableName`, `rowSyncId`, `opType`, `hlcTs`, `changedAtMs` |
| `tombstones` | Persistent deletion markers preventing resurrection | `(tableName, rowSyncId)`, `deletedHlc`, `deletedAtMs` |
| `row_metadata` | Winning HLC & origin node per live row | `(tableName, rowSyncId)`, `hlcTs`, `originNode` |
| `applied_changes` | Strict idempotency log of committed remote events | `changeId ("<nodeId>:<seq>")`, `sourceNodeId`, `sourceSeq`, `appliedAtMs` |

---

### 4. Tracking Inserts, Updates, and Deletes

1. **`INSERT`**: Advances `sync_local_clock` HLC, clears any prior tombstone for `(tableName, rowSyncId)`, updates `row_metadata`, and appends `'INSERT'` to `change_log`.
2. **`UPDATE`**: Advances `sync_local_clock` HLC, updates `row_metadata` (capturing even raw SQL `@Query` updates like `dismissReminder`), and appends `'UPDATE'` to `change_log`.
3. **`DELETE`**: Advances `sync_local_clock` HLC, removes `row_metadata`, inserts a persistent record into `tombstones` with `deletedHlc`, and appends `'DELETE'` to `change_log`.
4. **Delta Extraction (`buildOutboundBatch`)**: Queries `change_log WHERE seq > sinceSeq`, collapses multiple intermediate mutations on the same `(tableName, rowSyncId)` down to the latest state snapshot (or tombstone), orders tables respecting logical dependencies (`streaks` before `streak_history`), and computes a structural SHA-256 checksum (`batchSha256`).

---

### 5. Peer Identification, Security & Wi-Fi Lifecycle

- **Wi-Fi Reactive Triggering (No Continuous Background Polling)**:
  - **Android**: Registers `ConnectivityManager.NetworkCallback` filtered strictly to `NetworkCapabilities.TRANSPORT_WIFI`. Opens TCP/UDP listeners only while Wi-Fi is active and tears down all sockets immediately in `onLost()`.
  - **GNOME**: `taskshaper_sync_daemon.py` monitors active LAN interfaces and emits/listens only while connected.
- **Initial Pairing Authentication (`PAIR_INIT` → `PAIR_CHALLENGE` → `PAIR_CONFIRM_I` → `PAIR_ACCEPT_R`)**:
  - Uses **RFC 3526 Group 14 (2048-bit MODP) Diffie-Hellman**.
  - Derives a **6-digit SAS code** via HKDF-SHA256 for human confirmation on both devices, binding possession via reciprocal HMAC-SHA256 tags before persisting `sharedSecret = HKDF-SHA256(dhSecret, "TASKSHAPER_PAIR_SALT_V1", ...)`.
- **Subsequent Authenticated Sessions (`SYNC_HELLO` → `SYNC_CHALLENGE` → `SYNC_AUTH`)**:
  - Unknown `nodeId`s or revoked peers (`autoSyncEnabled = 0`) are immediately rejected with `UNAUTHORIZED_PEER`.
  - Incompatible schemas (`schemaVersion != 3`) are rejected with `SCHEMA_MISMATCH`.
  - Paired peers verify mutual **HMAC-SHA256** over ephemeral DH public keys + 32-byte fresh nonces (`nonceA`, `nonceB`), establish forward-secret `sessionKey`, and encrypt **all** subsequent frames with **RFC 8439 ChaCha20-Poly1305 AEAD** using unique directional frame nonces (`I2R_` / `R2I_` + monotonic 64-bit counter).

---

### 6. Change Exchange, Conflict Resolution & Crash Consistency

```
Peer A (Initiator)                              Peer B (Responder)
   │──── SYNC_HELLO (nodeA, schema=3, ephA) ──────▶│ Reject if unpaired or schema != 3
   │◀─── SYNC_CHALLENGE (nonceB, ephB, authB) ─────│ Verify HMAC-SHA256
   │──── SYNC_AUTH (authA) ────────────────────────▶│ Derive ChaCha20-Poly1305 sessionKey
   │                                                │
   │◀═══ [Encrypted] SYNC_STATUS (watermarks) ═════▶│ sinceSeq = min(lastAckedOut, remoteLastIn)
   │════ [Encrypted] SYNC_BATCH (A → B) ───────────▶│ BEGIN IMMEDIATE; isApplyingRemote=1; COMMIT
   │◀═══ [Encrypted] SYNC_ACK (toSeq, digestB) ─────│ ACK sent ONLY after SQLite COMMIT!
   │                                                │
   │◀═══ [Encrypted] SYNC_BATCH (B → A) ════════════│ BEGIN IMMEDIATE; isApplyingRemote=1; COMMIT
   │════ [Encrypted] SYNC_ACK (toSeq, digestA) ────▶│ Compacts change_log <= MIN(lastAckedOutSeq)
   │                                                │
   │════ [Encrypted] SYNC_VERIFY (digestA) ────────▶│ If digestA != digestB -> full reconcile
   │◀═══ [Encrypted] SYNC_VERIFY_RESP (converged) ──│ Identical canonical SHA-256 verified!
```

- **Conflict Resolution & Tombstones**:
  - HLC strings are zero-padded `%013d:%06d:<nodeId>` so plain lexicographical comparison establishes a **strict total causal order** immune to small wall-clock skew.
  - Because `advanceLocalClockPast(remoteHlc)` advances the receiving peer's HLC beyond all synced remote events, sequential edits under exclusive use strictly dominate prior versions.
  - If concurrent offline edits happen, both peers apply identical deterministic LWW comparison (`incomingHlc >= effectiveLocalHlc`). A tombstone's `deletedHlc` blocks stale updates from resurrecting deleted items.
- **Crash Consistency & Idempotency**:
  - Inbound batches commit inside a single atomic SQLite transaction alongside `applied_changes` and `lastInSeqSeen`. A mid-sync crash triggers automatic SQLite rollback. Re-delivering the same batch skips already-committed `changeId`s in `applied_changes` cleanly.
- **Data Integrity & Convergence Verification**:
  - Every frame is authenticated by Poly1305 AEAD, every batch verified by `batchSha256`, and final convergence verified by exchanging **`computeCanonicalStateDigest()`** (SHA-256 over all logical records sorted by `syncId`, excluding machine-local auto-increment PKs). If a divergence ever occurs, an automatic snapshot reconciliation runs immediately.
- **History Compaction**:
  - After receiving `SYNC_ACK`, `change_log` entries `<= MIN(lastAckedOutSeq)` across paired peers are pruned safely. Tombstones are retained for 30 days to guard against delayed offline replays.

---

## 🧪 Verification & Tests

- **Android Kotlin Unit Tests** (`./gradlew test`):
  - `SyncCryptoTest`: Official RFC 8439 ChaCha20-Poly1305 AEAD vector, tamper rejection, 2048-bit DH symmetry, HKDF-SHA256 SAS & session key derivation, HLC ordering, batch SHA-256.
  - `ProductivityCalculatorTest`, `HeatMapCalculatorTest`, `IntelligentReminderEngineTest`, `DayTaskStatusTest`.
- **GNOME Python End-to-End Sync Tests** (`python3 -m unittest gnome-extension/test_sync_engine.py -v`):
  - RFC 8439 ChaCha20-Poly1305 & DH verification.
  - Real multi-round two-peer SQLite CDC, offline edits, deletions, streak syncing, echo-loop absence, tombstone non-resurrection, duplicate replay idempotency.
  - Live localhost TCP pairing with 6-digit SAS approval, encrypted bidirectional sync convergence, and unauthorized peer rejection (`UNAUTHORIZED_PEER`).

---

## 📁 Repository Structure

```
TaskShaper/
├── app/                         # Native Android Kotlin/Jetpack Compose application
│   └── src/main/java/com/utkarsh/taskshaper/
│       ├── data/local/          # Room v3 Entities, DAOs, AppDatabase, SyncSchemaTriggers
│       ├── data/repository/     # TaskManRepository, ProductivityRepository, Backups
│       ├── domain/              # Math calculators, TaskCategory, models
│       ├── reminder/            # AlarmReceiver, IntelligentReminderEngine
│       ├── sync/                # SyncCrypto, SqliteSyncEngine, WifiSyncManager
│       └── ui/                  # Today, Calendar, Insights, Settings & Floating Dock
├── gnome-extension/             # Unified GNOME Shell Extension (45–49)
│   ├── extension.js             # Panel indicator (7-day habits + tasks + sync dot) & 3-tab UI
│   ├── prefs.js                 # Adwaita Preferences (Sync, Protected Habits, JSON I/O)
│   ├── stylesheet.css           # Soft neutral theme-aware CSS
│   ├── taskshaper_sync_daemon.py# Wi-Fi reactive P2P TCP/UDP sync daemon & JSON-RPC bridge
│   ├── sqlite_sync_engine.py    # Python sqlite3 CDC triggers, HLC, convergence digest
│   ├── sync_crypto.py           # Pure Python RFC 8439 ChaCha20-Poly1305 + 2048-bit DH
│   ├── test_sync_engine.py      # Full automated P2P sync & crypto test suite
│   ├── install.sh               # Installer & extension packager
│   └── README.md                # Desktop installation & usage guide
└── README.md                    # Complete project & architecture documentation
```

---

## 👤 Author & License

**Utkarsh Yadav** ([@utkarsh-brainstorm](https://github.com/utkarsh-brainstorm))
MIT / GPL-3.0 Licensed.
