# Unlocking the Mac from the watch

A feature of FoldSync: its Galaxy Watch app (`android/watch`) and its Mac app. Nothing goes through the Fold.
While the locked Mac's lock screen is showing, a watch nearby has a notification with Unlock; the Mac unlocks after
a tap. The watch can lock the Mac again, and optionally the Mac locks when the watch leaves.

## How the Mac unlocks

macOS has no API for unlocking a session. FoldSync keeps the login password in the keychain (this device only) and
types it into the lock screen, which needs the Accessibility permission. Consequences:

- Software running as the user may be able to read the password from the keychain. The Mac's own Apple Watch unlock doesn't have this weakness.
- It can't unlock FileVault at startup, or a session that was locked before FoldSync started.
- The password is typed only while the session is locked and a password field has the keyboard, both checked
  before every character. It is submitted once per lock, so a wrong password can't cause a lockout.

Locking uses `SACLockScreenImmediate` from the private login.framework, else Control-Command-Q.

## When the watch is asked

While the Mac is locked, its display is on or slept less than a minute ago, and the watch is near. The Mac connects at the first reading of the
chosen strength and asks once the median of the last 5 readings, over at least 0.6 s, reaches it. The watch then
keeps a notification with Unlock on it until it is answered; the app doesn't open. The Mac takes the question back
by disconnecting when it is unlocked another way, the display has slept for a minute, or the watch falls 12 dB below the chosen
strength. "Not now", and Lock Mac on the watch, keep it quiet until the next wake or lock. After 12 hours locked the
password has to be typed.

## Security

- The watch's P-256 key is in the Android Keystore with `setUnlockedDeviceRequired`, so it signs only while the
  watch is unlocked. The watch must have a PIN or pattern; without one it refuses to pair, and both screens say so. Off the wrist it locks once
  its screen turns off, and unlocking it on the charger counts as unlocked, so it can also answer from there. While
  the watch is locked it doesn't advertise, so the Mac doesn't wake it only to be refused. One UI freezes the watch app about 12 seconds after the screen turns off, foreground service or
  not. It has to be exempt from battery optimisation to answer then, and the Watch8 has no screen for that, only
  `adb shell cmd deviceidle whitelist +io.github.andrewhnn.foldsync`.
- The unlock proof is signed only after the tap, over a fresh 32-byte nonce and the Mac's key.
- Signal strength is not a distance measurement, and a relay between Mac and watch can defeat it. The tap is
  what stops that: a relayed question still has to be accepted by the wearer.
- "Attached" and "lock" signatures have their own prefixes and can't unlock.

## Protocol

GATT service `6b0f0101-5f2e-4d4c-9a51-46d0c0a51a00` on the watch. The Mac writes requests to `6b0f0102-…`; the
watch notifies replies on `6b0f0103-…`. One message per value: a type byte, then the fields. Keys are uncompressed
P-256 points (65 bytes), nonces 32 bytes, signatures ECDSA-SHA256 in DER. `||` is concatenation.

| Type | From | Fields | |
| --- | --- | --- | --- |
| `0x01` | Mac | version `0x01`, Mac key | Start pairing (only while the watch's pairing screen is open) |
| `0x02` | Watch | watch key, commitment | SHA256(`foldsync-unlock-commit-v1` \|\| watch key \|\| Mac key \|\| watch nonce) |
| `0x03` | Mac | Mac nonce | |
| `0x04` | Watch | watch nonce | The Mac checks the commitment; both show the code |
| `0x05` | Watch | | The wearer confirmed the code |
| `0x10` | Mac | nonce, signature of `foldsync-unlock-challenge-v1` \|\| nonce | Ask the wearer to unlock |
| `0x11` | Watch | signature of `foldsync-unlock-proof-v1` \|\| nonce \|\| Mac key | Unlock |
| `0x20` | Mac | nonce, signature of `foldsync-unlock-attach-v1` \|\| nonce | Open a relock session without asking |
| `0x21` | Watch | signature of `foldsync-unlock-attached-v1` \|\| nonce \|\| Mac key | |
| `0x22` | Watch | signature of `foldsync-unlock-lock-v1` \|\| nonce \|\| Mac key | Lock now; nonce of the open session |
| `0x1F` | Watch | reason byte | 1 not paired, 2 watch locked, 3 bad signature, 4 no screen lock, 5 not pairing, 6 failed, 7 declined |

The code is the first 4 bytes (big-endian) of SHA256(`foldsync-unlock-code-v1` || watch key || Mac key || Mac nonce
|| watch nonce), modulo 1,000,000. An unlock leaves the session open: for a minute, or as long as the Mac is
unlocked with "Lock when the watch leaves" on. The Mac then reads the signal every 3 s and locks after 10 s without
the watch, 12 dB below the chosen strength, unless someone used the Mac in the last 10 s.
