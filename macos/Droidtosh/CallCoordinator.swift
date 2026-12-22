import AppKit
import Foundation
import DroidsyncKit

@MainActor
final class CallCoordinator {
    static let acceptID = "call.accept"
    static let declineID = "call.decline"
    static let muteID = "call.mute"
    static let endID = "call.end"

    private let center: CallCenter
    private let presenter: NotificationPresenter
    private let dedupCalls: DedupEngine
    private var send: ((DSEnvelope) -> Void)?
    private var ringtone: NSSound?
    private var ringTimer: Timer?
    /// Clears a VoIP call that has rung far longer than any real call; see `scheduleStaleRingCheck`.
    private var staleRingTimer: Timer?
    static let staleRingInterval: TimeInterval = 120

    private(set) var activeCall: CallSnapshot?
    var onActiveCallChanged: ((CallSnapshot?) -> Void)?
    var onActionSent: ((_ requestID: String, _ package: String) -> Void)?

    init(center: CallCenter, presenter: NotificationPresenter, dedupCalls: DedupEngine) {
        self.center = center
        self.presenter = presenter
        self.dedupCalls = dedupCalls
        center.onCallChanged = { [weak self] snapshot in
            self?.callChanged(snapshot)
        }
    }

    func attach(send: @escaping (DSEnvelope) -> Void) {
        self.send = send
    }

    func updateDedup(config: DedupConfig) {
        dedupCalls.update(config: config)
    }

    func apply(_ state: DSCallState) {
        DebugLog.log("call: apply id=\(DebugLog.tag(state.callID)) kind=\(state.kind) phase=\(state.phase) activeKind=\(String(describing: center.activeCall?.kind))")
        if center.shadowsVoIPCall(state) {
            // The center keeps a number-less outgoing call to show once the VoIP call ends.
            DebugLog.log("call: held back (number-less cellular during VoIP call)")
            center.apply(state)
            return
        }
        if center.mayDropAsVoIPDuplicate(state) {
            if let active = center.activeCall,
               active.kind == .cellular,
               active.phase == .active {
                DebugLog.log("call: dropped (cellular active guard)")
                return
            }
            if dedupCalls.shouldSuppress(androidPackage: state.packageName) {
                DebugLog.log("call: dropped (dedup calls) pkg=\(state.packageName)")
                return
            }
        }
        center.apply(state)
    }

    func reset() {
        center.reset()
    }

    func handleResponse(identifier: String) {
        guard let call = activeCall else { return }
        let action: DSCallActionType
        switch identifier {
        case Self.acceptID: action = .callActionAccept
        case Self.declineID: action = .callActionDecline
        case Self.muteID:
            guard call.kind != .voip else { return }
            suppressedRingCallID = call.id
            stopRingtone()
            action = .callActionMuteRing
        case Self.endID: action = .callActionEnd
        default: return
        }
        var request = DSCallAction()
        request.callID = call.id
        request.action = action
        request.requestID = UUID().uuidString
        DebugLog.log("call: action \(identifier) call=\(DebugLog.tag(call.id)) kind=\(call.kind)")
        onActionSent?(request.requestID, call.packageName)
        send?(protocolEnvelope(.callAction(request)))
    }

    private func callChanged(_ snapshot: CallSnapshot?) {
        DebugLog.log("call: changed id=\(snapshot.map { DebugLog.tag($0.id) } ?? "nil") phase=\(String(describing: snapshot?.phase))")
        activeCall = snapshot
        onActiveCallChanged?(snapshot)
        guard let snapshot else {
            stopRingtone()
            staleRingTimer?.invalidate()
            staleRingTimer = nil
            suppressedRingCallID = nil
            return
        }
        if let suppressed = suppressedRingCallID, suppressed != snapshot.id {
            suppressedRingCallID = nil
        }
        if snapshot.phase == .ringing {
            startRingtone(for: snapshot.id)
        } else {
            stopRingtone()
        }
        scheduleStaleRingCheck(snapshot)
    }

    /// Calling apps give up ringing within a minute or so. A VoIP call still "ringing" after two
    /// minutes means its end never reached this Mac (a notification the phone couldn't tell apart
    /// from a call, a dropped update), so the panel is taken down rather than left up for good.
    private func scheduleStaleRingCheck(_ snapshot: CallSnapshot) {
        staleRingTimer?.invalidate()
        staleRingTimer = nil
        guard snapshot.isVoIP, snapshot.phase == .ringing else { return }
        let callID = snapshot.id
        staleRingTimer = Timer.scheduledTimer(withTimeInterval: Self.staleRingInterval, repeats: false) { [weak self] _ in
            Task { @MainActor in
                guard let self, let call = self.center.activeCall, call.id == callID, call.phase == .ringing else { return }
                DebugLog.log("call: ringing for over \(Int(Self.staleRingInterval)) s, clearing id=\(DebugLog.tag(callID))")
                var missed = DSCallState()
                missed.callID = callID
                missed.kind = call.kind
                missed.packageName = call.packageName
                missed.direction = call.direction
                missed.phase = .missed
                missed.contactName = call.contactName
                self.center.apply(missed)
            }
        }
    }

    private var suppressedRingCallID: String?
    private var ringtoneCallID: String?

    private func startRingtone(for callID: String) {
        guard suppressedRingCallID != callID else { return }
        if ringtone == nil {
            let sound = NSSound(named: NSSound.Name("Submarine"))
            if sound == nil { NSSound.beep() }
            sound?.loops = true
            sound?.play()
            ringtone = sound
        }
        guard ringtoneCallID != callID else { return }
        ringtoneCallID = callID
        ringTimer?.invalidate()
        ringTimer = Timer.scheduledTimer(withTimeInterval: 45, repeats: false) { [weak self] _ in
            Task { @MainActor in
                guard let self,
                      self.activeCall?.id == callID,
                      self.activeCall?.phase == .ringing else { return }
                self.suppressedRingCallID = callID
                self.stopRingtone()
            }
        }
    }

    private func stopRingtone() {
        ringtone?.stop()
        ringtone = nil
        ringTimer?.invalidate()
        ringTimer = nil
        ringtoneCallID = nil
    }
}
