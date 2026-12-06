import SwiftUI

// Owner: home. Small pieces shared by the screens home owns.

extension View {
    /// Form-sheet (or page-sheet) sizing for a sheet opened in regular width. In compact it adds nothing at
    /// all, so every iPhone sheet stays exactly as it was. Apply inside the sheet's content and pass the
    /// presenter's width, which is known for certain, rather than relying on the environment of the sheet.
    @ViewBuilder
    func regularSheetSizing(_ size: AdaptiveSheetSize = .form, when regular: Bool) -> some View {
        if regular {
            adaptiveSheetSizing(size)
        } else {
            self
        }
    }

    /// `.keyboardShortcut(.cancelAction)`, for the Done, Cancel and Close buttons of the sheets home owns, so
    /// Escape and Command-period close them (section 1.8).
    func closesWithEscape() -> some View {
        keyboardShortcut(.cancelAction)
    }
}
