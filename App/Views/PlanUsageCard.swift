import SwiftUI

/// One limit of the plan and how much of it is used: the text names both numbers, the bar shows the share.
struct PlanMeter: Identifiable, Equatable {
    let id: String
    let text: String
    let used: Double
    let limit: Double
    /// The storage may pass its limit: the result of the last book is stored on top.
    var share: Double { limit > 0 ? min(1, max(0, used / limit)) : 1 }
    /// From here on the bar takes the colour of a warning.
    var nearlyUsed: Bool { share >= 0.8 }

    /// What the account has used, by the last answers of the backend. Empty for a guest, for an operator and before the first
    /// answer. The synchronization hours come with Premium; without it the storage counts only while the cloud keeps something.
    static func all(allowance: LibraryAllowance?, usage: AlignmentUsage?) -> [PlanMeter] {
        guard let allowance else { return [] }
        var meters: [PlanMeter] = []
        if let requests = allowance.modelRequests {
            meters.append(PlanMeter(id: "requests",
                                    text: AppLanguage.format(allowance.premium ? "Requests this month: %d of %d" : "Free requests: %d of %d",
                                                             requests.used, requests.limit),
                                    used: Double(requests.used), limit: Double(requests.limit)))
        }
        guard let usage else { return meters }
        if allowance.premium {
            meters.append(PlanMeter(id: "hours",
                                    text: AppLanguage.format("Synchronization hours this month: %@ of %d", usage.hoursUsedText, usage.hoursLimit),
                                    used: Double(usage.audioSeconds.used), limit: Double(usage.audioSeconds.limit)))
        }
        if allowance.premium || usage.storageBytes.used > 0 {
            meters.append(PlanMeter(id: "storage",
                                    text: AppLanguage.format("Your books in the cloud: %@ of %@", AlignmentUsage.size(usage.storageBytes.used),
                                                             AlignmentUsage.size(usage.storageBytes.limit)),
                                    used: Double(usage.storageBytes.used), limit: Double(usage.storageBytes.limit)))
        }
        return meters
    }
}

/// The limits of the plan at the top of Activity. It shows what `PremiumModel` last loaded; the screen around it asks for more.
struct PlanUsageCard: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var model = PremiumModel.shared

    var body: some View {
        let meters = PlanMeter.all(allowance: model.allowance, usage: model.usage)
        if !meters.isEmpty {
            VStack(alignment: .leading, spacing: 16) {
                WholeWords(AppLanguage.text(model.premium ? "Premium limits" : "Free plan limits")).font(.headline)
                    .accessibilityAddTraits(.isHeader)
                ForEach(meters) { row($0) }
                if model.premium, let usage = model.usage {
                    WholeWords(AppLanguage.format("New requests and hours start on %@.", Self.day(usage.hoursResetAt)))
                        .font(.caption).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("activity.limits.reset")
                }
            }
            .padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 22))
        }
    }

    private func row(_ meter: PlanMeter) -> some View {
        let color = meter.nearlyUsed ? Theme.Answer.negativeText : Theme.accent
        let line = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
        return VStack(alignment: .leading, spacing: 8) {
            line {
                WholeWords(meter.text).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                // Rounded down: 100% means that nothing is left.
                Text((floor(meter.share * 100) / 100).formatted(.percent.precision(.fractionLength(0)).locale(Locale(identifier: AppLanguage.current))))
                    .font(.subheadline.bold()).monospacedDigit().foregroundStyle(color)
            }
            GeometryReader { proxy in
                ZStack(alignment: .leading) {
                    Capsule().fill(Theme.divider)
                    // A little used is still seen as used.
                    if meter.used > 0 { Capsule().fill(color).frame(width: max(8, proxy.size.width * meter.share)) }
                }
            }.frame(height: 8).accessibilityHidden(true)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("activity.limit.\(meter.id)")
    }

    private static func day(_ seconds: Int) -> String {
        Date(timeIntervalSince1970: TimeInterval(seconds)).formatted(.dateTime.day().month(.wide).locale(Locale(identifier: AppLanguage.current)))
    }
}
