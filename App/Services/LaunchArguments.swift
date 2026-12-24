import Foundation

/// Switches the UI tests pass at launch. A release build has none, so nothing outside the app can change its behaviour.
enum LaunchArguments {
    static func contains(_ argument: String) -> Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains(argument)
        #else
        false
        #endif
    }
}
