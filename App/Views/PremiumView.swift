import StoreKit
import SwiftUI

/// Used free limits of the signed-in account, what Premium adds and, when the backend sells it, the subscription.
struct PremiumView: View {
    /// Set when the learner was stopped by a limit.
    var limit: LibraryLimit? = nil
    /// The catalog id of the book that stayed closed (`LibraryLimit.premiumEnded`).
    var book: String? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var account = AccountModel.shared
    @State private var model = PremiumModel.shared
    @State private var managesSubscription = false

    var body: some View {
        ScrollViewReader { scroll in form
            // The answer to a purchase stands above the plans, and is brought into view at large text sizes too.
            .onChange(of: model.message) { _, message in if message != nil { withAnimation { scroll.scrollTo(Self.messageID, anchor: .center) } } }
        }
        .announcesError(model.message)
        .nativeForm()
        .navigationTitle("Premium")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(model.busy)
        .overlay { if model.busy { ProgressView() } }
        .manageSubscriptionsSheet(isPresented: $managesSubscription)
        .task(id: account.profile.id) { await model.load() }
    }

    private static let messageID = "premium.message"

    private var form: some View {
        Form { Group {
            if let limit, !model.premium {
                Section {
                    Text(limit.localizedDescription).accessibilityIdentifier("premium.limit")
                    if limit == .premiumEnded || limit == .premiumCheckNeeded {
                        Text(AppLanguage.text("Your reading progress and words are kept."))
                            .font(.footnote).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("premium.kept")
                    }
                    // A free place that is still there keeps the book: the page closes and the book opens.
                    if limit == .premiumEnded, let book, (model.allowance?.catalogBooks.remaining ?? 0) > 0 {
                        Button(AppLanguage.text("Keep this book for free")) { Task { if await model.keep(book) { dismiss() } } }
                            .accessibilityIdentifier("premium.keep")
                    }
                }
            }
            if account.profile.isGuest, !model.signedIn { AccountSection() }
            if model.premium { activeSection } else if let allowance = model.allowance {
                Section {
                    row("Catalog books", allowance.catalogBooks)
                    row("Own books", allowance.personalBooks)
                    if let requests = allowance.modelRequests { row("Contextual translations", requests) }
                } header: { Text(AppLanguage.text("Free limits used")) }
            } else if model.loading, model.signedIn || !account.profile.isGuest {
                // No header: whether these are the free limits or Premium is what the page is waiting for.
                Section {
                    HStack { ProgressView(); Text(AppLanguage.text("Loading…")) }
                        .foregroundStyle(Theme.textSecondary)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("premium.loading")
                }
            }
            Section {
                Text(AppLanguage.text("The whole catalog, any number of own books and 20 hours of audio synchronization a month."))
                Text(AppLanguage.text("5000 contextual translations, explanations and questions a month."))
                Text(AppLanguage.text("Of these, up to 30 questions about sentences a day."))
                if let message = model.message {
                    Text(message).font(.caption).foregroundStyle(.orange).accessibilityIdentifier(Self.messageID).id(Self.messageID)
                }
                if model.loadFailed {
                    Button(AppLanguage.text("Try again")) { Task { await model.load() } }.accessibilityIdentifier("premium.reload")
                }
                if model.unconfirmed {
                    Button(AppLanguage.text("Check the purchase again")) { Task { await model.retry() } }
                        .accessibilityIdentifier("premium.retry")
                }
                if model.onSale, !model.premium { offer }
            } header: { Text("Premium") } footer: { footer }
            Section {
                Text(AppLanguage.text("3 catalog books and 3 own books, for all time. Books you delete still count."))
                Text(AppLanguage.text("100 contextual translations, explanations and questions, for all time."))
                Text(AppLanguage.text("Of these, up to 30 questions about sentences a day."))
                Text(AppLanguage.text("The reader, dictionary, practice and on-device translation have no limits."))
            } header: { Text(AppLanguage.text("Free")) }
        }.themeRows() }
    }

    private var activeSection: some View {
        Section {
            Label(AppLanguage.text("Premium is active"), systemImage: "checkmark.seal").accessibilityIdentifier("premium.active")
            if let expires = model.allowance?.premiumExpiresAt {
                LabeledContent(AppLanguage.text("Paid until"), value: Date(timeIntervalSince1970: TimeInterval(expires))
                    .formatted(.dateTime.day().month(.wide).year().locale(Locale(identifier: AppLanguage.current))))
            }
            if let requests = model.allowance?.modelRequests { row("Contextual translations this month", requests) }
            if model.onSale {
                Button(AppLanguage.text("Manage subscription")) { managesSubscription = true }
            }
        }
    }

