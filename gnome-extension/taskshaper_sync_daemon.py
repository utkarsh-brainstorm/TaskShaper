#!/usr/bin/env python3
"""
TaskShaper P2P Wi-Fi Sync Daemon & SQLite JSON-RPC Bridge for GNOME Shell Extension.

Features:
- Speaks exact wire protocol v1 with Android WifiSyncManager.kt:
  - UDP discovery beacons on port 47821
  - TCP pairing (2048-bit DH + 6-digit SAS verification) & encrypted sync on port 47822
  - Mutual HMAC-SHA256 challenge-response + RFC 8439 ChaCha20-Poly1305 AEAD frames
  - Strict rejection of any unpaired/unauthorized device
- Wi-Fi reactive connectivity monitor: activates P2P discovery/sync when Wi-Fi/LAN connects
  and tears down network listeners when offline.
- Exposes JSON-RPC over stdin/stdout (for GNOME Shell extension.js) and a 0600 Unix domain
  socket (for GNOME Preferences prefs.js).
"""

import argparse
import json
import os
import secrets
import socket
import struct
import sys
import threading
import time
import urllib.parse
from typing import Any, Dict, List, Optional, Tuple

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

from sqlite_sync_engine import SCHEMA_VERSION, SqliteSyncEngine
import sync_crypto

PROTOCOL_VERSION = 1
DEFAULT_TCP_PORT = 47822
DISCOVERY_UDP_PORT = 47821
MAX_FRAME_BYTES = 16 * 1024 * 1024
DISCOVERY_MAGIC = "TASKSHAPER_DISCOVERY_V1"
PROTOCOL_AAD = b"TASKSHAPER_SYNC_V1"


def write_frame(sock: socket.socket, payload: bytes) -> None:
    sock.sendall(struct.pack(">I", len(payload)) + payload)


def read_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError("Socket closed prematurely")
        buf.extend(chunk)
    return bytes(buf)


def read_frame(sock: socket.socket) -> bytes:
    header = read_exact(sock, 4)
    length = struct.unpack(">I", header)[0]
    if length <= 0 or length > MAX_FRAME_BYTES:
        raise ValueError(f"Invalid frame length: {length}")
    return read_exact(sock, length)


def get_local_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
    except Exception:
        pass
    try:
        ip = socket.gethostbyname(socket.gethostname())
        if ip and not ip.startswith("127."):
            return ip
    except Exception:
        pass
    return "127.0.0.1"


def has_active_lan_interface() -> bool:
    ip = get_local_lan_ip()
    return ip != "127.0.0.1"


def get_default_gateway_ips(route_text: Optional[str] = None) -> List[str]:
    gateways: List[str] = []
    try:
        if route_text is None:
            with open("/proc/net/route", "r", encoding="utf-8") as f:
                route_text = f.read()
        for line in route_text.splitlines()[1:]:
            parts = line.strip().split()
            if len(parts) < 4:
                continue
            gw_hex = parts[2]
            flags = int(parts[3], 16)
            # RTF_UP (0x1) | RTF_GATEWAY (0x2)
            if (flags & 0x3) == 0x3 and gw_hex != "00000000":
                gw_ip = socket.inet_ntoa(struct.pack("=I", int(gw_hex, 16)))
                if gw_ip != "0.0.0.0" and not gw_ip.startswith("127.") and gw_ip not in gateways:
                    gateways.append(gw_ip)
    except Exception:
        pass
    return gateways


