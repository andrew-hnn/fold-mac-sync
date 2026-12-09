import Foundation

// TODO(milestone 5): LAN transport, per docs/protocol.md "LAN transport".
//
// - The Mac advertises `_foldsync._tcp` via Bonjour and listens on that port, TXT record
//   `id=<macDeviceId>`. Plan: Network.framework `NWListener(using: .tcp)` with
//   `listener.service = NWListener.Service(type: FoldSyncProtocol.LAN.bonjourType,
//   txtRecord: NWTXTRecord(["id": deviceId]))`. Needs NSLocalNetworkUsageDescription and
//   NSBonjourServices (["_foldsync._tcp"]) in Info.plist.
// - The Fold never listens. It resolves the service with NsdManager when BLE is unavailable or a
//   payload is too large for BLE, connects, sends, reads queued Mac->Fold messages, and closes
//   within a few seconds.
// - Framing: `[length u32 big-endian][envelope]`, same envelope as BLE (no chunking).
//   Connection idle timeout 5 s (FoldSyncProtocol.LAN.idleTimeout).
// - Mac->Fold over LAN only on a Fold-opened connection: queue outgoing envelopes here and flush
//   them when the Fold connects. Incoming envelopes go to the same handler as BLE
//   (AppState.handleEnvelope), whose id dedup drops copies that also arrived over BLE.
// - No long-lived sockets on the Fold side; the Mac just closes idle connections.

/// Placeholder so the app compiles with the intended shape. Not wired up yet.
final class LanTransport {
    var onEnvelope: ((Data) -> Void)?

    private(set) var pendingToFold: [Data] = []

    func start(deviceId: String) {
        // TODO(milestone 5): start NWListener + Bonjour advertisement.
    }

    func stop() {
        // TODO(milestone 5): cancel listener and connections.
    }

    /// Queues an envelope until the Fold opens a connection.
    func enqueue(envelope: Data) {
        pendingToFold.append(envelope)
    }
}
