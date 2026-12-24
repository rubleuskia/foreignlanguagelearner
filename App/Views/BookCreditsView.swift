import SwiftUI

/// The source, the people and the licences of a prepared book, as the rules of Wolne Lektury ask.
struct BookCreditsView: View {
    let credits: BookCredits

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Link("Source: Wolne Lektury", destination: credits.url)
            if let translator = credits.translator { Text(AppLanguage.format("Translated by: %@", translator)) }
            Text(AppLanguage.format("Read by: %@", credits.narrator))
            Text(AppLanguage.format("Directed by: %@", credits.director))
            if let license = credits.textLicense { link("Text license: %@", license) }
            else { Text(AppLanguage.text("The text is in the public domain.")) }
            ForEach(credits.recordingLicenses, id: \.self) { link("Recording license: %@", $0) }
            BookLicenseNote()
        }
        .font(.subheadline)
        .buttonStyle(.borderless) // Several links in one list row must not open together.
    }

    private func link(_ title: String, _ license: BookCredits.License) -> some View {
        Link(AppLanguage.format(title, license.name), destination: license.url)
    }
}

/// What the app changed in a book of Wolne Lektury, and the rules of use.
struct BookLicenseNote: View {
    var body: some View {
        Text(AppLanguage.text("Based on a book from Wolne Lektury. We changed it: the text is prepared for reading and synchronized with the recording."))
            .font(.caption).foregroundStyle(.secondary)
        Link("License and attribution", destination: URL(string: "https://wolnelektury.pl/info/zasady-wykorzystania/")!)
    }
}
