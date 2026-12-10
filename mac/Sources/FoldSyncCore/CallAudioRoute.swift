/// Which calls play on the Mac (protocol v5 call audio). Only calls answered on the Mac, or moved there with
/// "Move audio to Mac", get an `audio_offer`; every other call keeps its audio on the Fold.
public struct CallAudioRoute: Equatable {
    public private(set) var macCalls: Set<String> = []

    public init() {}

    /// Answer pressed on the Mac's call banner.
    public mutating func answeredOnMac(_ callId: String) { macCalls.insert(callId) }
    /// "Move audio to Mac" for a call already in progress.
    public mutating func moveToMac(_ callId: String) { macCalls.insert(callId) }
    /// "Move audio to Fold": the Mac stops streaming and does not offer again for this call.
    public mutating func moveToFold(_ callId: String) { macCalls.remove(callId) }
    /// The call ended (or calls were cleared).
    public mutating func ended(_ callId: String) { macCalls.remove(callId) }
    public mutating func clear() { macCalls.removeAll() }

    public func wantsMac(_ callId: String) -> Bool { macCalls.contains(callId) }

    /// Whether to send `audio_offer` for a call update.
    public func shouldOffer(callId: String, active: Bool, enabled: Bool, streaming: Bool) -> Bool {
        active && enabled && !streaming && wantsMac(callId)
    }
}
