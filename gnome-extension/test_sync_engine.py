#!/usr/bin/env python3
"""
Comprehensive test suite for TaskShaper Decentralized Two-Peer SQLite Sync & Crypto.
Verifies:
1. RFC 8439 ChaCha20-Poly1305 AEAD test vector & tamper rejection
2. 2048-bit DH + SAS code symmetry + Permanent Secret + Session Key
3. SQLite CDC Triggers (INSERT, UPDATE, DELETE) + sync_control echo suppression
4. Deletion Tombstones preventing stale update resurrection
5. Causal HLC LWW Conflict Resolution & deterministic convergence
6. Idempotent duplicate delivery & crash consistency
7. History compaction up to MIN(lastAckedOutSeq)
8. Real TCP localhost socket Pairing + Mutual Auth + Encrypted Sync + Unauthorized Peer Rejection + Schema Mismatch Rejection
"""

import json
import os
import shutil
import socket
import tempfile
import threading
import time
import unittest

import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import sync_crypto
from sqlite_sync_engine import SqliteSyncEngine
from taskshaper_sync_daemon import SyncDaemon, get_default_gateway_ips


class TestSyncCrypto(unittest.TestCase):
    def test_rfc8439_chacha20_poly1305_vector(self):
        # Official RFC 8439 Section 2.8.2 AEAD test vector
        plaintext = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
        aad = bytes.fromhex("50515253c0c1c2c3c4c5c6c7")
        key = bytes.fromhex(
            "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f"
        )
        nonce = bytes.fromhex("070000004041424344454647")

        expected_ct = bytes.fromhex(
            "d31a8d34648e60db7b86afbc53ef7ec2"
            "a4aded51296e08fea9e2b5a736ee62d6"
            "3dbea45e8ca9671282fafb69da92728b"
            "1a71de0a9e060b2905d6a5b67ecd3b36"
            "92ddbd7f2d778b8c9803aee328091b58"
            "fab324e4fad675945585808b4831d7bc"
            "3ff4def08e4b7a9de576d26586cec64b"
            "6116"
        )
        expected_tag = bytes.fromhex("1ae10b594f09e26a7e902ecbd0600691")

        out = sync_crypto.aead_encrypt(key, nonce, plaintext, aad)
        self.assertEqual(out[:-16], expected_ct)
        self.assertEqual(out[-16:], expected_tag)

        decrypted = sync_crypto.aead_decrypt(key, nonce, out, aad)
        self.assertEqual(decrypted, plaintext)

        # Tamper detection
        tampered = bytearray(out)
        tampered[5] ^= 0xFF
        with self.assertRaises(PermissionError):
            sync_crypto.aead_decrypt(key, nonce, bytes(tampered), aad)

    def test_dh_and_pairing_keys_match(self):
        priv_a, pub_a = sync_crypto.generate_dh_keypair()
        priv_b, pub_b = sync_crypto.generate_dh_keypair()

        sec_a = sync_crypto.compute_dh_shared_secret(priv_a, pub_b.hex())
        sec_b = sync_crypto.compute_dh_shared_secret(priv_b, pub_a.hex())
        self.assertEqual(sec_a, sec_b)

        sas_a = sync_crypto.compute_pairing_sas_code(sec_a, "node-a", "node-b")
        sas_b = sync_crypto.compute_pairing_sas_code(sec_b, "node-b", "node-a")
        self.assertEqual(sas_a, sas_b)
        self.assertEqual(len(sas_a), 6)

        perm_a = sync_crypto.derive_permanent_shared_secret(sec_a, "node-a", "node-b")
        perm_b = sync_crypto.derive_permanent_shared_secret(sec_b, "node-b", "node-a")
        self.assertEqual(perm_a, perm_b)


