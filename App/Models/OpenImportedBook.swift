import SwiftUI

extension EnvironmentValues {
    /// Opens a book the import wizard has just added. The screen that shows the wizard sets it: it closes the wizard and
    /// opens the reader itself. Inside the wizard the reader got the small window of a sheet on an iPad.
    @Entry var openImportedBook: @MainActor (LearningItem) -> Void = { _ in assertionFailure("The wizard was opened without a way to its book") }
}