    @ViewBuilder private var offer: some View {
        // A purchase that is paid and not confirmed is not sold again.
        ForEach(model.unconfirmed ? [] : model.plans) { plan in
            let button = Button { Task { await model.buy(plan) } } label: {
                VStack(spacing: 2) {
                    Text(title(plan))
                    if let monthly = plan.monthlyPrice { Text(AppLanguage.format("%@ a month", monthly)).font(.caption) }
                }
                .multilineTextAlignment(.center).frame(maxWidth: .infinity)
            }
            .accessibilityIdentifier(plan.period == .year ? "premium.buy.yearly" : "premium.buy.monthly")
            if plan.period == .year { button.nativePrimaryAction() } else { button.nativeSecondaryAction() }
        }
        .listRowSeparator(.hidden)
        Button(AppLanguage.text("Restore purchases")) { Task { await model.restore() } }
            .accessibilityIdentifier("premium.restore")
    }

    @ViewBuilder private var footer: some View {
        if model.onSale, !model.premium {
            Text(AppLanguage.text("The subscription renews automatically at the same price until you cancel it. Cancel at least a day before the period ends in your App Store settings."))
        } else if model.allowance != nil, !model.premium {
            Text(AppLanguage.text("Premium is not on sale yet."))
        }
    }

    private func title(_ plan: PremiumPlan) -> String {
        AppLanguage.format(plan.period == .year ? "%@ a year" : "%@ a month", plan.price)
    }

    private func row(_ title: String, _ shelf: LibraryAllowance.Shelf) -> some View {
        LabeledContent(AppLanguage.text(title), value: AppLanguage.format("%d of %d", shelf.used, shelf.limit))
    }
}

/// Beside a failure that only Premium fixes (`ContextAnalysisError.needsPremium`), instead of "Retry". `retry` runs when the page
/// closes with Premium active.
struct PremiumOfferButton: View {
    let identifier: String
    let retry: () -> Void
    @State private var limit: LibraryLimit?

    var body: some View {
        Button("Get Premium", systemImage: "checkmark.seal") { limit = .modelRequests }
            .accessibilityIdentifier(identifier)
            .premiumOfferSheet($limit, retry: retry)
            .modifier(FirstPremiumOffer(needed: true, retry: retry))
    }
}

/// The first failure for want of Premium after the app starts opens the page by itself; later ones leave it to the button.
private struct FirstPremiumOffer: ViewModifier {
    let needed: Bool
    let retry: () -> Void
    @State private var limit: LibraryLimit?
    @MainActor private static var shown = false

    func body(content: Content) -> some View {
        content
            .premiumOfferSheet($limit, retry: retry)
            .onChange(of: needed, initial: true) { _, needed in
                guard needed, !Self.shown else { return }
                Self.shown = true
                limit = .modelRequests
            }
    }
}

extension View {
    /// For a sheet whose button may stand below its edge: a form does not create that row, so the page opens from the sheet itself.
    func firstPremiumOffer(when needed: Bool, retry: @escaping () -> Void) -> some View {
        modifier(FirstPremiumOffer(needed: needed, retry: retry))
    }

    /// `retry` runs when the page closes with Premium active: the request that Premium was needed for is sent again.
    func premiumOfferSheet(_ limit: Binding<LibraryLimit?>, retry: @escaping () -> Void) -> some View {
        libraryLimitSheet(limit)
            .onChange(of: limit.wrappedValue) { _, value in if value == nil, PremiumModel.shared.premium { retry() } }
    }

    /// Shows the limits screen when a limit stopped the learner. `book` is the catalog id of a book that stayed closed.
    /// `closed` runs when the page has gone, so another sheet can open.
    func libraryLimitSheet(_ limit: Binding<LibraryLimit?>, book: String? = nil, closed: (() -> Void)? = nil) -> some View {
        sheet(item: limit, onDismiss: closed) { value in
            NavigationStack {
                PremiumView(limit: value, book: book)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(AppLanguage.text("Done")) { limit.wrappedValue = nil }.accessibilityIdentifier("premium.done")
                        }
                    }
            }
        }
    }
}
