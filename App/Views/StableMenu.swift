import SwiftUI

/// A menu that is built again only when something it shows has changed. A reader's body runs at every change of the audio
/// position, five times a second, and the system shows a rebuilt menu from its first row: an open one could not be scrolled
/// (R4-IOS2-01). `shown` holds everything the rows depend on, what their actions apply to included, and the rows read it instead of the
/// model: an action keeps the values it was built with.
struct StableMenu<Shown: Equatable, Rows: View, Title: View>: View {
    let shown: Shown
    @ViewBuilder let rows: (Shown) -> Rows
    @ViewBuilder let title: () -> Title

    var body: some View { Built(shown: shown, rows: rows, title: title).equatable() }

    private struct Built: View, Equatable {
        let shown: Shown
        let rows: (Shown) -> Rows
        let title: () -> Title

        nonisolated static func == (lhs: Self, rhs: Self) -> Bool { lhs.shown == rhs.shown }

        var body: some View {
            Menu { rows(shown) } label: { title() }
        }
    }
}
