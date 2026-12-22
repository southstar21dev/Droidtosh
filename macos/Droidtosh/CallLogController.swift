import Foundation
import DroidsyncKit

/// Owns the phone's call log as paged in from the phone.
@MainActor
final class CallLogController: ObservableObject {
    @Published private(set) var entries: [DSCallLogEntry] = []
    @Published private(set) var hasMore = false

    /// A refresh was asked for: the next page replaces the list. Until it comes (never, while the phone is
    /// away) the calls already here stay.
    private var refreshing = false

    private let send: (DSEnvelope) -> Void

    init(send: @escaping (DSEnvelope) -> Void) {
        self.send = send
    }

    func handle(_ envelope: DSEnvelope) {
        guard case .calllogPage(let page)? = envelope.payload else { return }
        hasMore = page.hasMore_p
        if refreshing {
            refreshing = false
            entries = []
        }
        var seen = Set(entries.map(\.id))
        for entry in page.entries where seen.insert(entry.id).inserted {
            entries.append(entry)
        }
    }

    func request(reset: Bool = false) {
        if reset { refreshing = true }
        sendRequest(offset: reset ? 0 : entries.count)
    }

    func loadMore() {
        refreshing = false
        sendRequest(offset: entries.count)
    }

    func reset() {
        refreshing = false
        entries = []
        hasMore = false
    }

    private func sendRequest(offset: Int) {
        var request = DSCallLogRequest()
        request.offset = UInt32(offset)
        request.limit = 50
        send(protocolEnvelope(.calllogRequest(request)))
    }
}
