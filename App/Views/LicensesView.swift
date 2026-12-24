import SwiftUI

/// Notices of the third-party code in the app; their licences ask to show them. The list is `docs/THIRD_PARTY_NOTICES.md`.
struct LicensesView: View {
    var body: some View {
        Form {
            Section("ZIPFoundation 0.9.19") {
                Text(Self.zipFoundation).font(.footnote).textSelection(.enabled).accessibilityIdentifier("licenses.zipfoundation")
            }.themeRows()
        }
        .nativeForm()
        .navigationTitle(AppLanguage.text("Licenses"))
    }

    /// Without line breaks inside a paragraph: the screen wraps the text to its own width.
    private static let zipFoundation = """
    MIT License

    Copyright (c) 2017-2024 Thomas Zoechling (https://www.peakstep.com)

    Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated \
    documentation files (the "Software"), to deal in the Software without restriction, including without limitation the \
    rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit \
    persons to whom the Software is furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in all copies or substantial portions of the \
    Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE \
    WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR \
    COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR \
    OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
    """
}