class SyncDaemon:
    def __init__(self, data_dir: str, tcp_port: int = DEFAULT_TCP_PORT, enable_network: bool = True):
        self.data_dir = os.path.abspath(data_dir)
        os.makedirs(self.data_dir, exist_ok=True)
        self.db_path = os.path.join(self.data_dir, "taskshaper.db")
        self.sock_path = os.path.join(self.data_dir, "daemon.sock")

        self.engine = SqliteSyncEngine(self.db_path)
        self.engine.migrate_legacy_gnome_extensions_if_empty()

        self.tcp_port = tcp_port
        self.enable_network = enable_network
        self.stop_event = threading.Event()
        self.sync_lock = threading.Lock()
        self.stdout_lock = threading.Lock()

        self.is_online = False
        self.is_syncing = False
        self.status_message = "Idle (waiting for Wi-Fi)"
        self.discovered_peers: Dict[str, Dict[str, Any]] = {}
        self.ignored_peers: set = set()
        self.auto_sync_cooldown: Dict[str, float] = {}
        self.unicast_reply_cooldown: Dict[str, float] = {}

        # Pairing coordination
        self.pending_pairing: Optional[Dict[str, Any]] = None
        self.pairing_decision_event: Optional[threading.Event] = None
        self.pairing_approved: bool = False

        self.tcp_server: Optional[socket.socket] = None
        self.udp_sock: Optional[socket.socket] = None
        self.unix_server: Optional[socket.socket] = None
        self.net_threads_started = False

    def emit_event(self, event_name: str, payload: Dict[str, Any]) -> None:
        line = json.dumps({"event": event_name, "payload": payload}) + "\n"
        with self.stdout_lock:
            try:
                sys.stdout.write(line)
                sys.stdout.flush()
            except Exception:
                pass

    def start(self) -> None:
        if self.enable_network:
            threading.Thread(target=self._unix_rpc_loop, daemon=True).start()
            threading.Thread(target=self._wifi_watch_loop, daemon=True).start()

    def stop(self) -> None:
        self.stop_event.set()
        self._stop_network_transports()
        if self.unix_server:
            try:
                self.unix_server.close()
            except Exception:
                pass
        if os.path.exists(self.sock_path):
            try:
                os.unlink(self.sock_path)
            except Exception:
                pass

    # ── Network Lifecycle (Wi-Fi Triggered) ──

    def _wifi_watch_loop(self) -> None:
        prev_online = False
        while not self.stop_event.is_set():
            now_online = has_active_lan_interface()
            if now_online and not prev_online:
                self._on_network_connected()
            elif not now_online and prev_online:
                self._on_network_disconnected()
            prev_online = now_online
            self.stop_event.wait(5.0)

    def _on_network_connected(self) -> None:
        self.is_online = True
        self.status_message = "Wi-Fi connected • Discovering peers..."
        self._start_network_transports()
        self.emit_event("sync_status", self.get_sync_status())
        threading.Thread(target=self._discovery_burst, daemon=True).start()
        threading.Thread(target=self._auto_sync_known_peers, kwargs={"bypass_cooldown": False}, daemon=True).start()

    def _on_network_disconnected(self) -> None:
        self.is_online = False
        self.status_message = "Offline (Wi-Fi disconnected)"
        self.discovered_peers.clear()
        self._stop_network_transports()
        self.emit_event("sync_status", self.get_sync_status())

    def _start_network_transports(self) -> None:
        if self.tcp_server is None:
            try:
                srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                try:
                    srv.bind(("0.0.0.0", self.tcp_port))
                except OSError:
                    srv.bind(("0.0.0.0", 0))
                self.tcp_port = srv.getsockname()[1]
                srv.listen(8)
                srv.settimeout(1.0)
                self.tcp_server = srv
                threading.Thread(target=self._tcp_accept_loop, args=(srv,), daemon=True).start()
            except Exception as e:
                self.status_message = f"TCP listen error: {e}"

        if self.udp_sock is None:
            try:
                udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                udp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                udp.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                udp.bind(("0.0.0.0", DISCOVERY_UDP_PORT))
                udp.settimeout(1.0)
                self.udp_sock = udp
                threading.Thread(target=self._udp_listen_loop, args=(udp,), daemon=True).start()
            except Exception:
                # Port might be held if another instance is closing; non-fatal
                pass

    def _stop_network_transports(self) -> None:
        if self.tcp_server:
            try:
                self.tcp_server.close()
            except Exception:
                pass
            self.tcp_server = None
        if self.udp_sock:
            try:
                self.udp_sock.close()
            except Exception:
                pass
            self.udp_sock = None

    def _tcp_accept_loop(self, srv: socket.socket) -> None:
        while not self.stop_event.is_set() and self.tcp_server is srv:
            try:
                client, addr = srv.accept()
                threading.Thread(target=self._handle_incoming_tcp, args=(client, addr), daemon=True).start()
            except socket.timeout:
                continue
            except OSError:
                break

    def _udp_listen_loop(self, udp: socket.socket) -> None:
        while not self.stop_event.is_set() and self.udp_sock is udp:
            try:
                data, addr = udp.recvfrom(4096)
                self._handle_discovery_beacon(data.decode("utf-8", errors="ignore"), addr[0])
            except socket.timeout:
                continue
            except OSError:
                break

    def _discovery_burst(self) -> None:
        for _ in range(5):
            if self.stop_event.is_set() or not self.is_online:
                return
            self._broadcast_beacon()
            self.stop_event.wait(3.5)

    def _broadcast_beacon(self) -> None:
        local = self.engine.get_local_node_info()
        beacon = json.dumps({
            "magic": DISCOVERY_MAGIC,
            "nodeId": local["nodeId"],
            "deviceName": local["deviceName"],
            "platform": "gnome",
            "tcpPort": self.tcp_port,
            "schemaVersion": SCHEMA_VERSION,
            "protocolVersion": PROTOCOL_VERSION,
        }).encode("utf-8")

        targets = {"255.255.255.255"}
        ip = get_local_lan_ip()
        if ip != "127.0.0.1" and "." in ip:
            parts = ip.split(".")
            if len(parts) == 4:
                targets.add(f"{parts[0]}.{parts[1]}.{parts[2]}.255")
        # Direct unicast to gateway IP (on Android mobile hotspot, gateway IS the phone!)
        for gw in get_default_gateway_ips():
            targets.add(gw)
        # Also unicast any previously paired peers' last known IPs
        for p in self.engine.get_all_peers():
            if p.get("lastHost"):
                targets.add(p["lastHost"])

        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as ds:
                ds.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                for target in targets:
                    try:
                        ds.sendto(beacon, (target, DISCOVERY_UDP_PORT))
                    except Exception:
                        pass
        except Exception:
            pass

    def _send_unicast_reply_beacon(self, target_ip: str) -> None:
        now = time.time()
        if now - self.unicast_reply_cooldown.get(target_ip, 0.0) < 4.0:
            return
        self.unicast_reply_cooldown[target_ip] = now
        try:
            local = self.engine.get_local_node_info()
            beacon = json.dumps({
                "magic": DISCOVERY_MAGIC,
                "nodeId": local["nodeId"],
                "deviceName": local["deviceName"],
                "platform": "gnome",
                "tcpPort": self.tcp_port,
                "schemaVersion": SCHEMA_VERSION,
                "protocolVersion": PROTOCOL_VERSION,
            }).encode("utf-8")
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as ds:
                ds.sendto(beacon, (target_ip, DISCOVERY_UDP_PORT))
        except Exception:
            pass

    def _handle_discovery_beacon(self, raw: str, sender_ip: str) -> None:
        try:
            obj = json.loads(raw)
        except Exception:
            return
        if obj.get("magic") != DISCOVERY_MAGIC:
            return
        remote_id = obj.get("nodeId", "")
        local = self.engine.get_local_node_info()
        if not remote_id or remote_id == local["nodeId"]:
            return

        self._send_unicast_reply_beacon(sender_ip)

        peer = self.engine.get_peer(remote_id)
        is_paired = peer is not None
        port = int(obj.get("tcpPort", DEFAULT_TCP_PORT))
        dev_name = obj.get("deviceName", "Android Device")
        platform = obj.get("platform", "android")

        self.discovered_peers[remote_id] = {
            "nodeId": remote_id,
            "deviceName": dev_name,
            "platform": platform,
            "host": sender_ip,
            "port": port,
            "schemaVersion": int(obj.get("schemaVersion", 0)),
            "isPaired": is_paired,
            "discoveredAtMs": int(time.time() * 1000),
        }

        if is_paired and peer["autoSyncEnabled"]:
            self.engine.update_peer_endpoint(remote_id, sender_ip, port)
            now = time.time()
            last = self.auto_sync_cooldown.get(remote_id, 0.0)
            if now - last >= 15.0:
                self.auto_sync_cooldown[remote_id] = now
                threading.Thread(
                    target=self.sync_with_peer, args=(remote_id, sender_ip, port), daemon=True
                ).start()
        elif not is_paired and remote_id not in self.ignored_peers:
            self.ignored_peers.add(remote_id)
            self.status_message = f"Found \"{dev_name}\" on Wi-Fi — review in Sync tab"
            self.emit_event("peer_discovered", self.discovered_peers[remote_id])

        self.emit_event("sync_status", self.get_sync_status())

    # ── TCP Pairing & Sync Protocol Handler ──

    def _handle_incoming_tcp(self, sock: socket.socket, addr: Tuple[str, int]) -> None:
        sock.settimeout(30.0)
        try:
            first = json.loads(read_frame(sock).decode("utf-8"))
            msg_type = first.get("type")
            if msg_type == "PAIR_INIT":
                self._handle_incoming_pairing(sock, addr[0], first)
            elif msg_type == "SYNC_HELLO":
                self._handle_incoming_sync(sock, addr[0], first)
            else:
                write_frame(sock, json.dumps({"type": "ERROR", "code": "UNKNOWN_TYPE"}).encode("utf-8"))
        except Exception as e:
            self.status_message = f"Incoming connection error: {e}"
        finally:
            try:
                sock.close()
            except Exception:
                pass

    def _handle_incoming_pairing(self, sock: socket.socket, remote_ip: str, init_msg: Dict[str, Any]) -> None:
        if init_msg.get("protocolVersion") != PROTOCOL_VERSION or init_msg.get("schemaVersion") != SCHEMA_VERSION:
            write_frame(
                sock,
                json.dumps({"type": "ERROR", "code": "SCHEMA_MISMATCH", "expectedSchema": SCHEMA_VERSION}).encode("utf-8"),
            )
            return

        peer_id = init_msg["nodeId"]
        peer_name = init_msg.get("deviceName", "TaskShaper Peer")
        platform = init_msg.get("platform", "android")
        remote_port = int(init_msg.get("listenPort", DEFAULT_TCP_PORT))
        dh_pub_i = init_msg["dhPubHex"]

        local = self.engine.get_local_node_info()
        dh_priv_r, dh_pub_r_bytes = sync_crypto.generate_dh_keypair()
        dh_pub_r = dh_pub_r_bytes.hex()
        dh_secret = sync_crypto.compute_dh_shared_secret(dh_priv_r, dh_pub_i)
        sas_code = sync_crypto.compute_pairing_sas_code(dh_secret, peer_id, local["nodeId"])
        candidate_secret = sync_crypto.derive_permanent_shared_secret(dh_secret, peer_id, local["nodeId"])

        write_frame(
            sock,
            json.dumps({
                "type": "PAIR_CHALLENGE",
                "protocolVersion": PROTOCOL_VERSION,
                "schemaVersion": SCHEMA_VERSION,
                "nodeId": local["nodeId"],
                "deviceName": local["deviceName"],
                "platform": "gnome",
                "dhPubHex": dh_pub_r,
            }).encode("utf-8"),
        )

        decision_event = threading.Event()
        self.pairing_decision_event = decision_event
        self.pairing_approved = False
        session_id = f"pair_{int(time.time() * 1000)}"
        self.pending_pairing = {
            "sessionId": session_id,
            "isIncoming": True,
            "peerId": peer_id,
            "peerName": peer_name,
            "platform": platform,
            "host": remote_ip,
            "port": remote_port,
            "sasCode": sas_code,
            "statusText": f"Allow \"{peer_name}\" to pair? Verify code {sas_code} matches.",
        }
        self.emit_event("pairing_request", self.pending_pairing)

        sock.settimeout(60.0)
        confirm_msg = json.loads(read_frame(sock).decode("utf-8"))
        if confirm_msg.get("type") != "PAIR_CONFIRM_I":
            self._clear_pairing(session_id)
            return

        expected_hmac_i = sync_crypto.hmac_sha256_hex(
            candidate_secret,
            f"PAIR_I|{peer_id}|{local['nodeId']}|{dh_pub_i}|{dh_pub_r}".encode("utf-8"),
        )
        if not sync_crypto.constant_time_equals(
            expected_hmac_i.lower().encode(), confirm_msg.get("hmacI", "").lower().encode()
        ):
            write_frame(sock, json.dumps({"type": "PAIR_REJECT"}).encode("utf-8"))
            self._clear_pairing(session_id)
            return

        decision_event.wait(timeout=60.0)
        approved = self.pairing_approved
        self._clear_pairing(session_id)

        if not approved:
            write_frame(sock, json.dumps({"type": "PAIR_REJECT"}).encode("utf-8"))
            self.status_message = f"Rejected pairing from {peer_name}"
            self.emit_event("sync_status", self.get_sync_status())
            return

        hmac_r = sync_crypto.hmac_sha256_hex(
            candidate_secret,
            f"PAIR_R|{peer_id}|{local['nodeId']}|{dh_pub_i}|{dh_pub_r}".encode("utf-8"),
        )
        write_frame(sock, json.dumps({"type": "PAIR_ACCEPT_R", "hmacR": hmac_r}).encode("utf-8"))

        self.engine.save_peer({
            "peerId": peer_id,
            "peerName": peer_name,
            "platform": platform,
            "sharedSecretHex": candidate_secret.hex(),
            "lastHost": remote_ip,
            "lastPort": remote_port,
            "autoSyncEnabled": True,
            "pairedAtMs": int(time.time() * 1000),
        })
        self.ignored_peers.discard(peer_id)
        self.status_message = f"Paired with {peer_name}!"
        self.emit_event("sync_status", self.get_sync_status())

    def initiate_pairing(self, host: str, port: int) -> Dict[str, Any]:
        threading.Thread(target=self._run_outgoing_pairing, args=(host, port), daemon=True).start()
        return {"started": True}

    def _run_outgoing_pairing(self, host: str, port: int) -> None:
        session_id = f"pair_out_{int(time.time() * 1000)}"
        sock = None
        try:
            self.status_message = f"Connecting to {host}:{port} for pairing..."
            self.emit_event("sync_status", self.get_sync_status())

            sock = socket.create_connection((host, int(port)), timeout=8.0)
            sock.settimeout(60.0)
            local = self.engine.get_local_node_info()
            dh_priv_i, dh_pub_i_bytes = sync_crypto.generate_dh_keypair()
            dh_pub_i = dh_pub_i_bytes.hex()

            write_frame(
                sock,
                json.dumps({
                    "type": "PAIR_INIT",
                    "protocolVersion": PROTOCOL_VERSION,
                    "schemaVersion": SCHEMA_VERSION,
                    "nodeId": local["nodeId"],
                    "deviceName": local["deviceName"],
                    "platform": "gnome",
                    "listenPort": self.tcp_port,
                    "dhPubHex": dh_pub_i,
                }).encode("utf-8"),
            )

            resp = json.loads(read_frame(sock).decode("utf-8"))
            if resp.get("type") == "ERROR":
                self.status_message = f"Pairing error: {resp.get('code')}"
                self.emit_event("sync_status", self.get_sync_status())
                return
            if resp.get("type") != "PAIR_CHALLENGE":
                return

            peer_id = resp["nodeId"]
            peer_name = resp.get("deviceName", "Android Device")
            platform = resp.get("platform", "android")
            dh_pub_r = resp["dhPubHex"]

            dh_secret = sync_crypto.compute_dh_shared_secret(dh_priv_i, dh_pub_r)
            sas_code = sync_crypto.compute_pairing_sas_code(dh_secret, local["nodeId"], peer_id)
            candidate_secret = sync_crypto.derive_permanent_shared_secret(dh_secret, local["nodeId"], peer_id)

            decision_event = threading.Event()
            self.pairing_decision_event = decision_event
            self.pairing_approved = False
            self.pending_pairing = {
                "sessionId": session_id,
                "isIncoming": False,
                "peerId": peer_id,
                "peerName": peer_name,
                "platform": platform,
                "host": host,
                "port": int(port),
                "sasCode": sas_code,
                "statusText": f"Verify code {sas_code} matches \"{peer_name}\", then confirm.",
            }
            self.emit_event("pairing_request", self.pending_pairing)

            decision_event.wait(timeout=60.0)
            if not self.pairing_approved:
                write_frame(sock, json.dumps({"type": "PAIR_REJECT"}).encode("utf-8"))
                self._clear_pairing(session_id)
                self.status_message = "Pairing cancelled."
                self.emit_event("sync_status", self.get_sync_status())
                return

            hmac_i = sync_crypto.hmac_sha256_hex(
                candidate_secret,
                f"PAIR_I|{local['nodeId']}|{peer_id}|{dh_pub_i}|{dh_pub_r}".encode("utf-8"),
            )
            write_frame(sock, json.dumps({"type": "PAIR_CONFIRM_I", "hmacI": hmac_i}).encode("utf-8"))

            accept = json.loads(read_frame(sock).decode("utf-8"))
            self._clear_pairing(session_id)
            if accept.get("type") != "PAIR_ACCEPT_R":
                self.status_message = f"Pairing rejected by {peer_name}."
                self.emit_event("sync_status", self.get_sync_status())
                return

            expected_hmac_r = sync_crypto.hmac_sha256_hex(
                candidate_secret,
                f"PAIR_R|{local['nodeId']}|{peer_id}|{dh_pub_i}|{dh_pub_r}".encode("utf-8"),
            )
            if not sync_crypto.constant_time_equals(
                expected_hmac_r.lower().encode(), accept.get("hmacR", "").lower().encode()
            ):
                self.status_message = "Pairing verification failed!"
                self.emit_event("sync_status", self.get_sync_status())
                return

            self.engine.save_peer({
                "peerId": peer_id,
                "peerName": peer_name,
                "platform": platform,
                "sharedSecretHex": candidate_secret.hex(),
                "lastHost": host,
                "lastPort": int(port),
                "autoSyncEnabled": True,
                "pairedAtMs": int(time.time() * 1000),
            })
            self.ignored_peers.discard(peer_id)
            self.status_message = f"Paired with {peer_name}! Running initial sync..."
            self.emit_event("sync_status", self.get_sync_status())
            sock.close()
            sock = None
            self.sync_with_peer(peer_id, host, int(port))
        except Exception as e:
            self._clear_pairing(session_id)
            self.status_message = f"Pairing failed: {e}"
            self.emit_event("sync_status", self.get_sync_status())
        finally:
            if sock:
                try:
                    sock.close()
                except Exception:
                    pass

    def respond_pairing(self, approved: bool) -> Dict[str, Any]:
        self.pairing_approved = bool(approved)
        if self.pairing_decision_event:
            self.pairing_decision_event.set()
        return {"ok": True}

    def _clear_pairing(self, session_id: str) -> None:
        if self.pending_pairing and self.pending_pairing.get("sessionId") == session_id:
            self.pending_pairing = None
            self.pairing_decision_event = None
            self.emit_event("pairing_cleared", {"sessionId": session_id})

    # ── Authenticated Encrypted Sync Session ──

    def _handle_incoming_sync(self, sock: socket.socket, remote_ip: str, hello: Dict[str, Any]) -> None:
        with self.sync_lock:
            if hello.get("protocolVersion") != PROTOCOL_VERSION or hello.get("schemaVersion") != SCHEMA_VERSION:
                write_frame(
                    sock,
                    json.dumps({"type": "ERROR", "code": "SCHEMA_MISMATCH", "expectedSchema": SCHEMA_VERSION}).encode("utf-8"),
                )
                return

            peer_id = hello["nodeId"]
            peer = self.engine.get_peer(peer_id)
            if not peer or not peer["autoSyncEnabled"]:
                write_frame(sock, json.dumps({"type": "ERROR", "code": "UNAUTHORIZED_PEER"}).encode("utf-8"))
                return

            remote_port = int(hello.get("listenPort", peer["lastPort"]))
            self.engine.update_peer_endpoint(peer_id, remote_ip, remote_port)

            local = self.engine.get_local_node_info()
            nonce_a = bytes.fromhex(hello["nonceA"])
            eph_pub_a = hello["ephPubHex"]
            nonce_b = secrets.token_bytes(32)
            eph_priv_b, eph_pub_b_bytes = sync_crypto.generate_dh_keypair()
            eph_pub_b = eph_pub_b_bytes.hex()
            shared_secret = bytes.fromhex(peer["sharedSecretHex"])

            auth_b = sync_crypto.hmac_sha256_hex(
                shared_secret,
                f"SYNC_AUTH_B|{peer_id}|{local['nodeId']}|{nonce_a.hex()}|{nonce_b.hex()}|{eph_pub_a}|{eph_pub_b}".encode("utf-8"),
            )
            write_frame(
                sock,
                json.dumps({
                    "type": "SYNC_CHALLENGE",
                    "nodeId": local["nodeId"],
                    "deviceName": local["deviceName"],
                    "platform": "gnome",
                    "nonceB": nonce_b.hex(),
                    "ephPubHex": eph_pub_b,
                    "authB": auth_b,
                }).encode("utf-8"),
            )

            auth_msg = json.loads(read_frame(sock).decode("utf-8"))
            if auth_msg.get("type") != "SYNC_AUTH":
                return

            expected_auth_a = sync_crypto.hmac_sha256_hex(
                shared_secret,
                f"SYNC_AUTH_A|{peer_id}|{local['nodeId']}|{nonce_a.hex()}|{nonce_b.hex()}|{eph_pub_a}|{eph_pub_b}".encode("utf-8"),
            )
            if not sync_crypto.constant_time_equals(
                expected_auth_a.lower().encode(), auth_msg.get("authA", "").lower().encode()
            ):
                write_frame(sock, json.dumps({"type": "ERROR", "code": "AUTH_FAILED"}).encode("utf-8"))
                return

            dh_shared = sync_crypto.compute_dh_shared_secret(eph_priv_b, eph_pub_a)
            session_key = sync_crypto.derive_session_key(shared_secret, dh_shared, nonce_a, nonce_b)

            self.is_syncing = True
            self.status_message = f"Syncing with {peer['peerName']}..."
            self.emit_event("sync_status", self.get_sync_status())
            try:
                rx_seq = 0
                tx_seq = 0

                def send_enc(obj: Dict[str, Any]) -> None:
                    nonlocal tx_seq
                    nonce = sync_crypto.make_frame_nonce("R2I_", tx_seq)
                    tx_seq += 1
                    write_frame(sock, sync_crypto.aead_encrypt(session_key, nonce, json.dumps(obj).encode("utf-8"), PROTOCOL_AAD))

                def recv_enc() -> Dict[str, Any]:
                    nonlocal rx_seq
                    nonce = sync_crypto.make_frame_nonce("I2R_", rx_seq)
                    rx_seq += 1
                    plain = sync_crypto.aead_decrypt(session_key, nonce, read_frame(sock), PROTOCOL_AAD)
                    return json.loads(plain.decode("utf-8"))

                status_i = recv_enc()
                peer_last_in_from_me = int(status_i["lastInSeqSeen"])
                local_max_seq = self.engine.get_max_change_seq()

                send_enc({
                    "type": "SYNC_STATUS",
                    "lastInSeqSeen": int(peer["lastInSeqSeen"]),
                    "lastAckedOutSeq": int(peer["lastAckedOutSeq"]),
                    "maxOutSeq": local_max_seq,
                })

                batch_i = recv_enc()
                apply_res = self.engine.apply_inbound_batch(
                    peer_id=peer_id,
                    changes=batch_i["changes"],
                    remote_to_seq=int(batch_i["toSeq"]),
                    expected_sha256=batch_i.get("batchSha256"),
                    is_snapshot_reconcile=bool(batch_i.get("isSnapshot", False)),
                )
                send_enc({
                    "type": "SYNC_ACK",
                    "ackedSeq": int(batch_i["toSeq"]),
                    "appliedCount": apply_res["appliedCount"],
                    "localDigest": apply_res["localDigest"],
                })

                since_for_i = min(int(peer["lastAckedOutSeq"]), peer_last_in_from_me)
                out_batch_r = self.engine.build_outbound_batch(since_for_i)
                send_enc({
                    "type": "SYNC_BATCH",
                    "fromSeq": out_batch_r["fromSeq"],
                    "toSeq": out_batch_r["toSeq"],
                    "batchSha256": out_batch_r["batchSha256"],
                    "changes": out_batch_r["changes"],
                    "isSnapshot": False,
                })

                ack_from_i = recv_enc()
                self.engine.record_peer_ack_and_compact(
                    peer_id, int(ack_from_i["ackedSeq"]), ack_from_i.get("localDigest")
                )

                verify_i = recv_enc()
                local_digest = self.engine.compute_canonical_state_digest()
                converged = verify_i["digest"] == local_digest
                send_enc({"type": "SYNC_VERIFY_RESP", "converged": converged, "digest": local_digest})

                if not converged:
                    snap_i = recv_enc()
                    self.engine.apply_inbound_batch(
                        peer_id=peer_id,
                        changes=snap_i["changes"],
                        remote_to_seq=int(snap_i["toSeq"]),
                        expected_sha256=snap_i.get("batchSha256"),
                        is_snapshot_reconcile=True,
                    )
                    snap_r = self.engine.build_full_state_snapshot()
                    send_enc({
                        "type": "SYNC_BATCH",
                        "fromSeq": 0,
                        "toSeq": snap_r["toSeq"],
                        "batchSha256": snap_r["batchSha256"],
                        "changes": snap_r["changes"],
                        "isSnapshot": True,
                    })
                    final_verify = recv_enc()
                    local_digest = self.engine.compute_canonical_state_digest()
                    converged = final_verify["digest"] == local_digest
                    send_enc({"type": "SYNC_DONE", "converged": converged, "digest": local_digest})

                self.status_message = (
                    f"Synced with {peer['peerName']} • Converged"
                    if converged
                    else f"Synced with {peer['peerName']}"
                )
                self.emit_event("db_updated", {"source": "remote_sync", "digest": local_digest})
                self.emit_event("sync_status", self.get_sync_status())
            finally:
                self.is_syncing = False

    def sync_with_peer(
        self, peer_id: str, host_override: Optional[str] = None, port_override: Optional[int] = None
    ) -> bool:
        with self.sync_lock:
            peer = self.engine.get_peer(peer_id)
            if not peer or not peer["autoSyncEnabled"]:
                return False
            host = host_override or peer["lastHost"]
            port = int(port_override or peer["lastPort"])
            if not host:
                return False

            sock = None
            self.is_syncing = True
            self.status_message = f"Syncing with {peer['peerName']}..."
            self.emit_event("sync_status", self.get_sync_status())
            try:
                sock = socket.create_connection((host, port), timeout=5.0)
                sock.settimeout(30.0)
                local = self.engine.get_local_node_info()
                nonce_a = secrets.token_bytes(32)
                eph_priv_a, eph_pub_a_bytes = sync_crypto.generate_dh_keypair()
                eph_pub_a = eph_pub_a_bytes.hex()
                shared_secret = bytes.fromhex(peer["sharedSecretHex"])

                write_frame(
                    sock,
                    json.dumps({
                        "type": "SYNC_HELLO",
                        "protocolVersion": PROTOCOL_VERSION,
                        "schemaVersion": SCHEMA_VERSION,
                        "nodeId": local["nodeId"],
                        "deviceName": local["deviceName"],
                        "platform": "gnome",
                        "listenPort": self.tcp_port,
                        "nonceA": nonce_a.hex(),
                        "ephPubHex": eph_pub_a,
                    }).encode("utf-8"),
                )

                chal = json.loads(read_frame(sock).decode("utf-8"))
                if chal.get("type") == "ERROR":
                    self.status_message = f"Sync error: {chal.get('code')}"
                    self.emit_event("sync_status", self.get_sync_status())
                    return False
                if chal.get("type") != "SYNC_CHALLENGE":
                    return False

                nonce_b = bytes.fromhex(chal["nonceB"])
                eph_pub_b = chal["ephPubHex"]
                expected_auth_b = sync_crypto.hmac_sha256_hex(
                    shared_secret,
                    f"SYNC_AUTH_B|{local['nodeId']}|{peer_id}|{nonce_a.hex()}|{nonce_b.hex()}|{eph_pub_a}|{eph_pub_b}".encode("utf-8"),
                )
                if not sync_crypto.constant_time_equals(
                    expected_auth_b.lower().encode(), chal.get("authB", "").lower().encode()
                ):
                    self.status_message = "Peer authentication failed"
                    return False

                auth_a = sync_crypto.hmac_sha256_hex(
                    shared_secret,
                    f"SYNC_AUTH_A|{local['nodeId']}|{peer_id}|{nonce_a.hex()}|{nonce_b.hex()}|{eph_pub_a}|{eph_pub_b}".encode("utf-8"),
                )
                write_frame(sock, json.dumps({"type": "SYNC_AUTH", "authA": auth_a}).encode("utf-8"))

                dh_shared = sync_crypto.compute_dh_shared_secret(eph_priv_a, eph_pub_b)
                session_key = sync_crypto.derive_session_key(shared_secret, dh_shared, nonce_a, nonce_b)

                rx_seq = 0
                tx_seq = 0

                def send_enc(obj: Dict[str, Any]) -> None:
                    nonlocal tx_seq
                    nonce = sync_crypto.make_frame_nonce("I2R_", tx_seq)
                    tx_seq += 1
                    write_frame(sock, sync_crypto.aead_encrypt(session_key, nonce, json.dumps(obj).encode("utf-8"), PROTOCOL_AAD))

                def recv_enc() -> Dict[str, Any]:
                    nonlocal rx_seq
                    nonce = sync_crypto.make_frame_nonce("R2I_", rx_seq)
                    rx_seq += 1
                    plain = sync_crypto.aead_decrypt(session_key, nonce, read_frame(sock), PROTOCOL_AAD)
                    return json.loads(plain.decode("utf-8"))

                send_enc({
                    "type": "SYNC_STATUS",
                    "lastInSeqSeen": int(peer["lastInSeqSeen"]),
                    "lastAckedOutSeq": int(peer["lastAckedOutSeq"]),
                    "maxOutSeq": self.engine.get_max_change_seq(),
                })
                status_r = recv_enc()
                peer_last_in_from_me = int(status_r["lastInSeqSeen"])

                since_for_r = min(int(peer["lastAckedOutSeq"]), peer_last_in_from_me)
                out_batch_i = self.engine.build_outbound_batch(since_for_r)
                send_enc({
                    "type": "SYNC_BATCH",
                    "fromSeq": out_batch_i["fromSeq"],
                    "toSeq": out_batch_i["toSeq"],
                    "batchSha256": out_batch_i["batchSha256"],
                    "changes": out_batch_i["changes"],
                    "isSnapshot": False,
                })

                ack_from_r = recv_enc()
                self.engine.record_peer_ack_and_compact(
                    peer_id, int(ack_from_r["ackedSeq"]), ack_from_r.get("localDigest")
                )

                batch_r = recv_enc()
                apply_res_r = self.engine.apply_inbound_batch(
                    peer_id=peer_id,
                    changes=batch_r["changes"],
                    remote_to_seq=int(batch_r["toSeq"]),
                    expected_sha256=batch_r.get("batchSha256"),
                    is_snapshot_reconcile=bool(batch_r.get("isSnapshot", False)),
                )
                send_enc({
                    "type": "SYNC_ACK",
                    "ackedSeq": int(batch_r["toSeq"]),
                    "appliedCount": apply_res_r["appliedCount"],
                    "localDigest": apply_res_r["localDigest"],
                })

                local_digest = self.engine.compute_canonical_state_digest()
                send_enc({"type": "SYNC_VERIFY", "digest": local_digest})
                verify_resp = recv_enc()
                converged = bool(verify_resp["converged"])

                if not converged:
                    snap_i = self.engine.build_full_state_snapshot()
                    send_enc({
                        "type": "SYNC_BATCH",
                        "fromSeq": 0,
                        "toSeq": snap_i["toSeq"],
                        "batchSha256": snap_i["batchSha256"],
                        "changes": snap_i["changes"],
                        "isSnapshot": True,
                    })
                    snap_r = recv_enc()
                    self.engine.apply_inbound_batch(
                        peer_id=peer_id,
                        changes=snap_r["changes"],
                        remote_to_seq=int(snap_r["toSeq"]),
                        expected_sha256=snap_r.get("batchSha256"),
                        is_snapshot_reconcile=True,
                    )
                    local_digest = self.engine.compute_canonical_state_digest()
                    send_enc({"type": "SYNC_VERIFY", "digest": local_digest})
                    done_msg = recv_enc()
                    converged = bool(done_msg["converged"])

                self.engine.update_peer_endpoint(peer_id, host, port)
                self.status_message = (
                    f"Synced with {peer['peerName']} • Converged"
                    if converged
                    else f"Synced with {peer['peerName']}"
                )
                self.emit_event("db_updated", {"source": "remote_sync", "digest": local_digest})
                self.emit_event("sync_status", self.get_sync_status())
                return True
            except Exception as e:
                self.status_message = f"Peer unreachable ({e})"
                self.emit_event("sync_status", self.get_sync_status())
                return False
            finally:
                self.is_syncing = False
                if sock:
                    try:
                        sock.close()
                    except Exception:
                        pass

    def _auto_sync_known_peers(self, bypass_cooldown: bool = False) -> None:
        peers = [p for p in self.engine.get_all_peers() if p["autoSyncEnabled"] and p.get("lastHost")]
        now = time.time()
        for p in peers:
            pid = p["peerId"]
            if not bypass_cooldown and (now - self.auto_sync_cooldown.get(pid, 0.0)) < 10.0:
                continue
            self.auto_sync_cooldown[pid] = now
            self.sync_with_peer(pid)

    def _notify_local_change(self) -> None:
        if self.is_online:
            threading.Thread(
                target=self._auto_sync_known_peers, kwargs={"bypass_cooldown": True}, daemon=True
            ).start()

    # ── Status & RPC Dispatch ──

    def get_sync_status(self) -> Dict[str, Any]:
        local = self.engine.get_local_node_info()
        peers = self.engine.get_all_peers()
        paired_ids = {p["peerId"] for p in peers}
        disc_list = []
        for d in self.discovered_peers.values():
            dc = dict(d)
            dc["isPaired"] = d["nodeId"] in paired_ids
            disc_list.append(dc)
        return {
            "isOnline": self.is_online,
            "isSyncing": self.is_syncing,
            "statusMessage": self.status_message,
            "localNodeId": local["nodeId"],
            "localDeviceName": local["deviceName"],
            "localIp": get_local_lan_ip(),
            "tcpPort": self.tcp_port,
            "pairedPeers": [
                {
                    "peerId": p["peerId"],
                    "peerName": p["peerName"],
                    "platform": p["platform"],
                    "lastHost": p["lastHost"],
                    "lastPort": p["lastPort"],
                    "lastSyncAtMs": p["lastSyncAtMs"],
                    "lastDigest": p["lastDigest"],
                    "autoSyncEnabled": bool(p["autoSyncEnabled"]),
                }
                for p in peers
            ],
            "discoveredPeers": disc_list,
            "pendingPairing": self.pending_pairing,
            "digest": self.engine.compute_canonical_state_digest(),
        }

    def handle_rpc(self, req: Dict[str, Any]) -> Dict[str, Any]:
        method = req.get("method", "")
        params = req.get("params") or {}
        try:
            if method == "get_state":
                return self.engine.get_ui_state_snapshot(
                    params["dateKey"], int(params["year"]), int(params["month"])
                )
            elif method == "add_task":
                tid = self.engine.add_task(params["dateKey"], params["text"], params.get("category", "General"))
                self._notify_local_change()
                return {"id": tid}
            elif method == "toggle_task":
                self.engine.toggle_task(int(params["id"]))
                self._notify_local_change()
                return {"ok": True}
            elif method == "delete_task":
                self.engine.delete_task(int(params["id"]))
                self._notify_local_change()
                return {"ok": True}
            elif method == "add_reminder":
                rid = self.engine.add_reminder(params["dateKey"], params["text"], params["time"])
                self._notify_local_change()
                return {"id": rid}
            elif method == "get_active_reminders":
                return {"reminders": self.engine.get_active_reminders()}
            elif method == "mark_reminder_fired":
                self.engine.mark_reminder_fired(params["id"])
                return {"ok": True}
            elif method == "dismiss_reminder":
                self.engine.dismiss_reminder(params["id"])
                self._notify_local_change()
                return {"ok": True}
            elif method == "snooze_reminder":
                self.engine.snooze_reminder(params["id"], int(params.get("minutes", 5)))
                self._notify_local_change()
                return {"ok": True}
            elif method == "add_productivity_entry":
                eid = self.engine.add_productivity_entry(
                    params["dateKey"], params["title"], int(params["sanity"]), int(params["score"])
                )
                self._notify_local_change()
                return {"id": eid}
            elif method == "delete_productivity_entry":
                self.engine.delete_productivity_entry(int(params["id"]))
                self._notify_local_change()
                return {"ok": True}
            elif method == "add_streak":
                sid = self.engine.add_streak(params["name"], int(params["score"]))
                self._notify_local_change()
                return {"id": sid}
            elif method == "delete_streak":
                self.engine.delete_streak(int(params["id"]))
                self._notify_local_change()
                return {"ok": True}
            elif method == "toggle_streak":
                self.engine.toggle_streak(int(params["streakId"]), params["dateKey"])
                self._notify_local_change()
                return {"ok": True}
            elif method == "get_sync_status":
                return self.get_sync_status()
            elif method == "scan_and_sync":
                if self.is_online:
                    threading.Thread(target=self._discovery_burst, daemon=True).start()
                    threading.Thread(
                        target=self._auto_sync_known_peers, kwargs={"bypass_cooldown": True}, daemon=True
                    ).start()
                return self.get_sync_status()
            elif method == "initiate_pairing":
                return self.initiate_pairing(params["host"], int(params.get("port", DEFAULT_TCP_PORT)))
            elif method == "respond_pairing":
                return self.respond_pairing(bool(params.get("approved", False)))
            elif method == "ignore_discovered":
                self.ignored_peers.add(params["nodeId"])
                self.discovered_peers.pop(params["nodeId"], None)
                return {"ok": True}
            elif method == "sync_peer_now":
                threading.Thread(target=self.sync_with_peer, args=(params["peerId"],), daemon=True).start()
                return {"ok": True}
            elif method == "set_peer_auto_sync":
                self.engine.set_peer_auto_sync(params["peerId"], bool(params["enabled"]))
                return {"ok": True}
            elif method == "delete_peer":
                self.engine.delete_peer(params["peerId"])
                return {"ok": True}
            elif method == "set_device_name":
                self.engine.set_device_name(params["name"])
                return {"ok": True}
            elif method == "export_json":
                return {"json": self.engine.export_unified_json()}
            elif method == "import_json":
                cnt = self.engine.import_unified_json(params["json"])
                self._notify_local_change()
                return {"imported": cnt}
            elif method == "clear_all_data":
                self.engine.clear_all_data()
                self._notify_local_change()
                return {"ok": True}
            else:
                return {"error": f"Unknown method: {method}"}
        except Exception as e:
            return {"error": str(e)}

    def _unix_rpc_loop(self) -> None:
        if os.path.exists(self.sock_path):
            try:
                os.unlink(self.sock_path)
            except Exception:
                pass
        try:
            srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            srv.bind(self.sock_path)
            os.chmod(self.sock_path, 0o600)
            srv.listen(8)
            srv.settimeout(1.0)
            self.unix_server = srv
            while not self.stop_event.is_set():
                try:
                    conn, _ = srv.accept()
                except socket.timeout:
                    continue
                except OSError:
                    break
                threading.Thread(target=self._handle_unix_client, args=(conn,), daemon=True).start()
        except Exception:
            pass

    def _handle_unix_client(self, conn: socket.socket) -> None:
        try:
            with conn:
                f = conn.makefile("r", encoding="utf-8")
                line = f.readline()
                if not line:
                    return
                req = json.loads(line)
                res = self.handle_rpc(req)
                resp = json.dumps({"id": req.get("id"), "result": res}) + "\n"
                conn.sendall(resp.encode("utf-8"))
        except Exception:
            pass


