import StoreKit
import SwiftUI

/// What the signed-in account has used, what Premium adds and, when the backend sells it, the subscription. Every number of a
/// plan comes from the backend (`PlanLimits`); until it has answered once, the page names none.
struct PremiumView: View {
    /// Set when the learner was stopped by a limit.
    var limit: LibraryLimit? = nil
    @State private var account = AccountModel.shared
    @State private var model = PremiumModel.shared
    @State private var managesSubscription = false
    @State private var managesStorage = false
    /// The profile is an account and the backend no longer knows its session.
    @State private var sessionEnded = false

    var body: some View {
        if AppUpdateGate.shared.required {
            UpdateRequiredView().navigationTitle("Premium").navigationBarTitleDisplayMode(.inline)
        } else { page }
    }

    private var page: some View {
        ScrollViewReader { scroll in form
            // The answer to a purchase stands above the plans, and is brought into view at large text sizes too.
            // Bought from the plans below, Premium shows as active at the top of the page.
            .onChange(of: model.premium) { _, premium in if premium { withAnimation { scroll.scrollTo(Self.activeID, anchor: .top) } } }
            .onChange(of: model.message) { _, message in if message != nil { withAnimation { scroll.scrollTo(Self.messageID, anchor: .center) } } }
        }
        .announcesError(model.message)
        .nativeForm()
        .navigationTitle("Premium")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(model.busy)
        .overlay { if model.busy { ProgressView() } }
        .manageSubscriptionsSheet(isPresented: $managesSubscription)
        // A book deleted there has freed storage.
        .sheet(isPresented: $managesStorage, onDismiss: { Task { await model.loadUsage() } }) { CloudStorageView() }
        .task(id: account.profile.id) { await reload() }
    }

    private static let messageID = "premium.message"
    private static let activeID = "premium.active"

    private func reload() async {
        await model.load()
        guard !Task.isCancelled else { return }
        sessionEnded = !account.profile.isGuest && !model.signedIn
        await model.loadUsage()
    }

    /// Settings has the same button; whoever came here to buy or to see the limits should not have to look for it there.
    @ViewBuilder private var sessionSection: some View {
        Section {
            Text(AppLanguage.text("The session has ended. Sign in again to restore the full library."))
                .accessibilityIdentifier("premium.session-ended")
            if let provider = account.profile.provider {
                Button(AppLanguage.text("Sign in again")) {
                    Task {
                        let profile = account.profile.id
                        await account.signIn(with: provider)
                        // Another account loads the page by itself.
                        if account.profile.id == profile { await reload() }
                    }
                }
                .accessibilityIdentifier("premium.sign-in-again")
            }
            if let message = account.message { Text(message).font(.caption).foregroundStyle(.orange) }
            if account.busy { ProgressView() }
        } header: { Text(AppLanguage.text("Account")) }
        .disabled(account.busy)
    }

    private var form: some View {
        Form { Group {
            // The synchronization hours are a limit of Premium itself; the others end with it.
            if let limit, !model.premium || limit == .alignmentHours {
                Section {
                    Text(limit.localizedDescription).accessibilityIdentifier("premium.limit")
                    if limit == .premiumEnded || limit == .premiumCheckNeeded {
                        Text(AppLanguage.text("Your reading progress and words are kept."))
                            .font(.footnote).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("premium.kept")
                    }
                }
            }
            if account.profile.isGuest, !model.signedIn { AccountSection() }
            if sessionEnded { sessionSection }
            if model.premium { activeSection } else if let requests = model.allowance?.modelRequests {
                Section {
                    Text(AppLanguage.format("Free requests: %d of %d", requests.used, requests.limit)).accessibilityIdentifier("premium.requests")
                    // Own books synchronized with Premium stay in the cloud after it ends, and can be deleted there.
                    if let usage = model.usage, usage.storageBytes.used > 0 { storage(usage) }
                }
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
                if let limits = model.limits {
                    Text(AppLanguage.format("The whole catalog, any number of own books and %d hours of audio synchronization a month.", limits.alignmentHours))
                        .accessibilityIdentifier("premium.gives")
                    Text(AppLanguage.format("%d contextual translations, explanations and questions a month.", limits.premiumRequests))
                    Text(AppLanguage.format("Up to %d GB of your own books in the cloud.", limits.storageGigabytes))
                } else {
                    Text(AppLanguage.text("The whole catalog and your own books")).accessibilityIdentifier("premium.gives")
                }
                // What a buyer has to know stands before the buttons of the purchase, in one row so the plans stay near.
                VStack(alignment: .leading, spacing: 6) {
                    Text(AppLanguage.text("Catalog books open while Premium is active. Your own books stay open after it ends."))
                    if let limits = model.limits {
                        Text(AppLanguage.format("Up to %d questions a day and %d GB of downloads a day.", limits.questionsPerDay, limits.downloadGigabytesPerDay))
                        Text(AppLanguage.format("A page of parallel text uses one request for every %d sentences.", limits.pageSentencesPerRequest))
                        Text(AppLanguage.format("A more precise translation of a phrase uses %d requests.", model.preciseTranslationRequests))
                    }
                }
                .font(.footnote).foregroundStyle(Theme.textSecondary)
                if let message = model.message {
                    Text(message).font(.caption).foregroundStyle(.orange).accessibilityIdentifier(Self.messageID).id(Self.messageID)
                }
                if model.loadFailed {
                    Button(AppLanguage.text("Try again")) { Task { await reload() } }.accessibilityIdentifier("premium.reload")
                }
                if model.unconfirmed {
                    Button(AppLanguage.text("Check the purchase again")) { Task { await model.retry() } }
                        .accessibilityIdentifier("premium.retry")
                }
                if model.onSale, !model.premium { offer }
            } header: { Text("Premium") } footer: { footer }
            Section {
                Text(AppLanguage.text("The books of the catalog marked “Free”."))
                if let limits = model.limits {
                    Text(AppLanguage.format("%d contextual translations, explanations and questions, for all time.", limits.trialRequests))
                }
                Text(AppLanguage.text("The reader, dictionary, practice and on-device translation have no limits."))
            } header: { Text(AppLanguage.text("Free")) }
        }.themeRows() }
    }

