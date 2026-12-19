import Combine
import Foundation
import UIKit

/// Catalog state for the exam tab. Exams themselves open on the exam website.
@MainActor final class ExamStore: ObservableObject {
    @Published private(set) var catalog: [ExamCatalogEntry] = []
    @Published private(set) var isLoading = false
    @Published private(set) var errorMessage: String?

    private let api: ExamAPIClient
    private let canAccessCredentials: @MainActor () -> Bool
    private var scopeID: String?

    init(api: ExamAPIClient = ExamAPIClient(),
         canAccessCredentials: @escaping @MainActor () -> Bool = { UIApplication.shared.isProtectedDataAvailable }) {
        self.api = api; self.canAccessCredentials = canAccessCredentials
    }

    func loadCatalog() async {
        guard !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        guard canAccessCredentials() else {
            errorMessage = ExamAPIError(code: "DEVICE_LOCKED").localizedDescription
            return
        }
        do {
            let identity = try await api.identity()
            if identity.scopeID != scopeID { catalog = []; scopeID = identity.scopeID }
            let values = try await api.catalog(expectedScope: identity.scopeID)
            guard scopeID == identity.scopeID else { return }
            catalog = values; errorMessage = nil
        } catch {
            if Self.requiresReset(error) { catalog = []; scopeID = nil }
            errorMessage = AppLanguage.text(error.localizedDescription)
        }
    }

    /// Another account must never see the previous account's catalog.
    private static func requiresReset(_ error: Error) -> Bool {
        if let error = error as? ExamAPIError { return ["SIGN_IN_REQUIRED", "ACCOUNT_CHANGED"].contains(error.code) }
        if let error = error as? CloudAPIError { return ["SIGN_IN_REQUIRED", "ACCOUNT_CHANGED"].contains(error.code) }
        if let error = error as? OperatorSessionError {
            switch error { case .signInRequired, .changed: return true; default: return false }
        }
        return false
    }
}
