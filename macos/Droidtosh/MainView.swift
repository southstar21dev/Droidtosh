import SwiftUI
import DroidsyncKit

/// The main window's sections. Each page carries its own options; the Settings window keeps
/// only General and Updates.
enum MainSection: String, CaseIterable, Identifiable {
    case home
    case notifications
    case calls
    case files
    case connection

    var id: String { rawValue }

    var title: String {
        switch self {
        case .home: return "Home"
        case .notifications: return "Notifications"
        case .calls: return "Calls"
        case .files: return "Files"
        case .connection: return "Connection"
        }
    }

    var symbol: String {
        switch self {
        case .home: return "house"
        case .notifications: return "bell"
        case .calls: return "phone"
        case .files: return "folder"
        case .connection: return "arrow.left.arrow.right"
        }
    }
}

struct MainView: View {
    @ObservedObject var model: AppModel
    @State private var selection: MainSection?
    @State private var showsPairing = false
    @Environment(\.openSettings) private var openSettings
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(model: AppModel, initialSection: MainSection = .home) {
        self.model = model
        _selection = State(initialValue: initialSection)
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $selection) {
                Section {
                    SidebarPhoneCard(model: model)
                        .listRowInsets(EdgeInsets(top: 0, leading: 2, bottom: 10, trailing: 2))
                        .listRowSeparator(.hidden)
                        .selectionDisabled()
                    sidebarRow(.home)
                    sidebarRow(.notifications)
                    sidebarRow(.calls)
                    sidebarRow(.files)
                }
                Section("This Mac") {
                    sidebarRow(.connection)
                }
            }
            .listStyle(.sidebar)
            .navigationSplitViewColumnWidth(min: 200, ideal: 228, max: 280)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                Button {
                    WindowActivation.present()
                    openSettings()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "gearshape")
                            .frame(width: 18)
                        Text("Settings")
                        Spacer()
                        Text("\u{2318},")
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .contentShape(Rectangle())
                }
                .buttonStyle(SidebarFooterButtonStyle())
                .padding(.horizontal, 10)
                .padding(.bottom, 10)
            }
        } detail: {
            // Fill the column first: empty states size to their content, and the surface would
            // otherwise paint only behind them.
            detail
                .scrollContentBackground(.hidden)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Brand.surface)
                .frame(minWidth: 620, minHeight: 520)
                .id(selection)
                // The old page goes at once and the new one fades in: a cross-fade showed both
                // pages on top of each other for a moment.
                .transition(.asymmetric(insertion: .opacity, removal: .identity))
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: selection)
        .environment(\.selectSection, { selection = $0 })
        .environment(\.showPairing, { showsPairing = true })
        .sheet(isPresented: $showsPairing) {
            SetupView(model: model, onDone: { showsPairing = false })
        }
    }

    private func sidebarRow(_ section: MainSection) -> some View {
        let selected = selection == section
        let ink: Color = selected ? Brand.onInk : .primary
        return Label {
            Text(section.title).foregroundStyle(ink)
        } icon: {
            Image(systemName: section.symbol).foregroundStyle(ink)
        }
            .badge(Text(badge(for: section) > 0 ? "\(badge(for: section))" : "").foregroundStyle(selected ? Brand.onInk.opacity(0.7) : Color.secondary))
            .tag(section)
            .listRowBackground(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(selected ? Brand.ink : Color.clear)
                    .padding(.horizontal, 10)
            )
    }

    private func badge(for section: MainSection) -> Int {
        switch section {
        case .files: return model.files.activeTransfers.count
        default: return 0
        }
    }

    @ViewBuilder
    private var detail: some View {
        switch selection ?? .home {
        case .home:
            HomeView(model: model)
        case .notifications:
            NotificationsView(model: model)
        case .calls:
            CallsView(model: model)
        case .files:
            FilesView(model: model)
        case .connection:
            ConnectionView(model: model)
        }
    }
}

private struct SidebarFooterButtonStyle: ButtonStyle {
    @State private var hovering = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(Color.primary.opacity(configuration.isPressed ? 0.1 : hovering ? 0.06 : 0))
            )
            .onHover { hovering = $0 }
            .animation(.easeOut(duration: 0.15), value: hovering)
    }
}

/// The paired phone at the top of the sidebar, as a plain header rather than a boxed card: the
/// phone's name (two lines when it is long), its state as a dot and a word, and its battery.
/// It is static on purpose; the animated Tether lives on the pages, so it is never shown twice.
private struct SidebarPhoneCard: View {
    @ObservedObject var model: AppModel
    @Environment(\.selectSection) private var selectSection
    @State private var hovering = false

    var body: some View {
        let status = DroidtoshStatus(statusText: model.connection.statusText)
        Button {
            selectSection(.home)
        } label: {
            HStack(alignment: .center, spacing: 10) {
                PhoneGlyph(status: status)
                VStack(alignment: .leading, spacing: 2) {
                    Text(phoneName)
                        .font(.system(size: 13, weight: .semibold))
                        .lineLimit(2)
                        .truncationMode(.middle)
                        .fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 8) {
                        Text(status.title)
                        if let battery {
                            Label {
                                Text(battery.text).monospacedDigit()
                            } icon: {
                                Image(systemName: battery.symbol)
                            }
                            .labelStyle(SidebarBatteryLabelStyle())
                        }
                    }
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Color.primary.opacity(hovering ? 0.06 : 0))
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .help("Show Home")
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityText(status))
    }

    private var phoneName: String {
        model.connection.connectedDevice ?? (model.pairing.isPaired ? "Your phone" : "No phone paired")
    }

    private var battery: (text: String, symbol: String)? {
        guard let device = model.device.status, model.device.phoneSupportsStatus || model.device.isStale,
              device.batteryPercent >= 0 else { return nil }
        return (PhoneStatusDisplay.batteryText(device), PhoneStatusDisplay.batterySymbol(device))
    }

    private func accessibilityText(_ status: DroidtoshStatus) -> String {
        var parts = ["Phone: \(phoneName)", status.title]
        if let battery { parts.append("battery \(battery.text)") }
        return parts.joined(separator: ", ")
    }
}

/// A phone outline in a soft circle, with the connection state as a dot on its corner: filled ink
/// when connected, an outline otherwise.
private struct PhoneGlyph: View {
    let status: DroidtoshStatus

    var body: some View {
        Image(systemName: "smartphone")
            .font(.system(size: 15, weight: .regular))
            .foregroundStyle(.primary)
            .frame(width: 32, height: 32)
            .background(Circle().fill(Color.primary.opacity(0.07)))
            .overlay(alignment: .bottomTrailing) {
                // Brand ink, not .primary: the sidebar's vibrancy greys out a .primary fill.
                Circle()
                    .fill(status == .connected ? Brand.ink : Color.clear)
                    .overlay(Circle().strokeBorder(Brand.ink.opacity(0.7), lineWidth: status == .connected ? 0 : 1.5))
                    .frame(width: 10, height: 10)
            }
            .accessibilityHidden(true)
    }
}

/// Icon after the text, small, for the battery in the sidebar header.
private struct SidebarBatteryLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 3) {
            configuration.title
            configuration.icon
                .font(.system(size: 10))
        }
    }
}

extension EnvironmentValues {
    /// Shows the setup and pairing sheet in the main window.
    @Entry var showPairing: () -> Void = {}
}