    private var activeSection: some View {
        Section {
            Label(AppLanguage.text("Premium is active"), systemImage: "checkmark.seal").accessibilityIdentifier(Self.activeID).id(Self.activeID)
            if let expires = model.allowance?.premiumExpiresAt {
                LabeledContent(AppLanguage.text("Paid until"), value: Date(timeIntervalSince1970: TimeInterval(expires))
                    .formatted(.dateTime.day().month(.wide).year().locale(Locale(identifier: AppLanguage.current))))
            }
            if let requests = model.allowance?.modelRequests {
                Text(AppLanguage.format("Requests this month: %d of %d", requests.used, requests.limit)).accessibilityIdentifier("premium.requests")
            }
            if let usage = model.usage {
                Text(AppLanguage.format("Synchronization hours this month: %@ of %d", usage.hoursUsedText, usage.hoursLimit))
                    .accessibilityIdentifier("premium.hours")
                storage(usage)
            }
            if model.onSale {
                Button(AppLanguage.text("Manage subscription")) { managesSubscription = true }
            }
        }
    }

    /// What the person's own books hold of the cloud storage, and the way to the list where one can be deleted.
    @ViewBuilder private func storage(_ usage: AlignmentUsage) -> some View {
        Text(AppLanguage.format("Your books in the cloud: %@ of %@", AlignmentUsage.size(usage.storageBytes.used), AlignmentUsage.size(usage.storageBytes.limit)))
            .accessibilityIdentifier("premium.storage")
        Button(AppLanguage.text("Manage cloud storage")) { managesStorage = true }.accessibilityIdentifier("premium.manage-storage")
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
}

/// Beside a failure that only Premium fixes (`ContextAnalysisError.needsPremium`), instead of "Retry". `retry` runs when the page
/// closes with Premium active. Premium is offered only while the backend sells it (`library.purchases`): otherwise the message
/// of the failure stands alone, with no button that leads nowhere.
struct PremiumOfferButton: View {
    let identifier: String
    let retry: () -> Void
    @State private var limit: LibraryLimit?
    @State private var model = PremiumModel.shared

    var body: some View {
        Group {
            if model.offered {
                Button("Get Premium", systemImage: "checkmark.seal") { limit = .modelRequests }
                    .accessibilityIdentifier(identifier)
                    .premiumOfferSheet($limit, retry: retry)
            }
        }
        .modifier(FirstPremiumOffer(needed: true, retry: retry))
    }
}

/// The first failure for want of Premium after the app starts opens the page by itself; later ones leave it to the button. The
/// failure may come before the app has asked what the account may buy, so that is asked for here.
private struct FirstPremiumOffer: ViewModifier {
    let needed: Bool
    let retry: () -> Void
    @State private var limit: LibraryLimit?
    @State private var model = PremiumModel.shared
    @MainActor private static var shown = false

    func body(content: Content) -> some View {
        content
            .premiumOfferSheet($limit, retry: retry)
            .task(id: needed) { if needed, model.allowance == nil { await model.refresh() } }
            .onChange(of: needed && model.offered, initial: true) { _, offered in
                guard offered, !Self.shown else { return }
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

    /// Shows the limits screen when a limit stopped the learner.
    func libraryLimitSheet(_ limit: Binding<LibraryLimit?>) -> some View {
        sheet(item: limit) { value in
            NavigationStack {
                PremiumView(limit: value)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(AppLanguage.text("Done")) { limit.wrappedValue = nil }.accessibilityIdentifier("premium.done")
                        }
                    }
            }
            .answerSheet(page: true, wholeAtOnce: true)
        }
    }
}
