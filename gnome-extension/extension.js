/**
 * TaskShaper — Unified GNOME Shell Extension (Tasks + Reminders + Habits + Streaks + P2P Wi-Fi Sync)
 * UUID: taskshaper@utkarsh-brainstorm.github.io
 *
 * Unifies TaskMan & HabitShaper into a single extension backed by the identical SQLite schema (v3)
 * and encrypted zero-server P2P Wi-Fi synchronization protocol shared with TaskShaper Android.
 *
 * Targets GNOME Shell 45–49 (ESM).
 */

import GObject from 'gi://GObject';
import St from 'gi://St';
import GLib from 'gi://GLib';
import Gio from 'gi://Gio';
import Clutter from 'gi://Clutter';
import Pango from 'gi://Pango';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import * as PanelMenu from 'resource:///org/gnome/shell/ui/panelMenu.js';
import * as PopupMenu from 'resource:///org/gnome/shell/ui/popupMenu.js';
import * as MessageTray from 'resource:///org/gnome/shell/ui/messageTray.js';
import { Extension } from 'resource:///org/gnome/shell/extensions/extension.js';

import { DATA_DIR, DEFAULT_TCP_PORT } from './constants.js';

// ─── Constants & Color Helpers ───────────────────────────────────────────────

const DAYS_SHORT = ['Su', 'Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa'];
const MONTH_NAMES = [
    'January', 'February', 'March', 'April', 'May', 'June',
    'July', 'August', 'September', 'October', 'November', 'December',
];

const CATEGORIES = [
    { id: 'General', icon: '📌', label: 'General' },
    { id: 'Work', icon: '💼', label: 'Work' },
    { id: 'Study', icon: '📚', label: 'Study' },
    { id: 'Personal', icon: '👤', label: 'Personal' },
    { id: 'Health', icon: '🏃', label: 'Health' },
];

