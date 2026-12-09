import Foundation
import IOKit.ps

/// This Mac's internal battery, read from IOKit's power sources and watched for changes, so the
/// phone can show it in its connection notification (PROTOCOL-v2.md section 8.4).
@MainActor
final class MacBatteryMonitor {
    struct Reading: Equatable {
        let percent: Int
        let charging: Bool
    }

    /// The latest reading; nil on a Mac without a battery.
    private(set) var reading: Reading?
    var onChange: ((Reading?) -> Void)?

    private var runLoopSource: CFRunLoopSource?

    func start() {
        reading = Self.read()
        guard runLoopSource == nil else { return }
        let context = Unmanaged.passUnretained(self).toOpaque()
        guard let source = IOPSNotificationCreateRunLoopSource({ context in
            guard let context else { return }
            let monitor = Unmanaged<MacBatteryMonitor>.fromOpaque(context).takeUnretainedValue()
            MainActor.assumeIsolated { monitor.refresh() }
        }, context)?.takeRetainedValue() else { return }
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .defaultMode)
        runLoopSource = source
    }

    private func refresh() {
        let latest = Self.read()
        guard latest != reading else { return }
        reading = latest
        onChange?(latest)
    }

    static func read() -> Reading? {
        guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let sources = IOPSCopyPowerSourcesList(info)?.takeRetainedValue() as? [CFTypeRef] else { return nil }
        for source in sources {
            guard let description = IOPSGetPowerSourceDescription(info, source)?.takeUnretainedValue() as? [String: Any],
                  description[kIOPSTypeKey] as? String == kIOPSInternalBatteryType,
                  description[kIOPSIsPresentKey] as? Bool ?? true,
                  let current = description[kIOPSCurrentCapacityKey] as? Int,
                  let capacity = description[kIOPSMaxCapacityKey] as? Int, capacity > 0 else { continue }
            let percent = min(100, max(0, Int((Double(current) / Double(capacity) * 100).rounded())))
            let onPower = description[kIOPSPowerSourceStateKey] as? String == kIOPSACPowerValue
            let charging = description[kIOPSIsChargingKey] as? Bool ?? false
            let charged = description[kIOPSIsChargedKey] as? Bool ?? false
            return Reading(percent: percent, charging: charging || (onPower && charged))
        }
        return nil
    }
}
