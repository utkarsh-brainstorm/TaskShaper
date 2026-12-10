#!/usr/bin/env python3
"""
Pure Python 3 stdlib cryptographic primitives matching Android SyncCrypto.kt byte-for-byte:
- RFC 8439 ChaCha20-Poly1305 AEAD
- RFC 5869 HKDF-SHA256
- RFC 3526 Group 14 (2048-bit MODP) Diffie-Hellman
- HMAC-SHA256 & SHA-256
"""

import hashlib
import hmac
import secrets
import struct
from typing import Tuple

# RFC 3526 Section 3: 2048-bit MODP Group 14 Prime
DH_PRIME_HEX = (
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1"
    "29024E088A67CC74020BBEA63B139B22514A08798E3404DD"
    "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245"
    "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
    "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D"
    "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F"
    "83655D23DCA3AD961C62F356208552BB9ED529077096966D"
    "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
    "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9"
    "DE2BCBF6955817183995497CEA956AE515D2261898FA0510"
    "15728E5A8AACAA68FFFFFFFFFFFFFFFF"
)
DH_PRIME = int(DH_PRIME_HEX, 16)
DH_GENERATOR = 2
P_MINUS_ONE = DH_PRIME - 1

POLY1305_P = (1 << 130) - 5
MOD_2_128 = 1 << 128


def generate_dh_keypair() -> Tuple[int, bytes]:
    priv = int.from_bytes(secrets.token_bytes(32), "big")
    if priv < 2:
        priv = 2
    if priv >= P_MINUS_ONE:
        priv %= P_MINUS_ONE
    pub = pow(DH_GENERATOR, priv, DH_PRIME)
    return priv, pub.to_bytes(256, "big")


def compute_dh_shared_secret(priv: int, peer_pub_hex: str) -> bytes:
    peer_pub_bytes = bytes.fromhex(peer_pub_hex.strip())
    peer_pub = int.from_bytes(peer_pub_bytes, "big")
    if not (1 < peer_pub < P_MINUS_ONE):
        raise ValueError("Invalid DH public key")
    shared = pow(peer_pub, priv, DH_PRIME)
    return shared.to_bytes(256, "big")


