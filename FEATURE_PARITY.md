# TaskShaper: Feature Parity & Porting Specification

This document provides a comprehensive audit and mapping of every feature, algorithm, user interaction, data model, and state transition between the original GNOME Shell extensions (**HabitShaper** and **TaskMan**) and the unified Android application (**TaskShaper**).

---

## 1. HabitShaper (Productivity Tracker) Parity Mapping

| Original GNOME Extension Feature | Original Source Implementation | Android Implementation (`TaskShaper`) | Parity Status | Notes & Mobile Enhancements |
| :--- | :--- | :--- | :---: | :--- |
| **7-Day Strip Indicator** | `extension.js`: 7 square buttons in GNOME top panel representing the last 7 days. | `SevenDayStrip.kt`: Horizontal strip of 7 square cards with productivity color fill, selected-day ring indicator, day-of-week abbreviations, and day numbers. | ✅ 100% Parity | Responsive touch targets, animated selection indicator, updates dynamically when task/streak data changes. |
| **Color Mapping Metric** | `extension.js`: Smooth color interpolation from Red (`-5.0`), to Yellow (`0.0`), to Green (`+5.0`). | `ProductivityCalculator.metricToColor()`: Exact RGB linear interpolation across $[-5.0, 0.0]$ and $[0.0, 5.0]$. | ✅ 100% Parity | Preserves identical RGB color transitions and thresholds. |
| **3-Step Task Logging Workflow** | `extension.js`: Sequential input (Title -> Sanity Badges -> Star Rating). | `TodayScreen.kt` & `SanitySelector.kt` & `StarRatingBar.kt`: 3-step rapid-entry form with animated step transitions and keyboard IME actions. | ✅ 100% Parity | Step 1 autofocuses, IME "Next" advances to sanity selection, tapping sanity advances to rating, tapping 5th star or "Add Task" commits in seconds. |
| **Sanity Levels & Values** | `extension.js`: Good = 1, Bad = 2, Neutral = 3. | `SanityLevel.kt` enum: `GOOD(1)`, `BAD(2)`, `NEUTRAL(3)`. | ✅ 100% Parity | Green for Good, Red for Bad, Amber for Neutral. |
| **Sanity Scoring Math** | `extension.js`: Good adds `rating`, Bad subtracts `rating`, Neutral contributes 0. Neutral does NOT increment `validCount`. Clamped to $[-5.0, 5.0]$. | `ProductivityCalculator.calculateDailyScore()`: Faithful reproduction of the formula. | ✅ 100% Parity | Verified via unit test suite covering good, bad, neutral, mixed, and empty day scenarios. |
| **Streak Tracking** | `extension.js`: Streaks stored with created date and completion dates array. | `StreakEntity.kt`, `StreakDao.kt`, `ProductivityRepository.kt`: Room persistence with completion histories. | ✅ 100% Parity | Streaks persist across app launches and device reboots. |
| **Streak Score Contribution** | `extension.js`: Completed streak adds $+1.0$ (or $+5.0$ if $\ge 5$ count). Past missed streak subtracts $-1.0$. Unchecked today streak does not penalize. | `ProductivityCalculator.calculateDailyScore()`: Checks whether date is today vs past before applying penalty. | ✅ 100% Parity | Exact match to GNOME extension behavior. |
| **Streak Skip-Recovery Algorithm** | `extension.js`: Consecutive days after skip $\ge \text{skipped} \times 2 \implies$ restores previous streak. | `ProductivityCalculator.calculateStreakCount()`: Complete recovery algorithm implemented in Kotlin. | ✅ 100% Parity | Unit-tested with consecutive completions after 2 missed days. |
| **Fire Emoji Milestone Display** | `extension.js`: Shows fire emoji up to 7, then `+X`. | `ProductivityCalculator.formatFireEmojis()`: Returns 🔥 up to 7, plus `+X` count for $\ge 8$. | ✅ 100% Parity | Displayed prominently in streak list cards and habit summaries. |
| **Task Deletion** | `extension.js`: Hover delete icon on task list items. | `ProductivityItemRow.kt`: Accessible trailing delete icon with confirmation and immediate score recomputation. | ✅ 100% Parity | Replaced hover with clear touch-friendly trailing button. |
| **Monthly Productivity Calendar** | `extension.js`: Grid displaying month days with colored dots/backgrounds based on score. | `UnifiedCalendarView.kt`: Integrated calendar view with day cells colored by daily productivity score. | ✅ 100% Parity | Includes month navigation, day selection, and daily details sheet. |

---

## 2. TaskMan (Calendar Task Manager & Reminders) Parity Mapping

