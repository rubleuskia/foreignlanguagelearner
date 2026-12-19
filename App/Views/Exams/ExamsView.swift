import SafariServices
import SwiftUI

@MainActor
struct ExamsNavigationView: View {
    @StateObject private var store = ExamStore()
    @State private var search = ""
    @State private var openedPage: ExamWebPage?
    private let web = ExamWebConfiguration.current

    var body: some View {
        NavigationStack {
            ScrollView {
              LazyVStack(alignment: .leading, spacing: 22) {
                Text(AppLanguage.text("Original exam papers with interactive tasks and recordings."))
                    .font(.subheadline).foregroundStyle(.secondary)
                if store.isLoading && store.catalog.isEmpty { ProgressView(AppLanguage.text("Loading exams…")) }
                if let error = store.errorMessage { Text(error).foregroundStyle(.red) }
                if !store.isLoading && store.catalog.isEmpty {
                    ContentUnavailableView {
                        Label(AppLanguage.text("No exams available"), systemImage: "doc.text.magnifyingglass")
                    } description: {
                        Text(AppLanguage.text("Sign in to your cloud library in Settings, then refresh the exam catalog."))
                    } actions: {
                        Button(AppLanguage.text("Refresh")) { Task { await store.loadCatalog() } }
                    }
                }
                let groups = ExamCatalogGroup.groups(store.catalog, search: search)
                if groups.isEmpty && !store.catalog.isEmpty {
                    ContentUnavailableView.search(text: search)
                }
                ForEach(groups) { group in
                    VStack(alignment: .leading, spacing: 14) {
                        HStack(spacing: 12) {
                            Text(group.level).font(.title2.bold()).foregroundStyle(.tint)
                            VStack(alignment: .leading, spacing: 3) {
                                Label(AppLanguage.text(group.audience == "adults" ? "Adults" : "Children and teenagers"),
                                      systemImage: group.audience == "adults" ? "person" : "figure.2.and.child.holdinghands")
                                    .font(.headline)
                                Text(AppLanguage.format("%d exams", group.exams.count)).font(.caption).foregroundStyle(.secondary)
                            }
                        }.accessibilityElement(children: .combine)
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 290), alignment: .top)], spacing: 14) {
                            ForEach(group.exams) { entry in catalogCard(entry) }
                        }
                    }.accessibilityIdentifier("exams.group.\(group.id)")
                }
              }.padding().frame(maxWidth: 1100).frame(maxWidth: .infinity)
            }
            .background(Color(uiColor: .systemGroupedBackground))
            .navigationTitle(AppLanguage.text("Exams"))
            .searchable(text: $search, prompt: AppLanguage.text("Search exams"))
            .refreshable { await store.loadCatalog() }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink { ContextualTranslationSettingsView() } label: { Label(AppLanguage.text("Settings"), systemImage: "gearshape") }
                        .accessibilityIdentifier("exams.settings")
                }
            }
        }
        .task { await store.loadCatalog() }
        .fullScreenCover(item: $openedPage) { page in
            ExamSafariView(url: page.url) { openedPage = nil }.ignoresSafeArea()
        }
        .accessibilityIdentifier("exams.root")
    }

    private func catalogCard(_ entry: ExamCatalogEntry) -> some View {
        let url = web?.examURL(id: entry.id)
        return Button {
            if let url { openedPage = ExamWebPage(url: url) }
        } label: {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(entry.level).font(.title.bold()).foregroundStyle(.tint)
                    Spacer()
                    if url != nil { Image(systemName: "arrow.up.right").foregroundStyle(.secondary) }
                }
                Text(entry.sessionLabel).font(.headline).foregroundStyle(.primary)
                Text(entry.title).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                Divider()
                ForEach(entry.availableSectionIDs, id: \.self) { id in
                    Label(ExamDisplay.title(id), systemImage: ExamDisplay.icon(id))
                        .font(.caption).foregroundStyle(.secondary)
                }
                if url == nil {
                    Label(AppLanguage.text("Exams open on the website — not configured in this build."), systemImage: "safari")
                        .font(.caption).foregroundStyle(.orange)
                        .accessibilityIdentifier("exams.web.unconfigured")
                }
            }
            .padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(.background, in: RoundedRectangle(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).stroke(.quaternary, lineWidth: 1) }
        }
        .buttonStyle(.plain).disabled(url == nil)
        .accessibilityHint(url == nil ? "" : AppLanguage.text("Opens on the exam website."))
        .accessibilityIdentifier("exams.open.\(entry.id)")
    }
}

private struct ExamWebPage: Identifiable {
    let url: URL
    var id: String { url.absoluteString }
}

/// Safari keeps the website's sign-in cookies between openings, unlike an ephemeral web view.
private struct ExamSafariView: UIViewControllerRepresentable {
    let url: URL
    let onFinish: @MainActor () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> SFSafariViewController {
        let controller = SFSafariViewController(url: url)
        controller.dismissButtonStyle = .done
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: SFSafariViewController, context: Context) {
        context.coordinator.onFinish = onFinish
    }

    @MainActor final class Coordinator: NSObject, @preconcurrency SFSafariViewControllerDelegate {
        var onFinish: @MainActor () -> Void
        init(onFinish: @escaping @MainActor () -> Void) { self.onFinish = onFinish }
        func safariViewControllerDidFinish(_ controller: SFSafariViewController) { onFinish() }
    }
}
