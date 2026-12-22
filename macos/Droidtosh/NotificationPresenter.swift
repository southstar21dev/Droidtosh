import AppKit
import UserNotifications
import DroidsyncKit

final class NotificationPresenter: NSObject, NotificationPresenting, UNUserNotificationCenterDelegate {
    var onResponse: ((_ key: String, _ identifier: String, _ replyText: String?, _ isDismiss: Bool) -> Void)?
    var attachmentProvider: ((String) -> URL?)?
    var onCopyCode: ((String) -> Void)?
    /// While set to a future date, phone notifications arrive quietly in Notification Center
    /// (no banner or sound) instead of as banners.
    var pausedUntil: Date?
    var onAuthorizationCompleted: (() -> Void)?

    /// Marks the Mac's own banners in `userInfo`.
    private static let localFlag = "local"
    private let center = UNUserNotificationCenter.current()
    private var categoriesByID: [String: UNNotificationCategory] = [:]

    func start() {
        center.delegate = self
        categoriesByID["clipboard.sendImage"] = UNNotificationCategory(
            identifier: "clipboard.sendImage",
            actions: [UNNotificationAction(identifier: "clipboard.sendImage", title: "Send", options: [])],
            intentIdentifiers: [],
            options: []
        )
        categoriesByID["update.available"] = UNNotificationCategory(
            identifier: "update.available",
            actions: [UNNotificationAction(identifier: "update.install", title: "Install", options: [])],
            intentIdentifiers: [],
            options: []
        )
        center.setNotificationCategories(Set(categoriesByID.values))
        center.requestAuthorization(options: [.alert, .sound]) { [weak self] _, _ in
            DispatchQueue.main.async {
                self?.onAuthorizationCompleted?()
            }
        }
        center.getNotificationSettings { settings in
            DebugLog.log("call: authorization status=\(settings.authorizationStatus.rawValue) alertStyle=\(settings.alertStyle.rawValue)")
        }
    }

    func refreshAuthorizationStatus(_ completion: @escaping (Bool?) -> Void) {
        center.getNotificationSettings { settings in
            switch settings.authorizationStatus {
            case .authorized, .provisional:
                completion(true)
            case .denied:
                completion(false)
            case .notDetermined:
                completion(nil)
            @unknown default:
                completion(nil)
            }
        }
    }

    func post(_ notification: PendingNotification) {
        let registersCategory = categoriesByID[notification.categoryIdentifier] == nil
        if registersCategory {
            categoriesByID[notification.categoryIdentifier] = makeCategory(for: notification)
            center.setNotificationCategories(Set(categoriesByID.values))
        }

        let content = UNMutableNotificationContent()
        content.title = notification.title
        content.body = notification.body
        content.subtitle = notification.subtitle
        content.categoryIdentifier = notification.categoryIdentifier
        let paused = pausedUntil.map { $0 > Date() } ?? false
        content.interruptionLevel = (notification.silent || paused) ? .passive : .active
        content.userInfo = ["key": notification.identifier]
        if let code = notification.verificationCode {
            content.userInfo["code"] = code
        }
        if let url = attachmentProvider?(notification.packageName) {
            let copy = FileManager.default.temporaryDirectory
                .appendingPathComponent("droidsync-attach-\(UUID().uuidString).png")
            let copied = (try? FileManager.default.copyItem(at: url, to: copy)) != nil
            if copied,
               let attachment = try? UNNotificationAttachment(identifier: "icon", url: copy, options: nil) {
                content.attachments = [attachment]
                DebugLog.log("icon: attach ok pkg=\(notification.packageName)")
            } else {
                DebugLog.log("icon: attach failed pkg=\(notification.packageName) copied=\(copied)")
            }
        }
        DebugLog.log("call: presenter.post id=\(DebugLog.tag(notification.identifier)) category=\(notification.categoryIdentifier)")
        let request = UNNotificationRequest(identifier: notification.identifier, content: content, trigger: nil)
        let add = { [center] in
            center.add(request) { error in
                if let error {
                    DebugLog.log("call: center.add ERROR id=\(DebugLog.tag(notification.identifier)) error=\(error)")
                } else {
                    DebugLog.log("call: center.add OK id=\(DebugLog.tag(notification.identifier))")
                }
            }
        }
        if registersCategory {
            // setNotificationCategories applies asynchronously; reading the categories
            // back waits for it, so the first notification of a category gets its buttons.
            center.getNotificationCategories { _ in add() }
        } else {
            add()
        }
    }

    func postLocal(title: String, body: String, identifier: String, categoryIdentifier: String? = nil) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        if let categoryIdentifier {
            content.categoryIdentifier = categoryIdentifier
        }
        content.userInfo = ["key": identifier, Self.localFlag: true]
        DebugLog.log("clipboard: presenter.postLocal id=\(DebugLog.tag(identifier))")
        center.add(UNNotificationRequest(identifier: identifier, content: content, trigger: nil)) { error in
            if let error {
                DebugLog.log("clipboard: center.add ERROR id=\(DebugLog.tag(identifier)) error=\(error)")
            } else {
                DebugLog.log("clipboard: center.add OK id=\(DebugLog.tag(identifier))")
            }
        }
    }

    func remove(identifiers: [String]) {
        DebugLog.log("call: presenter.remove \(identifiers.map(DebugLog.tag))")
        center.removeDeliveredNotifications(withIdentifiers: identifiers)
    }

    /// Removes every banner that came from the phone. The Mac's own (an available update, a received
    /// file) stay, and so does anything posted after this call: the list arrives asynchronously.
    func removeAll() {
        let now = Date()
        center.getDeliveredNotifications { [center] delivered in
            let fromPhone = delivered.filter {
                $0.date <= now && $0.request.content.userInfo[Self.localFlag] as? Bool != true
            }
            center.removeDeliveredNotifications(withIdentifiers: fromPhone.map(\.request.identifier))
        }
    }

    private func makeCategory(for notification: PendingNotification) -> UNNotificationCategory {
        let actions: [UNNotificationAction] = notification.actions.map { action in
            if action.isReply {
                return UNTextInputNotificationAction(
                    identifier: action.identifier,
                    title: action.title,
                    options: [],
                    textInputButtonTitle: "Send",
                    textInputPlaceholder: notification.replyPlaceholder
                )
            }
            return UNNotificationAction(identifier: action.identifier, title: action.title, options: [])
        }
        return UNNotificationCategory(
            identifier: notification.categoryIdentifier,
            actions: actions,
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        // Silent updates are posted as passive; keep them out of banners and sound
        // while the app is frontmost, as Notification Center does otherwise.
        if notification.request.content.interruptionLevel == .passive {
            completionHandler([.list])
        } else {
            completionHandler([.banner, .sound])
        }
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let key = response.notification.request.content.userInfo["key"] as? String
            ?? response.notification.request.identifier
        if response.actionIdentifier == UNNotificationDismissActionIdentifier {
            onResponse?(key, "", nil, true)
        } else if response.actionIdentifier == NotificationBridge.copyCodeIdentifier {
            if let code = response.notification.request.content.userInfo["code"] as? String {
                onCopyCode?(code)
            }
        } else if response.actionIdentifier == UNNotificationDefaultActionIdentifier {
            // Clicking a phone notification does nothing on the phone; the Mac's own banners show the
            // file or open the app they are about.
            if key.hasPrefix("file:") || key.hasPrefix("openapp:") { onResponse?(key, "", nil, false) }
        } else {
            let text = (response as? UNTextInputNotificationResponse)?.userText
            onResponse?(key, response.actionIdentifier, text, false)
        }
        completionHandler()
    }
}