function dateKey(year, month, day) {
    return `${year}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

function todayKey() {
    const n = GLib.DateTime.new_now_local();
    return dateKey(n.get_year(), n.get_month(), n.get_day_of_month());
}

function isPastDate(key) {
    return key < todayKey();
}

function daysInMonth(year, month) {
    return new Date(year, month, 0).getDate();
}

function firstDayOfWeek(yr, mo) {
    return new Date(yr, mo - 1, 1).getDay();
}

function hslToRgbValues(h, s, l) {
    s /= 100;
    l /= 100;
    const c = (1 - Math.abs(2 * l - 1)) * s;
    const x = c * (1 - Math.abs(((h / 60) % 2) - 1));
    const m = l - c / 2;
    let r = 0, g = 0, b = 0;
    if (h < 60) { r = c; g = x; b = 0; }
    else if (h < 120) { r = x; g = c; b = 0; }
    else if (h < 180) { r = 0; g = c; b = x; }
    else if (h < 240) { r = 0; g = x; b = c; }
    else if (h < 300) { r = x; g = 0; b = c; }
    else { r = c; g = 0; b = x; }
    return [Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255)];
}

function perceivedLuminance(r, g, b) {
    return (0.299 * r + 0.587 * g + 0.114 * b) / 255;
}

// Vibrant, high-contrast saturated palette for GNOME panel & calendar
function metricToColor(metric) {
    const clamped = Math.max(-5, Math.min(5, metric));
    const norm = (clamped + 5) / 10; // 0.0 -> 1.0
    const bad = [239, 68, 68];       // #EF4444 vivid crimson
    const neu = [245, 158, 11];      // #F59E0B rich amber
    const good = [34, 197, 94];      // #22C55E vivid emerald
    let r, g, b;
    if (norm < 0.5) {
        const t = norm * 2;
        r = Math.round(bad[0] + (neu[0] - bad[0]) * t);
        g = Math.round(bad[1] + (neu[1] - bad[1]) * t);
        b = Math.round(bad[2] + (neu[2] - bad[2]) * t);
    } else {
        const t = (norm - 0.5) * 2;
        r = Math.round(neu[0] + (good[0] - neu[0]) * t);
        g = Math.round(neu[1] + (good[1] - neu[1]) * t);
        b = Math.round(neu[2] + (good[2] - neu[2]) * t);
    }
    return `rgb(${r},${g},${b})`;
}

function formatFireEmojis(count) {
    if (count <= 0) return '';
    const fires = '🔥'.repeat(Math.min(count, 7));
    return count > 7 ? `${fires} +${count - 7}` : fires;
}

function setScrollChild(scrollView, child) {
    if (typeof scrollView.set_child === 'function') {
        scrollView.set_child(child);
    } else {
        scrollView.add_child(child);
    }
}

// ─── DaemonBridge (Non-blocking Python SQLite + P2P Sync RPC Client) ─────────

class DaemonBridge {
    constructor(extensionPath, cancellable) {
        this._extPath = extensionPath;
        this._cancellable = cancellable;
        this._proc = null;
        this._stdin = null;
        this._stdout = null;
        this._nextId = 1;
        this._pending = new Map();
        this._listeners = new Set();
        this._stopped = false;
    }

    start() {
        const daemonScript = GLib.build_filenamev([this._extPath, 'taskshaper_sync_daemon.py']);
        this._proc = Gio.Subprocess.new(
            ['python3', daemonScript, '--data-dir', DATA_DIR, '--port', String(DEFAULT_TCP_PORT)],
            Gio.SubprocessFlags.STDIN_PIPE | Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_PIPE
        );
        this._stdin = new Gio.DataOutputStream({ base_stream: this._proc.get_stdin_pipe() });
        this._stdout = new Gio.DataInputStream({ base_stream: this._proc.get_stdout_pipe() });
        this._readNextLine();
    }

    onEvent(cb) {
        this._listeners.add(cb);
        return () => this._listeners.delete(cb);
    }

    _readNextLine() {
        if (this._stopped || !this._stdout) return;
        this._stdout.read_line_async(GLib.PRIORITY_DEFAULT, this._cancellable, (stream, res) => {
            if (this._stopped) return;
            try {
                const [lineBytes] = stream.read_line_finish(res);
                if (lineBytes === null) return;
                const line = new TextDecoder('utf-8').decode(lineBytes).trim();
                if (line.length > 0) {
                    this._handleMessage(line);
                }
                this._readNextLine();
            } catch (e) {
                if (!this._stopped && !e.matches?.(Gio.IOErrorEnum, Gio.IOErrorEnum.CANCELLED)) {
                    console.error('[TaskShaper] Daemon read error', e);
                }
            }
        });
    }

    _handleMessage(line) {
        let msg;
        try {
            msg = JSON.parse(line);
        } catch (e) {
            console.error('[TaskShaper] Bad JSON from daemon:', line);
            return;
        }

        if (msg.event) {
            for (const cb of this._listeners) {
                try { cb(msg.event, msg.payload || {}); } catch (e) { console.error(e); }
            }
            return;
        }

        if (msg.id !== undefined && msg.id !== null && this._pending.has(msg.id)) {
            const { resolve, reject } = this._pending.get(msg.id);
            this._pending.delete(msg.id);
            if (msg.result && msg.result.error) {
                reject(new Error(msg.result.error));
            } else {
                resolve(msg.result);
            }
        }
    }

    call(method, params = {}) {
        if (this._stopped || !this._stdin) {
            return Promise.reject(new Error('Daemon not running'));
        }
        const id = this._nextId++;
        const payload = `${JSON.stringify({ id, method, params })}\n`;
        return new Promise((resolve, reject) => {
            this._pending.set(id, { resolve, reject });
            try {
                this._stdin.put_string(payload, this._cancellable);
                this._stdin.flush(this._cancellable);
            } catch (e) {
                this._pending.delete(id);
                reject(e);
            }
        });
    }

    destroy() {
        this._stopped = true;
        for (const { reject } of this._pending.values()) {
            reject(new Error('Bridge destroyed'));
        }
        this._pending.clear();
        this._listeners.clear();
        try { this._stdin?.close(null); } catch (_) {}
        try { this._proc?.force_exit(); } catch (_) {}
        this._proc = null;
    }
}

// ─── ReminderDaemon ──────────────────────────────────────────────────────────

class ReminderDaemon {
    constructor(bridge, onChanged) {
        this._bridge = bridge;
        this._onChanged = onChanged;
        this._timeout = null;
        this._source = null;
    }

    enable() {
        try {
            this._source = new MessageTray.Source({
                title: 'TaskShaper',
                iconName: 'alarm-symbolic',
            });
            Main.messageTray.add(this._source);
        } catch (e) {
            console.error('[TaskShaper] Failed to create notification source', e);
        }
        this._check();
        this._timeout = GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, 30, () => {
            this._check();
            return GLib.SOURCE_CONTINUE;
        });
    }

    disable() {
        if (this._timeout !== null) {
            GLib.source_remove(this._timeout);
            this._timeout = null;
        }
        if (this._source) {
            try { this._source.destroy(); } catch (_) {}
            this._source = null;
        }
    }

    async _check() {
        try {
            const res = await this._bridge.call('get_active_reminders');
            const now = new Date();
            for (const rem of (res?.reminders || [])) {
                if (rem.firedAt) {
                    const firedTime = new Date(rem.firedAt);
                    if (now - firedTime < 5 * 60_000) continue;
                }
                if (rem.snoozedUntil && now < new Date(rem.snoozedUntil)) continue;

                const diff = now - new Date(`${rem.dateKey}T${rem.time}:00`);
                if (diff >= 0 && diff < 45_000) {
                    await this._bridge.call('mark_reminder_fired', { id: rem.id });
                    this._notify(rem);
                }
            }
        } catch (_) {}
    }

    notifyCustom(title, body) {
        try {
            if (this._source) {
                const n = new MessageTray.Notification({
                    source: this._source,
                    title,
                    body,
                    isTransient: false,
                    urgency: MessageTray.Urgency.HIGH,
                });
                this._source.addNotification(n);
                return;
            }
        } catch (_) {}
        Main.notify(title, body);
    }

    _notify(rem) {
        try {
            global.get_sound_player().play_from_theme('alarm-clock-elapsed', 'TaskShaper Reminder', null);
        } catch (_) {}

        if (!this._source) {
            Main.notify(`⏰ Reminder: ${rem.text}`, rem.time);
            return;
        }
        try {
            const notification = new MessageTray.Notification({
                source: this._source,
                title: `⏰ ${rem.time} — Reminder`,
                body: rem.text,
                isTransient: false,
                urgency: MessageTray.Urgency.HIGH,
            });
            notification.addAction('Snooze 5 min', async () => {
                await this._bridge.call('snooze_reminder', { id: rem.id, minutes: 5 });
                this._onChanged();
            });
            notification.addAction('Dismiss', async () => {
                await this._bridge.call('dismiss_reminder', { id: rem.id });
                this._onChanged();
            });
            this._source.addNotification(notification);
        } catch (e) {
            Main.notify(`⏰ Reminder: ${rem.text}`, rem.time);
        }
    }
}

// ─── Unified Panel Indicator ─────────────────────────────────────────────────

const TaskShaperIndicator = GObject.registerClass(
class TaskShaperIndicator extends PanelMenu.Button {
    _init(bridge, reminderDaemon, extensionObj) {
        super._init(0.5, 'TaskShaper', false);
        this._bridge = bridge;
        this._reminderDaemon = reminderDaemon;
        this._extensionObj = extensionObj;

        const now = GLib.DateTime.new_now_local();
        this._viewYear = now.get_year();
        this._viewMonth = now.get_month();
        this._selectedKey = todayKey();
        this._activeTab = 'tasks'; // 'tasks' | 'habits' | 'sync'

        // TaskMan entry state
        this._entryMode = 'task';
        this._selectedCategory = 'General';
        this._pendingDeleteTaskId = null;

        // HabitShaper 3-step input state
        this._prodStep = 0; // 0=title, 1=sanity(Bad/Neutral/Good), 2=score(1-5)
        this._prodTitle = '';
        this._prodSanity = 3;
        this._streakDialogOpen = false;

        // Latest snapshot from Python SQLite daemon
        this._snapshot = null;
        this._syncStatus = null;
        this._timeouts = new Set();

        this._buildPanelButton();
        this._buildPopup();

        this._unsubEvents = this._bridge.onEvent((ev, payload) => {
            if (ev === 'db_updated') {
                this._refreshAll();
            } else if (ev === 'sync_status') {
                this._syncStatus = payload;
                this._updatePanelSyncDot();
                if (this._activeTab === 'sync') this._renderSyncTab();
            } else if (ev === 'peer_discovered') {
                this._reminderDaemon.notifyCustom(
                    '🔗 TaskShaper Device Found on Wi-Fi',
                    `"${payload.deviceName}" (${payload.host}) is nearby. Open TaskShaper → Sync to pair.`
                );
                this._refreshSyncStatus();
            } else if (ev === 'pairing_request') {
                this._reminderDaemon.notifyCustom(
                    `🔐 Pairing Request: ${payload.peerName}`,
                    `Verify 6-digit code ${payload.sasCode} in TaskShaper → Sync tab to authorize.`
                );
                this._activeTab = 'sync';
                this._updateTabButtons();
                this._refreshSyncStatus();
            } else if (ev === 'pairing_cleared') {
                this._refreshSyncStatus();
            }
        });

        this.menu.connect('open-state-changed', (_m, isOpen) => {
            if (isOpen) {
                this._refreshAll();
                this._refreshSyncStatus();
                this._addTimeout(60, () => {
                    if (this._activeTab === 'tasks' && !isPastDate(this._selectedKey)) {
                        this._taskEntry?.grab_key_focus();
                    } else if (this._activeTab === 'habits' && !isPastDate(this._selectedKey)) {
                        this._habitEntry?.grab_key_focus();
                    }
                });
            } else {
                this._pendingDeleteTaskId = null;
            }
        });

        this._refreshAll();
        this._refreshSyncStatus();
    }

    _addTimeout(ms, fn) {
        let id;
        id = GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => {
            this._timeouts.delete(id);
            fn();
            return GLib.SOURCE_REMOVE;
        });
        this._timeouts.add(id);
        return id;
    }

    destroy() {
        this._unsubEvents?.();
        for (const id of this._timeouts) GLib.source_remove(id);
        this._timeouts.clear();
        super.destroy();
    }

    // ── Top Panel Widget (7-Day Habit Boxes + Task Icon + Sync Dot) ──

    _buildPanelButton() {
        const panelBox = new St.BoxLayout({
            orientation: Clutter.Orientation.HORIZONTAL,
            y_align: Clutter.ActorAlign.CENTER,
            style_class: 'taskshaper-panel-box',
        });

        this._panelDayBoxes = [];
        for (let i = 0; i < 7; i++) {
            const box = new St.Widget({
                width: 12,
                height: 12,
                y_align: Clutter.ActorAlign.CENTER,
                style_class: 'taskshaper-panel-day-box',
                style: 'border-radius: 3px; background-color: rgba(127,127,127,0.3);',
            });
            this._panelDayBoxes.push(box);
            panelBox.add_child(box);
        }

        const taskIcon = new St.Icon({
            icon_name: 'view-list-symbolic',
            style_class: 'system-status-icon taskshaper-panel-icon',
        });
        panelBox.add_child(taskIcon);

        this._syncDot = new St.Widget({
            width: 7,
            height: 7,
            y_align: Clutter.ActorAlign.CENTER,
            style_class: 'taskshaper-sync-dot',
            style: 'border-radius: 4px; background-color: rgba(127,127,127,0.5);',
        });
        panelBox.add_child(this._syncDot);

        this.add_child(panelBox);
    }

    _updatePanelColors() {
        const seven = this._snapshot?.sevenDayMetrics || [];
        for (let i = 0; i < 7; i++) {
            const metric = seven[i]?.metric ?? 0;
            const color = metricToColor(metric);
            this._panelDayBoxes[i].set_style(`border-radius: 3px; background-color: ${color};`);
        }
    }

    _updatePanelSyncDot() {
        if (!this._syncDot) return;
        const st = this._syncStatus;
        let color = 'rgba(161,161,170,0.7)';
        if (st?.pendingPairing) {
            color = '#3b82f6'; // Blue alert for pairing prompt
        } else if (st?.isSyncing) {
            color = '#F59E0B'; // Vivid amber syncing
        } else if (st?.isOnline) {
            color = '#22C55E'; // Vivid green Wi-Fi ready
        }
        this._syncDot.set_style(`border-radius: 4px; background-color: ${color};`);
    }

    // ── Popup Layout ──

    _buildPopup() {
        // Use PopupMenuSection instead of non-reactive PopupBaseMenuItem so GNOME Shell
        // never applies .popup-menu-item:insensitive (50% opacity washout) to our UI.
        const mainSection = new PopupMenu.PopupMenuSection();
        mainSection.actor.add_style_class_name('taskshaper-popup-content');

        this._rootBox = new St.BoxLayout({
            orientation: Clutter.Orientation.VERTICAL,
            x_expand: true,
            style_class: 'taskshaper-root',
        });

        // Header + Tabs
        const topRow = new St.BoxLayout({
            orientation: Clutter.Orientation.HORIZONTAL,
            style_class: 'taskshaper-tab-bar',
            x_expand: true,
        });

        this._tabTasksBtn = new St.Button({
            label: '📋 Tasks',
            style_class: 'taskshaper-tab-btn taskshaper-tab-btn-active',
            x_expand: true,
            reactive: true,
            can_focus: true,
        });
        this._tabTasksBtn.connect('clicked', () => this._switchTab('tasks'));

        this._tabHabitsBtn = new St.Button({
            label: '⭐ Habits',
            style_class: 'taskshaper-tab-btn',
            x_expand: true,
            reactive: true,
            can_focus: true,
        });
        this._tabHabitsBtn.connect('clicked', () => this._switchTab('habits'));

        this._tabSyncBtn = new St.Button({
            label: '🔄 Sync',
            style_class: 'taskshaper-tab-btn',
            x_expand: true,
            reactive: true,
            can_focus: true,
        });
        this._tabSyncBtn.connect('clicked', () => this._switchTab('sync'));

        const prefsBtn = new St.Button({
            label: '⚙',
            style_class: 'taskshaper-prefs-btn',
            reactive: true,
            can_focus: true,
        });
        prefsBtn.connect('clicked', () => {
            this.menu.close();
            this._extensionObj.openPreferences();
        });

        topRow.add_child(this._tabTasksBtn);
        topRow.add_child(this._tabHabitsBtn);
        topRow.add_child(this._tabSyncBtn);
        topRow.add_child(prefsBtn);
        this._rootBox.add_child(topRow);

        // Tab content body
        this._bodyBox = new St.BoxLayout({
            orientation: Clutter.Orientation.VERTICAL,
            x_expand: true,
        });
        this._rootBox.add_child(this._bodyBox);

        mainSection.actor.add_child(this._rootBox);
        this.menu.addMenuItem(mainSection);

        this._renderActiveTab();
    }

    _switchTab(tab) {
        this._activeTab = tab;
        this._pendingDeleteTaskId = null;
        this._updateTabButtons();
        this._renderActiveTab();
        if (tab === 'sync') this._refreshSyncStatus();
    }

    _updateTabButtons() {
        const setCls = (btn, active) =>
            btn.set_style_class_name(active ? 'taskshaper-tab-btn taskshaper-tab-btn-active' : 'taskshaper-tab-btn');
        setCls(this._tabTasksBtn, this._activeTab === 'tasks');
        setCls(this._tabHabitsBtn, this._activeTab === 'habits');
        setCls(this._tabSyncBtn, this._activeTab === 'sync');
    }

    async _refreshAll() {
        try {
            this._snapshot = await this._bridge.call('get_state', {
                dateKey: this._selectedKey,
                year: this._viewYear,
                month: this._viewMonth,
            });
            this._updatePanelColors();
            if (this._activeTab !== 'sync') {
                this._renderActiveTab();
            }
        } catch (e) {
            console.error('[TaskShaper] Failed to refresh state', e);
        }
    }

    async _refreshSyncStatus() {
        try {
            this._syncStatus = await this._bridge.call('get_sync_status');
            this._updatePanelSyncDot();
            if (this._activeTab === 'sync') {
                this._renderSyncTab();
            }
        } catch (e) {
            console.error('[TaskShaper] Failed to refresh sync status', e);
        }
    }

    _renderActiveTab() {
        if (this._activeTab === 'tasks') this._renderTasksTab();
        else if (this._activeTab === 'habits') this._renderHabitsTab();
        else this._renderSyncTab();
    }

    // ── Shared Calendar Grid Builder ──

    _buildCalendarWidget(mode) {
        const calBox = new St.BoxLayout({
            orientation: Clutter.Orientation.VERTICAL,
            style_class: 'taskshaper-calendar-box',
        });

        const header = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-cal-header' });
        const prevBtn = new St.Button({ label: '‹', style_class: 'taskshaper-cal-nav-btn', reactive: true });
        prevBtn.connect('clicked', () => {
            this._viewMonth--;
            if (this._viewMonth < 1) { this._viewMonth = 12; this._viewYear--; }
            this._refreshAll();
        });
        const nextBtn = new St.Button({ label: '›', style_class: 'taskshaper-cal-nav-btn', reactive: true });
        nextBtn.connect('clicked', () => {
            this._viewMonth++;
            if (this._viewMonth > 12) { this._viewMonth = 1; this._viewYear++; }
            this._refreshAll();
        });
        header.add_child(prevBtn);
        header.add_child(new St.Label({
            text: `${MONTH_NAMES[this._viewMonth - 1]} ${this._viewYear}`,
            style_class: 'taskshaper-cal-month-label',
            x_expand: true,
            x_align: Clutter.ActorAlign.CENTER,
        }));
        header.add_child(nextBtn);
        calBox.add_child(header);

        const dowRow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL });
        for (const d of DAYS_SHORT) {
            dowRow.add_child(new St.Label({ text: d, style_class: 'taskshaper-cal-dow', x_align: Clutter.ActorAlign.CENTER }));
        }
        calBox.add_child(dowRow);

        const grid = new St.Widget({
            layout_manager: new Clutter.GridLayout({ orientation: Clutter.Orientation.HORIZONTAL }),
            reactive: true,
        });
        const gl = grid.layout_manager;
        const yr = this._viewYear, mo = this._viewMonth;
        const today = todayKey();
        const startDow = firstDayOfWeek(yr, mo);
        const totalDays = daysInMonth(yr, mo);
        const prevDays = daysInMonth(mo === 1 ? yr - 1 : yr, mo === 1 ? 12 : mo - 1);

        let col = startDow, row = 0;
        for (let i = 0; i < startDow; i++) {
            gl.attach(this._makeCalCell(prevDays - startDow + 1 + i, true, null, today, mode), i, 0, 1, 1);
        }
        for (let d = 1; d <= totalDays; d++) {
            gl.attach(this._makeCalCell(d, false, dateKey(yr, mo, d), today, mode), col, row, 1, 1);
            if (++col > 6) { col = 0; row++; }
        }
        let nd = 1;
        while (col !== 0) {
            gl.attach(this._makeCalCell(nd++, true, null, today, mode), col, row, 1, 1);
            if (++col > 6) { col = 0; row++; }
        }
        calBox.add_child(grid);
        return calBox;
    }

    _makeCalCell(dayNum, otherMonth, key, today, mode) {
        const btn = new St.Button({
            reactive: !otherMonth,
            can_focus: !otherMonth,
            style_class: 'taskshaper-cal-day',
            x_align: Clutter.ActorAlign.CENTER,
        });
        const container = new St.Widget({ layout_manager: new Clutter.BinLayout(), x_expand: true, y_expand: true });
        const lbl = new St.Label({
            text: String(dayNum),
            style_class: 'taskshaper-cal-day-label',
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
            x_expand: true,
            y_expand: true,
        });
        if (otherMonth) lbl.add_style_class_name('taskshaper-cal-day-other-month');
        container.add_child(lbl);
        btn.set_child(container);

        if (otherMonth) {
            btn.add_style_class_name('taskshaper-cal-day-other-month');
            return btn;
        }
        if (key === today) {
            btn.add_style_class_name('taskshaper-cal-day-today');
            lbl.add_style_class_name('taskshaper-cal-day-today');
        }
        if (key === this._selectedKey) {
            btn.add_style_class_name('taskshaper-cal-day-selected');
        }

        if (mode === 'tasks') {
            const summary = this._snapshot?.monthTasks?.[key];
            if (summary && summary.total > 0) {
                const total = summary.total;
                const done = summary.done;
                const sat = Math.max(58, Math.min(total / 10, 1.0) * 100);
                const gV = hslToRgbValues(142, sat, 44);
                const rV = hslToRgbValues(0, sat, 52);
                const green = `rgb(${gV[0]},${gV[1]},${gV[2]})`;
                const red = `rgb(${rV[0]},${rV[1]},${rV[2]})`;
                const CELL_H = 35;
                const greenH = Math.round((done / total) * CELL_H);
                const redH = CELL_H - greenH;
                const avgLum = (redH * perceivedLuminance(...rV) + greenH * perceivedLuminance(...gV)) / CELL_H;
                lbl.set_style(`color: ${avgLum > 0.56 ? '#09090B' : '#FFFFFF'}; font-weight: bold;`);
                if (greenH === 0) {
                    btn.set_style(`background: ${red}; border-radius: 8px; padding: 0; border: 1px solid rgba(0,0,0,0.2);`);
                } else if (redH === 0) {
                    btn.set_style(`background: ${green}; border-radius: 8px; padding: 0; border: 1px solid rgba(0,0,0,0.2);`);
                } else {
                    btn.set_style(`background: ${red}; border-radius: 8px; padding: 0; border: 1px solid rgba(0,0,0,0.2);`);
                    const overlay = new St.Widget({
                        x_expand: true,
                        y_expand: true,
                        y_align: Clutter.ActorAlign.END,
                        style: `background: ${green}; min-height: ${greenH}px; max-height: ${greenH}px; border-radius: 0 0 8px 8px;`,
                    });
                    container.insert_child_at_index(overlay, 0);
                }
            }
        } else {
            const metric = this._snapshot?.monthMetrics?.[key] ?? 0;
            if (metric !== 0 || key <= today) {
                const col = metricToColor(metric);
                btn.set_style(`background: ${col}; border-radius: 8px; border: 1px solid rgba(0,0,0,0.2);`);
                lbl.set_style(`color: ${metric <= -1.5 ? '#FFFFFF' : '#09090B'}; font-weight: bold;`);
            }
        }

        btn.connect('clicked', () => {
            this._selectedKey = key;
            this._pendingDeleteTaskId = null;
            this._refreshAll();
        });
        return btn;
    }

    // ── TAB 1: Tasks & Reminders ──

    _renderTasksTab() {
        this._bodyBox.destroy_all_children();
        this._bodyBox.add_child(this._buildCalendarWidget('tasks'));
        this._bodyBox.add_child(new St.Widget({ style_class: 'taskshaper-separator' }));

        const listWrap = new St.BoxLayout({
            orientation: Clutter.Orientation.VERTICAL,
            style_class: 'taskshaper-section',
            x_expand: true,
        });

        const [yr, mo, dy] = this._selectedKey.split('-').map(Number);
        const dateTitle = new Date(yr, mo - 1, dy).toLocaleDateString(undefined, {
            weekday: 'short', month: 'short', day: 'numeric', year: 'numeric',
        });
        listWrap.add_child(new St.Label({ text: dateTitle, style_class: 'taskshaper-date-label' }));

        const past = isPastDate(this._selectedKey);
        if (past) {
            listWrap.add_child(new St.Label({
                text: '🔒 Past day — read only',
                style_class: 'taskshaper-past-banner',
            }));
        }

        const scroll = new St.ScrollView({
            style_class: 'taskshaper-scroll',
            hscrollbar_policy: St.PolicyType.NEVER,
            vscrollbar_policy: St.PolicyType.AUTOMATIC,
            x_expand: true,
        });
        const listBox = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, x_expand: true });
        setScrollChild(scroll, listBox);

        const tasks = this._snapshot?.tasks || [];
        const reminders = this._snapshot?.reminders || [];

        if (tasks.length === 0 && reminders.length === 0) {
            listBox.add_child(new St.Label({
                text: past ? 'No tasks recorded for this day.' : 'No tasks yet. Add one below!',
                style_class: 'taskshaper-empty-label',
                x_align: Clutter.ActorAlign.CENTER,
                x_expand: true,
            }));
        } else {
            for (const task of tasks) {
                listBox.add_child(this._makeTaskRow(task, past));
            }
            if (reminders.length > 0) {
                listBox.add_child(new St.Label({
                    text: '── Reminders ──',
                    style_class: 'taskshaper-reminders-header',
                    x_align: Clutter.ActorAlign.CENTER,
                    x_expand: true,
                }));
                for (const rem of reminders) {
                    listBox.add_child(this._makeReminderRow(rem, past));
                }
            }
        }
        listWrap.add_child(scroll);

        if (!past) {
            // Entry Row
            const entryBox = new St.BoxLayout({
                orientation: Clutter.Orientation.HORIZONTAL,
                style_class: 'taskshaper-entry-box',
                x_expand: true,
            });
            this._taskEntry = new St.Entry({
                hint_text: this._entryMode === 'task' ? 'New task…' : 'Reminder note…',
                style_class: 'taskshaper-entry',
                can_focus: true,
                x_expand: true,
            });
            this._taskEntry.clutter_text.connect('activate', () => this._submitTaskOrReminder());

            const taskModeBtn = new St.Button({
                label: '📝',
                style_class: this._entryMode === 'task' ? 'taskshaper-mode-btn taskshaper-mode-btn-active' : 'taskshaper-mode-btn',
                reactive: true,
            });
            taskModeBtn.connect('clicked', () => {
                this._entryMode = 'task';
                this._renderTasksTab();
                this._addTimeout(40, () => this._taskEntry?.grab_key_focus());
            });

            const remModeBtn = new St.Button({
                label: '⏰',
                style_class: this._entryMode === 'reminder' ? 'taskshaper-mode-btn taskshaper-mode-btn-active' : 'taskshaper-mode-btn',
                reactive: true,
            });
            remModeBtn.connect('clicked', () => {
                this._entryMode = 'reminder';
                this._renderTasksTab();
                this._addTimeout(40, () => this._timeEntry?.grab_key_focus());
            });

            entryBox.add_child(this._taskEntry);
            entryBox.add_child(taskModeBtn);
            entryBox.add_child(remModeBtn);
            listWrap.add_child(entryBox);

            if (this._entryMode === 'task') {
                // Category Chips (Work, Study, Personal, Health, General — 100% Android Parity!)
                const catRow = new St.BoxLayout({
                    orientation: Clutter.Orientation.HORIZONTAL,
                    style_class: 'taskshaper-category-row',
                    x_expand: true,
                });
                for (const cat of CATEGORIES) {
                    const active = this._selectedCategory === cat.id;
                    const chip = new St.Button({
                        label: `${cat.icon} ${cat.label}`,
                        style_class: active ? 'taskshaper-cat-chip taskshaper-cat-chip-active' : 'taskshaper-cat-chip',
                        reactive: true,
                        x_expand: true,
                    });
                    chip.connect('clicked', () => {
                        this._selectedCategory = cat.id;
                        this._renderTasksTab();
                    });
                    catRow.add_child(chip);
                }
                listWrap.add_child(catRow);
            } else {
                // Reminder presets + HH:MM
                const timeRow = new St.BoxLayout({
                    orientation: Clutter.Orientation.VERTICAL,
                    style_class: 'taskshaper-time-row',
                    x_expand: true,
                });
                const presetRow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-preset-row', x_expand: true });
                for (const { label, mins } of [
                    { label: '+15m', mins: 15 }, { label: '+30m', mins: 30 },
                    { label: '+1h', mins: 60 }, { label: '+2h', mins: 120 },
                ]) {
                    const b = new St.Button({ label, style_class: 'taskshaper-preset-btn', x_expand: true, reactive: true });
                    b.connect('clicked', () => this._addRelativeReminder(mins));
                    presetRow.add_child(b);
                }
                timeRow.add_child(presetRow);

                const customRow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-custom-row', x_expand: true });
                this._timeEntry = new St.Entry({ hint_text: 'HH:MM', style_class: 'taskshaper-time-entry', can_focus: true, x_expand: true });
                this._timeEntry.clutter_text.connect('activate', () => this._confirmExactReminder());
                const okBtn = new St.Button({ label: '✓', style_class: 'taskshaper-confirm-btn', reactive: true });
                okBtn.connect('clicked', () => this._confirmExactReminder());
                customRow.add_child(new St.Label({ text: 'Custom:', style_class: 'taskshaper-time-label', y_align: Clutter.ActorAlign.CENTER }));
                customRow.add_child(this._timeEntry);
                customRow.add_child(okBtn);
                timeRow.add_child(customRow);
                listWrap.add_child(timeRow);
            }
        }
        this._bodyBox.add_child(listWrap);
    }

    _makeTaskRow(task, past) {
        const row = new St.BoxLayout({
            orientation: Clutter.Orientation.HORIZONTAL,
            style_class: 'taskshaper-task-row',
            x_expand: true,
            reactive: !past,
        });

        const checkBtn = new St.Button({
            style_class: task.isDone ? 'taskshaper-checkbox taskshaper-checkbox-done' : 'taskshaper-checkbox',
            label: task.isDone ? '✓' : '',
            reactive: !past,
            can_focus: !past,
        });

        if (!past) {
            checkBtn.connect('clicked', async () => {
                await this._bridge.call('toggle_task', { id: task.id });
                if (!task.isDone) {
                    row.set_style('background: rgba(74,222,128,0.22); border-radius: 6px;');
                    row.ease({
                        opacity: 0,
                        duration: 280,
                        mode: Clutter.AnimationMode.EASE_IN_CUBIC,
                        onComplete: () => this._refreshAll(),
                    });
                } else {
                    this._refreshAll();
                }
            });
        }

        const textCol = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, x_expand: true });
        let lblClass = 'taskshaper-task-label';
        if (past && !task.isDone) lblClass += ' taskshaper-task-label-past';
        if (task.isDone) lblClass += ' taskshaper-task-label-done';

        const lbl = new St.Label({ text: task.text, style_class: lblClass, x_expand: true });
        lbl.clutter_text.line_wrap = true;
        lbl.clutter_text.line_wrap_mode = Pango.WrapMode.WORD_CHAR;
        lbl.clutter_text.ellipsize = Pango.EllipsizeMode.NONE;
        textCol.add_child(lbl);

        if (task.category && task.category !== 'General') {
            const catMeta = CATEGORIES.find(c => c.id.toLowerCase() === task.category.toLowerCase()) || { icon: '🏷', label: task.category };
            textCol.add_child(new St.Label({
                text: `${catMeta.icon} ${catMeta.label}`,
                style_class: 'taskshaper-task-cat-badge',
            }));
        }

        row.add_child(checkBtn);
        row.add_child(textCol);

        // Task Delete with Confirmation (matches Android behavior)
        if (!past) {
            if (this._pendingDeleteTaskId === task.id) {
                const confirmDel = new St.Button({ label: 'Delete?', style_class: 'taskshaper-delete-confirm-btn', reactive: true });
                confirmDel.connect('clicked', async () => {
                    this._pendingDeleteTaskId = null;
                    await this._bridge.call('delete_task', { id: task.id });
                    this._refreshAll();
                });
                const cancelDel = new St.Button({ label: '✕', style_class: 'taskshaper-delete-btn', reactive: true });
                cancelDel.connect('clicked', () => {
                    this._pendingDeleteTaskId = null;
                    this._renderTasksTab();
                });
                row.add_child(confirmDel);
                row.add_child(cancelDel);
            } else {
                const delBtn = new St.Button({ label: '✕', style_class: 'taskshaper-delete-btn', reactive: true });
                delBtn.connect('clicked', () => {
                    this._pendingDeleteTaskId = task.id;
                    this._renderTasksTab();
                });
                row.add_child(delBtn);
            }
        }
        return row;
    }

    _makeReminderRow(rem, past) {
        const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-reminder-row', x_expand: true });
        row.add_child(new St.Label({ text: '⏰', style_class: 'taskshaper-reminder-icon', y_align: Clutter.ActorAlign.CENTER }));
        const textLbl = new St.Label({ text: rem.text, style_class: 'taskshaper-reminder-text', x_expand: true, y_align: Clutter.ActorAlign.CENTER });
        textLbl.clutter_text.line_wrap = true;
        row.add_child(textLbl);
        row.add_child(new St.Label({ text: rem.time, style_class: 'taskshaper-reminder-chip', y_align: Clutter.ActorAlign.CENTER }));
        if (!past) {
            const delBtn = new St.Button({ label: '✕', style_class: 'taskshaper-delete-btn', reactive: true });
            delBtn.connect('clicked', async () => {
                await this._bridge.call('dismiss_reminder', { id: rem.id });
                this._refreshAll();
            });
            row.add_child(delBtn);
        }
        return row;
    }

    async _submitTaskOrReminder() {
        const text = (this._taskEntry?.get_text() || '').trim();
        if (!text) return;
        if (this._entryMode === 'task') {
            await this._bridge.call('add_task', {
                dateKey: this._selectedKey,
                text,
                category: this._selectedCategory,
            });
            this._taskEntry.set_text('');
            this._refreshAll();
        } else {
            this._timeEntry?.grab_key_focus();
        }
    }

    async _addRelativeReminder(mins) {
        const text = (this._taskEntry?.get_text() || '').trim();
        if (!text) { this._taskEntry?.grab_key_focus(); return; }
        const t = new Date(Date.now() + mins * 60_000);
        const timeStr = `${String(t.getHours()).padStart(2, '0')}:${String(t.getMinutes()).padStart(2, '0')}`;
        await this._bridge.call('add_reminder', { dateKey: this._selectedKey, text, time: timeStr });
        this._entryMode = 'task';
        this._refreshAll();
    }

    async _confirmExactReminder() {
        const text = (this._taskEntry?.get_text() || '').trim();
        const time = (this._timeEntry?.get_text() || '').trim();
        if (!text || !/^\d{1,2}:\d{2}$/.test(time)) return;
        const [h, m] = time.split(':').map(Number);
        if (h < 0 || h > 23 || m < 0 || m > 59) return;
        const hhmm = `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`;
        await this._bridge.call('add_reminder', { dateKey: this._selectedKey, text, time: hhmm });
        this._entryMode = 'task';
        this._refreshAll();
    }

    // ── TAB 2: Habits, Streaks & Productivity ──

    _renderHabitsTab() {
        this._bodyBox.destroy_all_children();
        this._bodyBox.add_child(this._buildCalendarWidget('habits'));
        this._bodyBox.add_child(new St.Widget({ style_class: 'taskshaper-separator' }));

        const wrap = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-section', x_expand: true });
        const past = isPastDate(this._selectedKey);

        // Streaks header
        const sHead = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-streaks-header', x_expand: true });
        sHead.add_child(new St.Label({ text: 'Streaks', style_class: 'taskshaper-section-title', x_expand: true }));
        if (!past) {
            const addStreakBtn = new St.Button({ label: '+', style_class: 'taskshaper-small-btn', reactive: true });
            addStreakBtn.connect('clicked', () => {
                this._streakDialogOpen = !this._streakDialogOpen;
                this._renderHabitsTab();
            });
            sHead.add_child(addStreakBtn);
        }
        wrap.add_child(sHead);

        if (this._streakDialogOpen && !past) {
            const dlg = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-inline-card' });
            const nEntry = new St.Entry({ hint_text: 'Streak name…', style_class: 'taskshaper-entry', can_focus: true });
            const scEntry = new St.Entry({ hint_text: 'Impact score (e.g. 3)…', style_class: 'taskshaper-entry', can_focus: true });
            const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-btn-row' });
            const saveBtn = new St.Button({ label: 'Add Streak', style_class: 'taskshaper-primary-btn', x_expand: true, reactive: true });
            saveBtn.connect('clicked', async () => {
                const name = nEntry.get_text().trim();
                const score = parseInt(scEntry.get_text().trim(), 10) || 3;
                if (name) {
                    await this._bridge.call('add_streak', { name, score });
                    this._streakDialogOpen = false;
                    this._refreshAll();
                }
            });
            const cancelBtn = new St.Button({ label: 'Cancel', style_class: 'taskshaper-secondary-btn', x_expand: true, reactive: true });
            cancelBtn.connect('clicked', () => { this._streakDialogOpen = false; this._renderHabitsTab(); });
            row.add_child(saveBtn);
            row.add_child(cancelBtn);
            dlg.add_child(nEntry);
            dlg.add_child(scEntry);
            dlg.add_child(row);
            wrap.add_child(dlg);
        }

        const streaks = this._snapshot?.streaks || [];
        for (const s of streaks) {
            const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-streak-row', x_expand: true });
            const cb = new St.Button({
                label: s.isChecked ? '☑' : '☐',
                style_class: s.isChecked ? 'taskshaper-streak-cb taskshaper-streak-cb-on' : 'taskshaper-streak-cb',
                reactive: !past,
            });
            if (!past) {
                cb.connect('clicked', async () => {
                    await this._bridge.call('toggle_streak', { streakId: s.id, dateKey: this._selectedKey });
                    this._refreshAll();
                });
            }
            row.add_child(cb);
            row.add_child(new St.Label({ text: `${s.name} (${s.score})`, style_class: 'taskshaper-streak-name', x_expand: true }));
            row.add_child(new St.Label({ text: formatFireEmojis(s.streakCount), style_class: 'taskshaper-streak-fire' }));
            wrap.add_child(row);
        }

        wrap.add_child(new St.Widget({ style_class: 'taskshaper-separator' }));

        // Logged habit entries (Protected: delete from Preferences only, matching Android!)
        const entries = this._snapshot?.productivityEntries || [];
        wrap.add_child(new St.Label({ text: `Logged Habits (${entries.length})`, style_class: 'taskshaper-section-title' }));
        const scroll = new St.ScrollView({
            style_class: 'taskshaper-habit-scroll',
            hscrollbar_policy: St.PolicyType.NEVER,
            vscrollbar_policy: St.PolicyType.AUTOMATIC,
            x_expand: true,
        });
        const eBox = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, x_expand: true });
        setScrollChild(scroll, eBox);

        if (entries.length === 0) {
            eBox.add_child(new St.Label({ text: 'No habit logs for this day.', style_class: 'taskshaper-empty-label' }));
        } else {
            for (const e of entries) {
                const erow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-task-row', x_expand: true });
                erow.add_child(new St.Label({ text: e.title, style_class: 'taskshaper-task-label', x_expand: true }));
                const sanTxt = e.sanity === 1 ? 'Good' : e.sanity === 2 ? 'Bad' : 'Neutral';
                const sanCls = e.sanity === 1 ? 'sanity-good' : e.sanity === 2 ? 'sanity-bad' : 'sanity-neutral';
                erow.add_child(new St.Label({ text: sanTxt, style_class: `taskshaper-sanity-badge ${sanCls}` }));
                erow.add_child(new St.Label({ text: `★${e.score}`, style_class: 'taskshaper-score-badge' }));
                eBox.add_child(erow);
            }
        }
        wrap.add_child(scroll);

        // 3-Step Habit Logger (Title -> Bad/Neutral/Good -> 1..5)
        if (!past) {
            const logger = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-entry-box' });
            if (this._prodStep === 0) {
                logger.add_child(new St.Label({ text: 'Step 1: Enter habit / activity', style_class: 'taskshaper-state-label' }));
                this._habitEntry = new St.Entry({ hint_text: 'Habit title…', style_class: 'taskshaper-entry', can_focus: true, x_expand: true });
                this._habitEntry.clutter_text.connect('activate', () => {
                    const t = this._habitEntry.get_text().trim();
                    if (t) {
                        this._prodTitle = t;
                        this._prodStep = 1;
                        this._renderHabitsTab();
                    }
                });
                logger.add_child(this._habitEntry);
            } else if (this._prodStep === 1) {
                logger.add_child(new St.Label({ text: `Step 2: Select type for "${this._prodTitle}"`, style_class: 'taskshaper-state-label' }));
                // Arranged strictly as Bad, Neutral, Good (matches Android v1.1.8+)
                const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-btn-row', x_expand: true });
                for (const opt of [
                    { label: '😞 Bad', value: 2, cls: 'sanity-btn-bad' },
                    { label: '😐 Neutral', value: 3, cls: 'sanity-btn-neutral' },
                    { label: '😊 Good', value: 1, cls: 'sanity-btn-good' },
                ]) {
                    const b = new St.Button({ label: opt.label, style_class: `taskshaper-sanity-btn ${opt.cls}`, x_expand: true, reactive: true });
                    b.connect('clicked', () => {
                        this._prodSanity = opt.value;
                        this._prodStep = 2;
                        this._renderHabitsTab();
                    });
                    row.add_child(b);
                }
                logger.add_child(row);
            } else {
                logger.add_child(new St.Label({ text: 'Step 3: Impact score (1–5)', style_class: 'taskshaper-state-label' }));
                const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-btn-row', x_expand: true });
                for (let s = 1; s <= 5; s++) {
                    const scoreVal = s;
                    const b = new St.Button({ label: `★${scoreVal}`, style_class: 'taskshaper-score-btn', x_expand: true, reactive: true });
                    b.connect('clicked', async () => {
                        await this._bridge.call('add_productivity_entry', {
                            dateKey: this._selectedKey,
                            title: this._prodTitle,
                            sanity: this._prodSanity,
                            score: scoreVal,
                        });
                        this._prodStep = 0;
                        this._prodTitle = '';
                        this._refreshAll();
                    });
                    row.add_child(b);
                }
                logger.add_child(row);
            }
            wrap.add_child(logger);
        }

        const dayMetric = this._snapshot?.dayMetric ?? 0;
        wrap.add_child(new St.Label({
            text: `Day Metric: ${dayMetric >= 0 ? '+' : ''}${dayMetric.toFixed(2)}`,
            style_class: 'taskshaper-metric-label',
            x_align: Clutter.ActorAlign.CENTER,
        }));
        this._bodyBox.add_child(wrap);
    }

    // ── TAB 3: P2P Wi-Fi Sync ──

    _renderSyncTab() {
        this._bodyBox.destroy_all_children();
        const wrap = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-section', x_expand: true });
        const st = this._syncStatus;

        // Device Summary Card
        const infoCard = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-inline-card', x_expand: true });
        infoCard.add_child(new St.Label({
            text: st?.isOnline ? '🟢 Wi-Fi P2P Ready' : '⚪ Offline (Waiting for Wi-Fi)',
            style_class: 'taskshaper-section-title',
        }));
        infoCard.add_child(new St.Label({
            text: st?.statusMessage || 'Starting sync engine...',
            style_class: 'taskshaper-muted-label',
        }));
        if (st) {
            infoCard.add_child(new St.Label({
                text: `Host IP: ${st.localIp}:${st.tcpPort} • ID: ${st.localNodeId.slice(0, 8)}`,
                style_class: 'taskshaper-muted-label',
            }));
            infoCard.add_child(new St.Label({
                text: `State Digest: ${(st.digest || '').slice(0, 12)}…`,
                style_class: 'taskshaper-muted-label',
            }));
        }
        const scanBtn = new St.Button({
            label: st?.isSyncing ? 'Syncing…' : 'Scan Wi-Fi & Sync Now',
            style_class: 'taskshaper-primary-btn',
            reactive: !st?.isSyncing,
            x_expand: true,
        });
        scanBtn.connect('clicked', async () => {
            await this._bridge.call('scan_and_sync');
            this._refreshSyncStatus();
        });
        infoCard.add_child(scanBtn);
        wrap.add_child(infoCard);

        // Pending Pairing Verification Card (6-digit SAS code)
        if (st?.pendingPairing) {
            const p = st.pendingPairing;
            const pairCard = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, style_class: 'taskshaper-pairing-card', x_expand: true });
            pairCard.add_child(new St.Label({
                text: p.isIncoming ? `🔗 Allow "${p.peerName}" to pair?` : `🔐 Verify Code with "${p.peerName}"`,
                style_class: 'taskshaper-section-title',
            }));
            pairCard.add_child(new St.Label({
                text: `Code: ${p.sasCode.slice(0, 3)} ${p.sasCode.slice(3)}`,
                style_class: 'taskshaper-sas-code',
                x_align: Clutter.ActorAlign.CENTER,
            }));
            const btnRow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-btn-row' });
            const allowBtn = new St.Button({ label: 'Allow & Pair', style_class: 'taskshaper-primary-btn', x_expand: true, reactive: true });
            allowBtn.connect('clicked', async () => {
                await this._bridge.call('respond_pairing', { approved: true });
                this._refreshSyncStatus();
            });
            const denyBtn = new St.Button({ label: 'Reject', style_class: 'taskshaper-danger-btn', x_expand: true, reactive: true });
            denyBtn.connect('clicked', async () => {
                await this._bridge.call('respond_pairing', { approved: false });
                this._refreshSyncStatus();
            });
            btnRow.add_child(allowBtn);
            btnRow.add_child(denyBtn);
            pairCard.add_child(btnRow);
            wrap.add_child(pairCard);
        }

        // Discovered Unpaired Devices
        const unknownPeers = (st?.discoveredPeers || []).filter(d => !d.isPaired);
        if (unknownPeers.length > 0) {
            wrap.add_child(new St.Label({ text: 'Nearby Devices Found on Wi-Fi', style_class: 'taskshaper-section-title' }));
            for (const d of unknownPeers) {
                const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-task-row', x_expand: true });
                const col = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, x_expand: true });
                col.add_child(new St.Label({ text: d.deviceName, style_class: 'taskshaper-task-label' }));
                col.add_child(new St.Label({ text: `${d.platform.toUpperCase()} • ${d.host}:${d.port}`, style_class: 'taskshaper-muted-label' }));
                row.add_child(col);
                const connBtn = new St.Button({ label: 'Connect', style_class: 'taskshaper-small-btn', reactive: true });
                connBtn.connect('clicked', async () => {
                    await this._bridge.call('initiate_pairing', { host: d.host, port: d.port });
                    this._refreshSyncStatus();
                });
                const ignBtn = new St.Button({ label: 'Ignore', style_class: 'taskshaper-secondary-btn', reactive: true });
                ignBtn.connect('clicked', async () => {
                    await this._bridge.call('ignore_discovered', { nodeId: d.nodeId });
                    this._refreshSyncStatus();
                });
                row.add_child(connBtn);
                row.add_child(ignBtn);
                wrap.add_child(row);
            }
        }

        // Trusted Paired Devices
        const paired = st?.pairedPeers || [];
        wrap.add_child(new St.Label({ text: `Trusted Paired Devices (${paired.length})`, style_class: 'taskshaper-section-title' }));
        if (paired.length === 0) {
            wrap.add_child(new St.Label({
                text: 'No paired devices yet. Connect Android & PC to the same Wi-Fi to pair once.',
                style_class: 'taskshaper-empty-label',
            }));
        } else {
            for (const p of paired) {
                const row = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-task-row', x_expand: true });
                const col = new St.BoxLayout({ orientation: Clutter.Orientation.VERTICAL, x_expand: true });
                col.add_child(new St.Label({ text: p.peerName, style_class: 'taskshaper-task-label' }));
                col.add_child(new St.Label({
                    text: `${p.lastHost || 'pending'}:${p.lastPort} • ${p.autoSyncEnabled ? 'Auto-Sync ON' : 'Paused'}`,
                    style_class: 'taskshaper-muted-label',
                }));
                row.add_child(col);
                const syncNow = new St.Button({ label: 'Sync', style_class: 'taskshaper-small-btn', reactive: true });
                syncNow.connect('clicked', async () => {
                    await this._bridge.call('sync_peer_now', { peerId: p.peerId });
                    this._refreshSyncStatus();
                });
                row.add_child(syncNow);
                wrap.add_child(row);
            }
        }

        // Manual IP:Port Fallback
        wrap.add_child(new St.Label({ text: 'Connect / Pair by IP (Manual)', style_class: 'taskshaper-section-title' }));
        const ipRow = new St.BoxLayout({ orientation: Clutter.Orientation.HORIZONTAL, style_class: 'taskshaper-btn-row', x_expand: true });
        const ipEntry = new St.Entry({ hint_text: 'Phone IP (e.g. 192.168.1.25)', style_class: 'taskshaper-entry', can_focus: true, x_expand: true });
        const portEntry = new St.Entry({ text: '47822', style_class: 'taskshaper-time-entry', can_focus: true });
        const pairBtn = new St.Button({ label: 'Pair', style_class: 'taskshaper-primary-btn', reactive: true });
        pairBtn.connect('clicked', async () => {
            const host = ipEntry.get_text().trim();
            const port = parseInt(portEntry.get_text().trim(), 10) || DEFAULT_TCP_PORT;
            if (host) {
                await this._bridge.call('initiate_pairing', { host, port });
                this._refreshSyncStatus();
            }
        });
        ipRow.add_child(ipEntry);
        ipRow.add_child(portEntry);
        ipRow.add_child(pairBtn);
        wrap.add_child(ipRow);

        this._bodyBox.add_child(wrap);
    }
});

// ─── Extension Entry Point ───────────────────────────────────────────────────

export default class TaskShaperExtension extends Extension {
    enable() {
        GLib.mkdir_with_parents(DATA_DIR, 0o755);
        this._cancellable = new Gio.Cancellable();
        this._bridge = new DaemonBridge(this.path, this._cancellable);
        this._bridge.start();

        this._reminderDaemon = new ReminderDaemon(this._bridge, () => this._indicator?._refreshAll());
        this._reminderDaemon.enable();

        this._indicator = new TaskShaperIndicator(this._bridge, this._reminderDaemon, this);
        Main.panel.addToStatusArea('taskshaper-indicator', this._indicator);
    }

    disable() {
        if (this._indicator) {
            this._indicator.destroy();
            this._indicator = null;
        }
        if (this._reminderDaemon) {
            this._reminderDaemon.disable();
            this._reminderDaemon = null;
        }
        if (this._cancellable) {
            this._cancellable.cancel();
            this._cancellable = null;
        }
        if (this._bridge) {
            this._bridge.destroy();
            this._bridge = null;
        }
    }
}