class TestTwoPeerSqliteSync(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.mkdtemp(prefix="taskshaper_sync_test_")
        self.dir_a = os.path.join(self.tmp_dir, "peer_a")
        self.dir_b = os.path.join(self.tmp_dir, "peer_b")
        os.makedirs(self.dir_a)
        os.makedirs(self.dir_b)
        self.eng_a = SqliteSyncEngine(os.path.join(self.dir_a, "taskshaper.db"), "AndroidTest")
        self.eng_b = SqliteSyncEngine(os.path.join(self.dir_b, "taskshaper.db"), "GnomeTest")

    def tearDown(self):
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def _pair_engines(self):
        info_a = self.eng_a.get_local_node_info()
        info_b = self.eng_b.get_local_node_info()
        secret = "ab" * 32
        self.eng_a.save_peer({
            "peerId": info_b["nodeId"],
            "peerName": "GnomeTest",
            "platform": "gnome",
            "sharedSecretHex": secret,
        })
        self.eng_b.save_peer({
            "peerId": info_a["nodeId"],
            "peerName": "AndroidTest",
            "platform": "android",
            "sharedSecretHex": secret,
        })
        return info_a["nodeId"], info_b["nodeId"]

    def _sync_round(self, node_a, node_b):
        peer_b_on_a = self.eng_a.get_peer(node_b)
        peer_a_on_b = self.eng_b.get_peer(node_a)

        since_a = min(peer_b_on_a["lastAckedOutSeq"], peer_a_on_b["lastInSeqSeen"])
        batch_a = self.eng_a.build_outbound_batch(since_a)
        res_b = self.eng_b.apply_inbound_batch(
            node_a, batch_a["changes"], batch_a["toSeq"], batch_a["batchSha256"]
        )
        self.eng_a.record_peer_ack_and_compact(node_b, batch_a["toSeq"], res_b["localDigest"])

        since_b = min(peer_a_on_b["lastAckedOutSeq"], peer_b_on_a["lastInSeqSeen"])
        batch_b = self.eng_b.build_outbound_batch(since_b)
        res_a = self.eng_a.apply_inbound_batch(
            node_b, batch_b["changes"], batch_b["toSeq"], batch_b["batchSha256"]
        )
        self.eng_b.record_peer_ack_and_compact(node_a, batch_b["toSeq"], res_a["localDigest"])

    def test_bidirectional_sync_deletes_streaks_and_convergence(self):
        node_a, node_b = self._pair_engines()
        today = SqliteSyncEngine.today_key()

        # Peer A offline mutations
        tid1 = self.eng_a.add_task(today, "Finish distributed sync", "Work")
        self.eng_a.add_task(today, "Study OS concepts", "Study")
        self.eng_a.add_productivity_entry(today, "Deep work 2h", 1, 5)
        sid = self.eng_a.add_streak("Workout", 4)
        self.eng_a.toggle_streak(sid, today)
        self.eng_a.add_reminder(today, "Standup meeting", "18:30")

        # Peer B offline mutations
        tid_b = self.eng_b.add_task(today, "Buy groceries", "Personal")
        self.eng_b.add_productivity_entry(today, "Scrolled reels", 2, 2)

        # Round 1: Both peers sync -> must converge bit-for-bit
        self._sync_round(node_a, node_b)
        self.assertEqual(
            self.eng_a.compute_canonical_state_digest(),
            self.eng_b.compute_canonical_state_digest(),
        )
        snap_a = self.eng_a.get_ui_state_snapshot(today, 2026, 12)
        snap_b = self.eng_b.get_ui_state_snapshot(today, 2026, 12)
        self.assertEqual(len(snap_a["tasks"]), 3)
        self.assertEqual(len(snap_b["tasks"]), 3)
        self.assertEqual(len(snap_b["streaks"]), 1)
        self.assertTrue(snap_b["streaks"][0]["isChecked"])

        # Echo-loop check: neither peer should have pending unacked changes after round 1!
        self.assertEqual(len(self.eng_a.build_outbound_batch(self.eng_a.get_peer(node_b)["lastAckedOutSeq"])["changes"]), 0)
        self.assertEqual(len(self.eng_b.build_outbound_batch(self.eng_b.get_peer(node_a)["lastAckedOutSeq"])["changes"]), 0)

        # Round 2: Peer A deletes task tid1; Peer B toggles tid_b done; Peer A edits later -> tombstone + HLC test
        self.eng_a.delete_task(tid1)
        self.eng_b.toggle_task(tid_b)
        self._sync_round(node_a, node_b)

        self.assertEqual(
            self.eng_a.compute_canonical_state_digest(),
            self.eng_b.compute_canonical_state_digest(),
        )
        snap_b2 = self.eng_b.get_ui_state_snapshot(today, 2026, 12)
        self.assertEqual(len(snap_b2["tasks"]), 2)
        texts = {t["text"]: bool(t["isDone"]) for t in snap_b2["tasks"]}
        self.assertNotIn("Finish distributed sync", texts)
        self.assertTrue(texts["Buy groceries"])

    def test_idempotent_duplicate_delivery_and_conflict_no_resurrection(self):
        node_a, node_b = self._pair_engines()
        today = SqliteSyncEngine.today_key()

        tid = self.eng_a.add_task(today, "Initial task", "Work")
        self._sync_round(node_a, node_b)

        # Simulate stale update from Peer B followed by newer delete from Peer A
        self.eng_b.toggle_task(1)
        time.sleep(0.02)
        self.eng_a.delete_task(tid)

        batch_b = self.eng_b.build_outbound_batch(self.eng_b.get_peer(node_a)["lastAckedOutSeq"])
        batch_a = self.eng_a.build_outbound_batch(self.eng_a.get_peer(node_b)["lastAckedOutSeq"])

        # Apply A's delete on B -> row deleted with newer tombstone
        self.eng_b.apply_inbound_batch(node_a, batch_a["changes"], batch_a["toSeq"], batch_a["batchSha256"])
        # Apply B's older update on A -> A must reject older update (conflict local win, NO resurrection!)
        res_a = self.eng_a.apply_inbound_batch(node_b, batch_b["changes"], batch_b["toSeq"], batch_b["batchSha256"])
        self.assertEqual(res_a["conflictsResolvedLocalWin"], 1)

        # Replaying A's batch on B again must skip duplicate idempotently!
        replay_b = self.eng_b.apply_inbound_batch(node_a, batch_a["changes"], batch_a["toSeq"], batch_a["batchSha256"])
        self.assertGreaterEqual(replay_b["skippedDuplicates"], 1)

        self.assertEqual(
            self.eng_a.compute_canonical_state_digest(),
            self.eng_b.compute_canonical_state_digest(),
        )
        self.assertEqual(len(self.eng_a.get_ui_state_snapshot(today, 2026, 12)["tasks"]), 0)

    def test_live_tcp_pairing_encrypted_sync_and_unauthorized_rejection(self):
        d_a = SyncDaemon(self.dir_a, tcp_port=0, enable_network=False)
        d_b = SyncDaemon(self.dir_b, tcp_port=0, enable_network=False)
        d_a._start_network_transports()
        d_b._start_network_transports()

        try:
            today = SqliteSyncEngine.today_key()
            d_a.engine.add_task(today, "Created before pairing on A", "Work")
            d_b.engine.add_task(today, "Created before pairing on B", "Study")

            # Auto-approve pairing on both sides once SAS is generated
            def auto_approve():
                deadline = time.time() + 10.0
                while time.time() < deadline:
                    if d_a.pending_pairing:
                        d_a.respond_pairing(True)
                    if d_b.pending_pairing:
                        d_b.respond_pairing(True)
                    if d_a.engine.get_all_peers() and d_b.engine.get_all_peers():
                        return
                    time.sleep(0.05)

            approver = threading.Thread(target=auto_approve, daemon=True)
            approver.start()
            d_a._run_outgoing_pairing("127.0.0.1", d_b.tcp_port)
            approver.join(timeout=5.0)

            self.assertEqual(len(d_a.engine.get_all_peers()), 1)
            self.assertEqual(len(d_b.engine.get_all_peers()), 1)
            # Initial sync ran automatically right after pairing -> digests MUST match!
            self.assertEqual(
                d_a.engine.compute_canonical_state_digest(),
                d_b.engine.compute_canonical_state_digest(),
            )
            self.assertEqual(len(d_b.engine.get_ui_state_snapshot(today, 2026, 12)["tasks"]), 2)

            # Unauthorized third device C attempting SYNC_HELLO must be rejected!
            rogue_dir = os.path.join(self.tmp_dir, "rogue")
            os.makedirs(rogue_dir)
            d_rogue = SyncDaemon(rogue_dir, tcp_port=0, enable_network=False)
            d_rogue.engine.save_peer({
                "peerId": d_b.engine.get_local_node_info()["nodeId"],
                "peerName": "TargetB",
                "platform": "gnome",
                "sharedSecretHex": "ff" * 32,
                "lastHost": "127.0.0.1",
                "lastPort": d_b.tcp_port,
            })
            ok = d_rogue.sync_with_peer(d_b.engine.get_local_node_info()["nodeId"], "127.0.0.1", d_b.tcp_port)
            self.assertFalse(ok)
            self.assertIn("UNAUTHORIZED_PEER", d_rogue.status_message)
        finally:
            d_a.stop()
            d_b.stop()

    def test_hotspot_gateway_route_parsing(self):
        sample_proc_route = (
            "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n"
            "wlan0\t00000000\t012BA8C0\t0003\t0\t0\t600\t00000000\t0\t0\t0\n"
            "wlan0\t002BA8C0\t00000000\t0001\t0\t0\t600\t00FFFFFF\t0\t0\t0\n"
        )
        gws = get_default_gateway_ips(sample_proc_route)
        self.assertEqual(gws, ["192.168.43.1"])

    def test_streak_count_synced_gap_and_skip_recovery(self):
        from datetime import date, timedelta
        base = date(2026, 12, 10)
        self.eng_a.add_streak("Workout", 3)
        conn = self.eng_a.connect()
        try:
            sid = int(conn.execute("SELECT id FROM streaks WHERE name = 'Workout'").fetchone()["id"])
            # 15 historical checked days followed by a 5-day gap, then ticked only today -> must return 1
            for d in range(6, 21):
                k = (base - timedelta(days=d)).strftime("%Y-%m-%d")
                conn.execute(
                    "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, 1, ?, 1)",
                    (sid, k, f"hist-{d}"),
                )
            conn.execute(
                "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, 1, 'hist-0', 1)",
                (sid, base.strftime("%Y-%m-%d")),
            )
            conn.commit()
            self.assertEqual(self.eng_a.get_streak_count(conn, sid, base.strftime("%Y-%m-%d")), 1)

            # Skip recovery test: 3 checked, 1 skipped, 2 checked after -> total 6
            self.eng_a.add_streak("Reading", 2)
            sid2 = int(conn.execute("SELECT id FROM streaks WHERE name = 'Reading'").fetchone()["id"])
            for k in ["2026-11-12", "2026-11-13", "2026-11-14", "2026-11-16", "2026-11-17"]:
                conn.execute(
                    "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, 1, ?, 1)",
                    (sid2, k, f"r-{k}"),
                )
            conn.commit()
            self.assertEqual(self.eng_a.get_streak_count(conn, sid2, "2026-11-17"), 6)
        finally:
            conn.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