| Original GNOME Extension Feature | Original Source Implementation | Android Implementation (`TaskShaper`) | Parity Status | Notes & Mobile Enhancements |
| :--- | :--- | :--- | :---: | :--- |
| **Monthly Calendar Grid** | `extension.js`: Full calendar grid with previous/next month controls and date selection. | `UnifiedCalendarView.kt`: Material 3 calendar grid with header navigation (previous/next month buttons) and today reset. | ✅ 100% Parity | Supports fast month switching, today highlighting, and selected day ring. |
| **Color-Coded Heat Map** | `extension.js`: HSL math: Green ($H=142, L=45\%$) for done, Red ($H=0, L=55\%$) for incomplete. Saturation $= \min(total / 10, 1.0) \times 100\%$. | `HeatMapCalculator.kt`: Exact conversion of HSL to RGB, saturation proportional to total task count up to 10 tasks. | ✅ 100% Parity | Mathematical fidelity verified by 7 unit tests. |
| **Split-Cell Vertical Proportions** | `extension.js`: Background linear gradient split vertically: bottom `done / total`, top `(total - done) / total`. | `UnifiedCalendarView.kt`: Canvas/Box rendering with proportional green bottom fill and red top fill. | ✅ 100% Parity | Visual representation matches the original GNOME desktop widget. |
| **Perceived Luminance Text Contrast** | `extension.js`: $Y = 0.299 R + 0.587 G + 0.114 B$. If $Y > 0.5 \implies$ dark text, else white text. | `HeatMapCalculator.getContrastTextColor()`: Computes exact luminance of the cell's dominant background. | ✅ 100% Parity | Day numbers remain readable across all saturation levels. |
| **Strict Past-Day Read-Only Lock** | `extension.js`: If $key < today$, task creation, deletion, and completion toggles are locked. | `TodayViewModel.kt`, `CalendarViewModel.kt`, `TaskManRepository.kt`: Checks `isPastDate(dateKey)`. Displays red banner `🔒 Past day — read only`. | ✅ 100% Parity | Task checkboxes and input fields are disabled for past dates, preventing historical data tampering. |
| **Task Creation & Completion** | `extension.js`: Quick text field with Enter to add, click checkbox to toggle done/undone. | `TodayScreen.kt` & `TaskItemRow.kt`: Fast input field with Enter key action and instant checkbox state updates. | ✅ 100% Parity | Responsive Compose states with animated checkmark transitions. |
| **Timed Reminders Mode** | `extension.js`: Clock icon toggle in entry box reveals quick presets and time input. | `TodayScreen.kt`: Clock toggle button reveals quick preset chips (+15m, +30m, +1h, +2h) and custom time picker. | ✅ 100% Parity | Mobile UX enhancement: Material 3 Time Picker dialog + direct quick preset chips. |
| **Quick Time Presets** | `extension.js`: `+15`, `+30`, `+60`, `+120` minutes buttons. | `TodayScreen.kt`: Preset chips labeled `+15m`, `+30m`, `+1h`, `+2h`. | ✅ 100% Parity | Tapping preset automatically calculates target timestamp and schedules alarm. |
| **Exact Time Entry** | `extension.js`: `HH:MM` input field. | `TodayScreen.kt`: Material 3 TimePicker dialog allowing exact hour and minute selection. | ✅ 100% Parity | Formatted as `HH:MM` and persists to `ReminderEntity`. |
| **Android Notifications** | `extension.js`: Desktop notifications via GNOME Shell notification daemon. | `AlarmReceiver.kt` & `ReminderScheduler.kt`: High-priority Android notification on `reminders_channel` with sound and vibration. | ✅ 100% Parity | Uses Android 14 `SCHEDULE_EXACT_ALARM` with standard alarm fallback. |
| **Notification Action: Snooze 5 Min** | `extension.js`: "Snooze 5 min" button reschedules notification. | `NotificationActionReceiver.kt`: Intercepts snooze action and schedules new exact alarm at $currentTime + 5 \times 60 \times 1000$ ms. | ✅ 100% Parity | Fully functional background action receiver; works without opening the app. |
| **Notification Action: Dismiss** | `extension.js`: "Dismiss" removes notification without rescheduling. | `NotificationActionReceiver.kt`: Intercepts dismiss action, cancels notification via `NotificationManagerCompat`. | ✅ 100% Parity | Functional background action receiver. |
| **Device Reboot Resilience** | `extension.js`: GNOME daemon persists across desktop sessions. | `BootReceiver.kt`: Listens for `BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED`, and `MY_PACKAGE_REPLACED` to auto-reschedule pending reminders. | ✅ 100% Parity | Ensures reminders survive Android device restarts. |

---

## 3. Unified Cross-Extension Features

| Feature | Description | Implementation Details |
| :--- | :--- | :--- |
| **Unified Navigation** | Single application cockpit combining both tools. | Jetpack Navigation Compose with 4 destinations: `Today`, `Calendar`, `Insights`, `Settings`. |
| **Calendar Mode Switcher** | Switch between TaskMan Heat Map and HabitShaper Productivity views. | Segmented button group in `CalendarScreen.kt` persisted via DataStore preferences. |
| **Unified JSON Backup & Restore** | Import legacy data from either GNOME extension or full unified backup. | `JsonBackupManager.kt`: Auto-detects GNOME `HabitShaper` (`data.json`, `streaks.json`), `TaskMan` (`data.json`), or unified `taskshaper_backup.json`. |
| **Theme Customization** | System Default, Force Light, or Force Dark mode. | Material 3 Dynamic Theming persisted via Jetpack DataStore in `UserPreferences.kt`. |
| **Privacy & Offline Storage** | 100% local persistence with zero network requirements. | SQLite via Room 2.6.1 (`taskshaper.db`). No analytics, no third-party cloud SDKs. |