def sha256(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def hmac_sha256(key: bytes, data: bytes) -> bytes:
    return hmac.new(key, data, hashlib.sha256).digest()


def hmac_sha256_hex(key: bytes, data: bytes) -> str:
    return hmac.new(key, data, hashlib.sha256).hexdigest()


def constant_time_equals(a: bytes, b: bytes) -> bool:
    return hmac.compare_digest(a, b)


def hkdf_sha256(ikm: bytes, salt: bytes, info: bytes, length: int) -> bytes:
    actual_salt = salt if salt else b"\x00" * 32
    prk = hmac_sha256(actual_salt, ikm)
    out = bytearray()
    t = b""
    counter = 1
    while len(out) < length:
        t = hmac_sha256(prk, t + info + bytes([counter]))
        out.extend(t)
        counter += 1
    return bytes(out[:length])


def compute_pairing_sas_code(dh_secret: bytes, node_a: str, node_b: str) -> str:
    ordered = "|".join(sorted([node_a, node_b]))
    derived = hkdf_sha256(
        ikm=dh_secret,
        salt=b"TASKSHAPER_SAS_SALT_V1",
        info=f"SAS|{ordered}".encode("utf-8"),
        length=4,
    )
    num = int.from_bytes(derived, "big") & 0x7FFFFFFF
    return f"{num % 1_000_000:06d}"


def derive_permanent_shared_secret(dh_secret: bytes, node_a: str, node_b: str) -> bytes:
    ordered = "|".join(sorted([node_a, node_b]))
    return hkdf_sha256(
        ikm=dh_secret,
        salt=b"TASKSHAPER_PAIR_SALT_V1",
        info=f"PEER_SECRET|{ordered}".encode("utf-8"),
        length=32,
    )


def derive_session_key(
    shared_secret: bytes,
    dh_shared: bytes,
    nonce_a: bytes,
    nonce_b: bytes,
) -> bytes:
    ikm = dh_shared + nonce_a + nonce_b
    return hkdf_sha256(
        ikm=ikm,
        salt=shared_secret,
        info=b"TASKSHAPER_SESSION_V1",
        length=32,
    )


def make_frame_nonce(direction_tag4: str, seq: int) -> bytes:
    if len(direction_tag4) != 4:
        raise ValueError("Direction tag must be 4 ASCII chars")
    return direction_tag4.encode("ascii") + struct.pack("<q", seq)


# ── RFC 8439 ChaCha20-Poly1305 AEAD ──


def _rotl32(v: int, c: int) -> int:
    return ((v << c) & 0xFFFFFFFF) | (v >> (32 - c))


def _qr(x: list, a: int, b: int, c: int, d: int) -> None:
    x[a] = (x[a] + x[b]) & 0xFFFFFFFF
    x[d] = _rotl32(x[d] ^ x[a], 16)
    x[c] = (x[c] + x[d]) & 0xFFFFFFFF
    x[b] = _rotl32(x[b] ^ x[c], 12)
    x[a] = (x[a] + x[b]) & 0xFFFFFFFF
    x[d] = _rotl32(x[d] ^ x[a], 8)
    x[c] = (x[c] + x[d]) & 0xFFFFFFFF
    x[b] = _rotl32(x[b] ^ x[c], 7)


def _chacha20_block(key: bytes, counter: int, nonce: bytes) -> bytes:
    if len(key) != 32:
        raise ValueError("ChaCha20 key must be 32 bytes")
    if len(nonce) != 12:
        raise ValueError("ChaCha20 nonce must be 12 bytes")

    k = struct.unpack("<8I", key)
    n = struct.unpack("<3I", nonce)
    state = [
        0x61707865, 0x3320646E, 0x79622D32, 0x6B206574,
        k[0], k[1], k[2], k[3],
        k[4], k[5], k[6], k[7],
        counter & 0xFFFFFFFF,
        n[0], n[1], n[2],
    ]
    w = list(state)
    for _ in range(10):
        _qr(w, 0, 4, 8, 12)
        _qr(w, 1, 5, 9, 13)
        _qr(w, 2, 6, 10, 14)
        _qr(w, 3, 7, 11, 15)
        _qr(w, 0, 5, 10, 15)
        _qr(w, 1, 6, 11, 12)
        _qr(w, 2, 7, 8, 13)
        _qr(w, 3, 4, 9, 14)

    res = [(w[i] + state[i]) & 0xFFFFFFFF for i in range(16)]
    return struct.pack("<16I", *res)


def _chacha20_xor(key: bytes, initial_counter: int, nonce: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    counter = initial_counter
    offset = 0
    while offset < len(data):
        block = _chacha20_block(key, counter, nonce)
        chunk_len = min(64, len(data) - offset)
        for i in range(chunk_len):
            out[offset + i] = data[offset + i] ^ block[i]
        offset += chunk_len
        counter += 1
    return bytes(out)


def _poly1305_mac(msg: bytes, otk32: bytes) -> bytes:
    r_bytes = bytearray(otk32[:16])
    r_bytes[3] &= 15
    r_bytes[7] &= 15
    r_bytes[11] &= 15
    r_bytes[15] &= 15
    r_bytes[4] &= 252
    r_bytes[8] &= 252
    r_bytes[12] &= 252

    r = int.from_bytes(r_bytes, "little")
    s = int.from_bytes(otk32[16:32], "little")

    acc = 0
    for offset in range(0, len(msg), 16):
        chunk = msg[offset : offset + 16]
        n = int.from_bytes(chunk + b"\x01", "little")
        acc = ((acc + n) * r) % POLY1305_P

    acc = (acc + s) % MOD_2_128
    return acc.to_bytes(16, "little")


def _build_aead_mac_data(aad: bytes, ciphertext: bytes) -> bytes:
    aad_pad = (16 - (len(aad) % 16)) % 16
    ct_pad = (16 - (len(ciphertext) % 16)) % 16
    return (
        aad
        + (b"\x00" * aad_pad)
        + ciphertext
        + (b"\x00" * ct_pad)
        + struct.pack("<QQ", len(aad), len(ciphertext))
    )


def aead_encrypt(key: bytes, nonce: bytes, plaintext: bytes, aad: bytes = b"") -> bytes:
    otk = _chacha20_block(key, 0, nonce)[:32]
    ciphertext = _chacha20_xor(key, 1, nonce, plaintext)
    mac_data = _build_aead_mac_data(aad, ciphertext)
    tag = _poly1305_mac(mac_data, otk)
    return ciphertext + tag


def aead_decrypt(key: bytes, nonce: bytes, ciphertext_and_tag: bytes, aad: bytes = b"") -> bytes:
    if len(ciphertext_and_tag) < 16:
        raise ValueError("Ciphertext too short")
    ciphertext = ciphertext_and_tag[:-16]
    received_tag = ciphertext_and_tag[-16:]

    otk = _chacha20_block(key, 0, nonce)[:32]
    mac_data = _build_aead_mac_data(aad, ciphertext)
    expected_tag = _poly1305_mac(mac_data, otk)

    if not constant_time_equals(expected_tag, received_tag):
        raise PermissionError("ChaCha20-Poly1305 authentication failed")
    return _chacha20_xor(key, 1, nonce, ciphertext)
