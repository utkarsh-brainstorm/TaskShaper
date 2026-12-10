/**
 * TaskShaper — GNOME Shell Extension Preferences
 * UUID: taskshaper@utkarsh-brainstorm.github.io
 *
 * Manages Sync settings, Paired Devices, Protected Habits & Streaks, JSON I/O, and Data Reset.
 */

import Adw from 'gi://Adw';
import Gtk from 'gi://Gtk';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import { DATA_DIR, DB_FILE, UUID } from './constants.js';
import { ExtensionPreferences } from 'resource:///org/gnome/Shell/Extensions/js/extensions/prefs.js';

export default class TaskShaperPrefs extends ExtensionPreferences {

    _rpc(method, params = {}) {
        const daemonScript = GLib.build_filenamev([this.path, 'taskshaper_sync_daemon.py']);
        const payload = JSON.stringify({ id: 1, method, params });
        return new Promise((resolve, reject) => {
            try {
                const proc = Gio.Subprocess.new(
                    ['python3', daemonScript, '--data-dir', DATA_DIR, '--oneshot', payload],
                    Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_PIPE
                );
                proc.communicate_utf8_async(null, null, (_p, res) => {
                    try {
                        const [, stdout, stderr] = proc.communicate_utf8_finish(res);
                        if (!stdout) {
                            reject(new Error(stderr || 'Empty RPC response'));
                            return;
                        }
                        const parsed = JSON.parse(stdout.trim());
                        if (parsed.result?.error) reject(new Error(parsed.result.error));
                        else resolve(parsed.result);
                    } catch (e) {
                        reject(e);
                    }
                });
            } catch (e) {
                reject(e);
            }
        });
    }

