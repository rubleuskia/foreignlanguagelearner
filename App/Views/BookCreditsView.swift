import SwiftUI

/// The source, the people and the licences of a prepared book, as the rules of Wolne Lektury ask.
struct BookCreditsView: View {
    let credits: BookCredits

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            RowLink(title: AppLanguage.text("Source: Wolne Lektury"), url: credits.url)
            if let translator = credits.translator { Text(AppLanguage.format("Translated by: %@", translator)) }
            Text(AppLanguage.format("Read by: %@", credits.narrator))
            Text(AppLanguage.format("Directed by: %@", credits.director))
            if let license = credits.textLicense { link("Text license: %@", license) }
            else { Text(AppLanguage.text("The text is in the public domain.")) }
            ForEach(credits.recordingLicenses, id: \.self) { link("Recording license: %@", $0) }
            BookLicenseNote()
        }
        .font(.subheadline)
    }

    private func link(_ title: String, _ license: BookCredits.License) -> some View {
        RowLink(title: AppLanguage.format(title, license.name), url: license.url)
    }
}

/// What the app changed in a book of Wolne Lektury, and the rules of use.
struct BookLicenseNote: View {
    var body: some View {
        Text(AppLanguage.text("Based on a book from Wolne Lektury. We changed it: the text is prepared for reading and synchronized with the recording."))
            .font(.caption).foregroundStyle(.secondary)
        RowLink(title: AppLanguage.text("License and attribution"), url: URL(string: "https://wolnelektury.pl/info/zasady-wykorzystania/")!)
    }
}

/// A link for a list row with other controls. A plain `Link` there can take a tap on the whole row.
struct RowLink: View {
    let title: String
    let url: URL
    @Environment(\.openURL) private var openURL

    var body: some View {
        Button(title) { openURL(url) }
            .buttonStyle(.borderless)
            .multilineTextAlignment(.leading)
            .accessibilityRemoveTraits(.isButton)
            .accessibilityAddTraits(.isLink)
    }
}

/// An expandable section for a list row with other controls. A tap on a `DisclosureGroup` there works as a tap on the
/// whole row: it opens every group of the row and follows its links.
struct RowDisclosure<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content
    @State private var expanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button { withAnimation { expanded.toggle() } } label: {
                HStack {
                    Text(title)
                    Spacer()
                    Image(systemName: "chevron.right").rotationEffect(.degrees(expanded ? 90 : 0)).accessibilityHidden(true)
                }
                .foregroundStyle(Theme.textPrimary).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityValue(AppLanguage.text(expanded ? "Expanded" : "Collapsed"))
            if expanded { content }
        }
    }
}
