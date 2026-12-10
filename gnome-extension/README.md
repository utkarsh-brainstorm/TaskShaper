# TaskShaper — Unified GNOME Shell Extension

> **Combines *TaskMan* (Calendar Tasks & Timed Reminders) and *HabitShaper* (7-Day Panel Indicator, Streaks & Sanity-Weighted Productivity Tracker) into a single GNOME Shell 45–49 extension backed by SQLite and encrypted zero-server P2P Wi-Fi sync with TaskShaper Android.**

---

## ✨ Features

- **Unified Top-Panel Indicator**: Shows your trailing 7-day habit color boxes alongside the task list icon and a live P2P Wi-Fi sync status dot.
- **📋 Tasks & Reminders Tab**:
  - Monthly calendar heat map with exact saturation & green/red proportional split cells.
  - Task category chips (`General`, `Work`, `Study`, `Personal`, `Health`) synced cleanly with Android's category-aware intelligent notifications.
  - Strict past-day read-only enforcement (`🔒 Past day — read only`).
  - Inline task deletion confirmation so tasks aren't deleted by mistake.
  - Timed reminders (`+15m`, `+30m`, `+1h`, `+2h`, or custom `HH:MM`) with native GNOME `MessageTray` notifications (**Snooze 5 min** / **Dismiss**) and alarm sound.
- **⭐ Habits & Streaks Tab**:
  - Monthly productivity heat calendar (`-5.0` red to `+5.0` green).
  - Daily Streaks with checkboxes and skip-recovery math (`2 × skipped days`).
  - 3-Step habit logger arranged as **Bad → Neutral → Good** followed by **★1–5** rating.
  - Protected habit & streak deletion (managed safely inside **Preferences**, never accidentally from the main popup).
- **🔄 P2P Wi-Fi Sync Tab (Zero Server)**:
  - Stores everything in `~/.local/share/taskshaper-utkarsh-brainstorm.github.io/taskshaper.db` using the identical SQLite v3 schema & CDC triggers as the Android app.
  - Discovers your Android device when on the same Wi-Fi, prompts once for pairing with a 6-digit **2048-bit Diffie-Hellman SAS code**, and auto-syncs encrypted deltas (`ChaCha20-Poly1305`) thereafter while rejecting unknown devices.
  - Includes **Connect / Pair by IP** fallback for Wi-Fi networks with router AP isolation.

---

## 📦 Installation

### Requirements
- GNOME Shell **45, 46, 47, 48, or 49**
- **Python 3** (standard library only — `sqlite3`, `socket`, `hashlib`, `hmac`; **zero pip packages required!**)

### Install via Script
```bash
git clone https://github.com/utkarsh-brainstorm/TaskShaper.git
cd TaskShaper/gnome-extension
./install.sh
```

Restart GNOME Shell:
- **X11**: Press `Alt+F2`, type `r`, press `Enter`
- **Wayland**: Log out and log back in

### Migrating from Old `TaskMan` & `HabitShaper`
Disable/uninstall the old `taskman@utkarsh-brainstorm.github.io` and `productivity-tracker@heisenberg.local` extensions if installed. On first launch, **TaskShaper** automatically detects and imports your old JSON files from:
- `~/.local/share/taskman-utkarsh-brainstorm.github.io/data.json`
- `~/.local/share/ProductivityTracker/data.json` & `streaks.json`

---

## 🧪 Running Desktop Sync Tests

```bash
python3 -m unittest test_sync_engine.py -v
```

---

## 📁 Files

| File | Role |
| :--- | :--- |
| `extension.js` | GNOME Shell panel UI (Tasks, Habits, Sync tabs + native ReminderDaemon) |
| `prefs.js` | Adwaita Preferences window (Sync peers, Protected habit/streak deletion, JSON backup) |
| `stylesheet.css` | Theme-aware soft neutral styling matching TaskShaper Android |
| `constants.js` | Shared XDG data paths and default port constants (`47821` UDP, `47822` TCP) |
| `taskshaper_sync_daemon.py` | Wi-Fi reactive P2P TCP/UDP sync daemon & stdin/Unix-socket JSON-RPC bridge |
| `sqlite_sync_engine.py` | SQLite schema v3, 15 CDC triggers, HLC ordering, tombstones, compaction, legacy migration |
| `sync_crypto.py` | Pure Python stdlib RFC 8439 ChaCha20-Poly1305, HKDF-SHA256, 2048-bit DH |
| `metadata.json` | GNOME Shell 45–49 extension manifest |