def main() -> None:
    parser = argparse.ArgumentParser(description="TaskShaper GNOME Sync Daemon & RPC Bridge")
    parser.add_argument(
        "--data-dir",
        default=os.path.join(
            os.environ.get("XDG_DATA_HOME", os.path.expanduser("~/.local/share")),
            "taskshaper-utkarsh-brainstorm.github.io",
        ),
    )
    parser.add_argument("--port", type=int, default=DEFAULT_TCP_PORT)
    parser.add_argument("--oneshot", help="Single JSON-RPC request via Unix socket or direct DB")
    args = parser.parse_args()

    if args.oneshot:
        req = json.loads(args.oneshot)
        sock_path = os.path.join(args.data_dir, "daemon.sock")
        if os.path.exists(sock_path):
            try:
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                    s.settimeout(5.0)
                    s.connect(sock_path)
                    s.sendall((json.dumps(req) + "\n").encode("utf-8"))
                    buf = bytearray()
                    while True:
                        chunk = s.recv(65536)
                        if not chunk:
                            break
                        buf.extend(chunk)
                        if b"\n" in buf:
                            break
                    sys.stdout.write(buf.decode("utf-8"))
                    sys.stdout.flush()
                    return
            except Exception:
                pass
        # Fallback direct local DB execution if extension daemon isn't running
        daemon = SyncDaemon(args.data_dir, tcp_port=args.port, enable_network=False)
        res = daemon.handle_rpc(req)
        sys.stdout.write(json.dumps({"id": req.get("id"), "result": res}) + "\n")
        sys.stdout.flush()
        return

    daemon = SyncDaemon(args.data_dir, tcp_port=args.port, enable_network=True)
    daemon.start()
    try:
        for line in sys.stdin:
            stripped = line.strip()
            if not stripped:
                continue
            try:
                req = json.loads(stripped)
                res = daemon.handle_rpc(req)
                out = json.dumps({"id": req.get("id"), "result": res}) + "\n"
            except Exception as e:
                out = json.dumps({"id": None, "result": {"error": str(e)}}) + "\n"
            with daemon.stdout_lock:
                sys.stdout.write(out)
                sys.stdout.flush()
    finally:
        daemon.stop()


if __name__ == "__main__":
    main()