    fillPreferencesWindow(window) {
        window.set_default_size(560, 620);

        const syncPage = new Adw.PreferencesPage({ title: 'Sync & Data', icon_name: 'emblem-synchronizing-symbolic' });
        const habitsPage = new Adw.PreferencesPage({ title: 'Habits & Streaks', icon_name: 'starred-symbolic' });
        window.add(syncPage);
        window.add(habitsPage);

        // ─── Page 1: Device & P2P Sync ─────────────────────────────────────
        const deviceGroup = new Adw.PreferencesGroup({
            title: 'P2P Wi-Fi Synchronization',
            description: 'Zero-server encrypted SQLite sync with TaskShaper Android.',
        });
        syncPage.add(deviceGroup);

        const nameRow = new Adw.EntryRow({ title: 'Device Name' });
        const applyNameBtn = new Gtk.Button({ label: 'Save', valign: Gtk.Align.CENTER });
        applyNameBtn.connect('clicked', async () => {
            await this._rpc('set_device_name', { name: nameRow.get_text() });
        });
        nameRow.add_suffix(applyNameBtn);
        deviceGroup.add(nameRow);

        const peersGroup = new Adw.PreferencesGroup({ title: 'Trusted Paired Devices' });
        syncPage.add(peersGroup);

        const peerRows = [];
        const populateSync = async () => {
            for (const r of peerRows) peersGroup.remove(r);
            peerRows.length = 0;

            try {
                const status = await this._rpc('get_sync_status');
                nameRow.set_text(status.localDeviceName || 'Linux GNOME');
                const peers = status.pairedPeers || [];
                if (peers.length === 0) {
                    const empty = new Adw.ActionRow({
                        title: 'No paired devices',
                        subtitle: 'Open the TaskShaper top-panel popup → Sync tab while on Wi-Fi to pair.',
                    });
                    peersGroup.add(empty);
                    peerRows.push(empty);
                } else {
                    for (const p of peers) {
                        const row = new Adw.ActionRow({
                            title: p.peerName,
                            subtitle: `${p.platform.toUpperCase()} • ${p.lastHost || 'pending'}:${p.lastPort}`,
                        });
                        const autoSwitch = new Gtk.Switch({
                            active: Boolean(p.autoSyncEnabled),
                            valign: Gtk.Align.CENTER,
                            tooltip_text: 'Auto-sync on Wi-Fi',
                        });
                        autoSwitch.connect('notify::active', async () => {
                            await this._rpc('set_peer_auto_sync', { peerId: p.peerId, enabled: autoSwitch.active });
                        });
                        const unpairBtn = new Gtk.Button({
                            icon_name: 'edit-delete-symbolic',
                            valign: Gtk.Align.CENTER,
                            css_classes: ['destructive-action'],
                            tooltip_text: 'Unpair device',
                        });
                        unpairBtn.connect('clicked', () => {
                            const dlg = new Adw.AlertDialog({
                                heading: `Unpair "${p.peerName}"?`,
                                body: 'This device will no longer auto-sync with TaskShaper.',
                            });
                            dlg.add_response('cancel', 'Cancel');
                            dlg.add_response('unpair', 'Unpair');
                            dlg.set_response_appearance('unpair', Adw.ResponseAppearance.DESTRUCTIVE);
                            dlg.connect('response', async (_d, resp) => {
                                if (resp === 'unpair') {
                                    await this._rpc('delete_peer', { peerId: p.peerId });
                                    populateSync();
                                }
                            });
                            dlg.present(window);
                        });
                        row.add_suffix(autoSwitch);
                        row.add_suffix(unpairBtn);
                        peersGroup.add(row);
                        peerRows.push(row);
                    }
                }
            } catch (e) {
                console.error('[TaskShaper Prefs] Sync status error', e);
            }
        };

        // ─── Storage & JSON I/O ────────────────────────────────────────────
        const dataGroup = new Adw.PreferencesGroup({
            title: 'SQLite Database & Backup',
            description: 'Compatible with Android TaskShaper unified JSON backups.',
        });
        syncPage.add(dataGroup);

        const pathRow = new Adw.ActionRow({ title: 'SQLite Database', subtitle: DB_FILE, activatable: false });
        const openBtn = new Gtk.Button({ icon_name: 'folder-open-symbolic', valign: Gtk.Align.CENTER });
        openBtn.connect('clicked', () => {
            const parent = Gio.File.new_for_path(DB_FILE).get_parent();
            if (parent) Gio.AppInfo.launch_default_for_uri(parent.get_uri(), null);
        });
        pathRow.add_suffix(openBtn);
        dataGroup.add(pathRow);

        const exportRow = new Adw.ActionRow({
            title: 'Export Unified JSON Backup',
            subtitle: 'Saves TaskShaper_Desktop_Backup.json in your data folder.',
        });
        const exportBtn = new Gtk.Button({ label: 'Export', valign: Gtk.Align.CENTER });
        exportBtn.connect('clicked', async () => {
            const res = await this._rpc('export_json');
            const outPath = GLib.build_filenamev([DATA_DIR, 'TaskShaper_Desktop_Backup.json']);
            Gio.File.new_for_path(outPath).replace_contents(
                res.json, null, false, Gio.FileCreateFlags.REPLACE_DESTINATION, null
            );
            const dlg = new Adw.AlertDialog({
                heading: 'Export Complete',
                body: `Saved backup to:\n${outPath}`,
            });
            dlg.add_response('ok', 'OK');
            dlg.present(window);
        });
        exportRow.add_suffix(exportBtn);
        dataGroup.add(exportRow);

        // ─── Danger Zone ───────────────────────────────────────────────────
        const dangerGroup = new Adw.PreferencesGroup({ title: 'Danger Zone' });
        syncPage.add(dangerGroup);

        const clearRow = new Adw.ActionRow({
            title: 'Clear all tasks, reminders & habits',
            subtitle: 'Cannot be undone. Replicated deletions also propagate to paired devices.',
        });
        const clearBtn = new Gtk.Button({ label: 'Clear All', valign: Gtk.Align.CENTER, css_classes: ['destructive-action'] });
        clearBtn.connect('clicked', () => {
            const dlg = new Adw.AlertDialog({
                heading: 'Clear All TaskShaper Data?',
                body: 'Permanently removes all tasks, reminders, streaks, and habit logs.',
            });
            dlg.add_response('cancel', 'Cancel');
            dlg.add_response('delete', 'Delete Everything');
            dlg.set_response_appearance('delete', Adw.ResponseAppearance.DESTRUCTIVE);
            dlg.connect('response', async (_d, resp) => {
                if (resp === 'delete') {
                    await this._rpc('clear_all_data');
                }
            });
            dlg.present(window);
        });
        clearRow.add_suffix(clearBtn);
        dangerGroup.add(clearRow);

        // ─── Page 2: Protected Habits & Streaks Management ─────────────────
        const streaksGroup = new Adw.PreferencesGroup({
            title: 'Habit Streaks (Protected)',
            description: 'Streaks cannot be deleted accidentally from the top panel popup.',
        });
        const entriesGroup = new Adw.PreferencesGroup({
            title: 'Logged Habit Entries (Protected)',
            description: 'Recent habit entries logged across days.',
        });
        habitsPage.add(streaksGroup);
        habitsPage.add(entriesGroup);

        const habitRows = [];
        const populateHabits = async () => {
            for (const r of habitRows) {
                try { streaksGroup.remove(r); } catch (_) {}
                try { entriesGroup.remove(r); } catch (_) {}
            }
            habitRows.length = 0;

            const today = new Date().toISOString().slice(0, 10);
            const [y, m] = today.split('-').map(Number);
            const snap = await this._rpc('get_state', { dateKey: today, year: y, month: m });

            for (const s of (snap.allStreaks || [])) {
                const row = new Adw.ActionRow({ title: s.name, subtitle: `Score: ${s.score}` });
                const delBtn = new Gtk.Button({ icon_name: 'edit-delete-symbolic', valign: Gtk.Align.CENTER, css_classes: ['destructive-action'] });
                delBtn.connect('clicked', () => {
                    const dlg = new Adw.AlertDialog({
                        heading: `Delete Streak "${s.name}"?`,
                        body: 'All history for this streak will be deleted.',
                    });
                    dlg.add_response('cancel', 'Cancel');
                    dlg.add_response('del', 'Delete');
                    dlg.set_response_appearance('del', Adw.ResponseAppearance.DESTRUCTIVE);
                    dlg.connect('response', async (_d, resp) => {
                        if (resp === 'del') {
                            await this._rpc('delete_streak', { id: s.id });
                            populateHabits();
                        }
                    });
                    dlg.present(window);
                });
                row.add_suffix(delBtn);
                streaksGroup.add(row);
                habitRows.push(row);
            }

            for (const e of (snap.allEntries || [])) {
                const san = e.sanity === 1 ? 'Good' : e.sanity === 2 ? 'Bad' : 'Neutral';
                const row = new Adw.ActionRow({ title: e.title, subtitle: `${e.dateKey} • ${san} ★${e.score}` });
                const delBtn = new Gtk.Button({ icon_name: 'edit-delete-symbolic', valign: Gtk.Align.CENTER, css_classes: ['destructive-action'] });
                delBtn.connect('clicked', () => {
                    const dlg = new Adw.AlertDialog({
                        heading: `Delete Habit Entry "${e.title}"?`,
                        body: `Logged on ${e.dateKey}. Daily score will be recalculated.`,
                    });
                    dlg.add_response('cancel', 'Cancel');
                    dlg.add_response('del', 'Delete');
                    dlg.set_response_appearance('del', Adw.ResponseAppearance.DESTRUCTIVE);
                    dlg.connect('response', async (_d, resp) => {
                        if (resp === 'del') {
                            await this._rpc('delete_productivity_entry', { id: e.id });
                            populateHabits();
                        }
                    });
                    dlg.present(window);
                });
                row.add_suffix(delBtn);
                entriesGroup.add(row);
                habitRows.push(row);
            }
        };

        const aboutGroup = new Adw.PreferencesGroup({ title: 'About' });
        aboutGroup.add(new Adw.ActionRow({ title: 'Extension UUID', subtitle: UUID }));
        aboutGroup.add(new Adw.ActionRow({ title: 'Sync Schema Version', subtitle: 'SQLite v3 (CDC Triggers + HLC + ChaCha20-Poly1305)' }));
        syncPage.add(aboutGroup);

        populateSync();
        populateHabits();
    }
}
