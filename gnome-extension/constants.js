/**
 * TaskShaper — Shared Constants (safe in both gnome-shell and prefs GJS processes)
 */
import GLib from 'gi://GLib';

export const UUID = 'taskshaper@utkarsh-brainstorm.github.io';
export const DATA_DIR = GLib.build_filenamev([
    GLib.get_user_data_dir(),
    'taskshaper-utkarsh-brainstorm.github.io',
]);
export const DB_FILE = GLib.build_filenamev([DATA_DIR, 'taskshaper.db']);
export const SOCK_FILE = GLib.build_filenamev([DATA_DIR, 'daemon.sock']);
export const DEFAULT_TCP_PORT = 47822;
export const DISCOVERY_UDP_PORT = 47821;
