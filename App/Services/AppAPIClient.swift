import Foundation
import Observation

/// Names this build to the backend: `X-Client: ios/<version>/<build>/<release or debug>`. It says nothing about the person or
/// the phone. The backend refuses published versions older than its minimum (docs/OPERATOR_CLOUD.md, "Version of the app").
enum ClientVersion {
    static let header = "X-Client"
    static let current = value(of: Bundle.main)

    static func value(of bundle: Bundle) -> String {
        let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let build = bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        #if DEBUG
        let kind = "debug"
        #else
        let kind = "release"
        #endif
        return "ios/\(version)/\(build)/\(kind)"
    }
}

/// Whether the backend has refused this version of the app. It stays so until the next launch: only an update changes it.
@MainActor @Observable final class AppUpdateGate {
    static let shared = AppUpdateGate()
    private(set) var required: Bool
    /// The page of the app in the App Store, once the app has one (`APP_STORE_ID` in `project.yml`).
    let storeURL: URL?

    init(required: Bool = LaunchArguments.contains("--update-required-fixture"),
         storeID: String? = Bundle.main.object(forInfoDictionaryKey: "AppStoreID") as? String) {
        self.required = required
        storeURL = storeID.flatMap { id in
            !id.isEmpty && id.allSatisfy { $0.isASCII && $0.isNumber } ? URL(string: "https://apps.apple.com/app/id\(id)") : nil
        }
    }
    func refuse() { required = true }
}

/// The client of every request to the app's backend. Requests to other hosts that share it (the sign-in pages) pass unchanged.
struct AppAPIClient: ContextAnalysisHTTPClient {
    private struct Failure: Decodable { struct Detail: Decodable { let code: String }; let error: Detail }

    private let transport: any ContextAnalysisHTTPClient
    private let host: String?
    private let client: String
    private let refused: @Sendable () async -> Void

    init(transport: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral)),
         host: String? = BuiltinLibraryService.baseURL.host, client: String = ClientVersion.current,
         refused: @escaping @Sendable () async -> Void = { await AppUpdateGate.shared.refuse() }) {
        self.transport = transport; self.host = host; self.client = client; self.refused = refused
    }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        guard let host, request.url?.host == host else { return try await transport.data(for: request) }
        var request = request
        request.setValue(client, forHTTPHeaderField: ClientVersion.header)
        let (data, response) = try await transport.data(for: request)
        if response.statusCode == 426, (try? JSONDecoder().decode(Failure.self, from: data))?.error.code == "UPDATE_REQUIRED" {
            await refused()
            throw ContextAnalysisError.updateRequired
        }
        return (data, response)
    }
}
