# KDE Connect vs Quick Share/AirDrop: milestone 1 findings (Dec 9, 2026)

Read-only check over USB adb, KDE Connect 1.36.0 (uid 10448). Raw dumps on the Mac in
~/springboard.vn/fold-mac-sync-diag/ (SUMMARY.md first).

## What KDE Connect holds
- One MulticastLock (`kdeConnectMdnsMulticastLock`). No high-perf/low-latency WifiLock, no wake locks.
  Google Play services and adb also hold multicast locks permanently, so the lock alone is an unlikely cause.
- mDNS: advertises `<id>._kdeconnect._udp` and runs discovery for `_kdeconnect._udp.local` on wlan0,
  restarting both (and re-taking the lock) on every network change (9 times in 14 minutes).
- Always-listening UDP + TCP sockets on port 1716 (dual-stack).
- Foreground service (connectedDevice) and a notification listener.
- Nothing on Bluetooth, Wi-Fi Direct or Wi-Fi Aware.

## What Quick Share did during a share to the Mac
- On opening, Android disabled Wi-Fi auto-join and dropped the 5 GHz connection; after the transfer it
  rejoined on 2.4 GHz. Happened on each Quick Share open.
- Wi-Fi Direct stayed disabled and Wi-Fi Aware had no users the whole time.
- KDE Connect only reacted to the drops (restarted discovery); it did not cause them.

## Conclusion so far
No lock explains the conflict. Remaining suspects are KDE Connect's persistent mDNS activity and the
port-1716 listeners on wlan0. Not yet confirmed: an A/B test (force-stop KDE Connect, share, capture logs;
then KDE Connect with discovery off) would settle it.

## Rules for this app
- Fold never advertises mDNS and never listens on a socket. LAN discovery (NsdManager) only on demand, stopped right after.
- No MulticastLock, WifiLock, Wi-Fi Direct/Aware, hotspot.
- BLE is the always-on channel.
