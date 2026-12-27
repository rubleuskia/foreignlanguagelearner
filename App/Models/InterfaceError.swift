import AVFoundation
import Foundation
import StoreKit

extension Error {
    /// What a screen shows for the error. The app's own errors carry a text in the interface language. The text of a system
    /// error is in the language of the phone, so the app names the kind of the failure itself.
    var interfaceText: String {
        switch self as any Error {
        case let error as ContextAnalysisError: return AppLanguage.text(error.userMessage)
        case StoreKitError.networkError(let network): return network.interfaceText
        case Product.PurchaseError.purchaseNotAllowed:
            return AppLanguage.text("Purchases are not allowed on this device. Check the restrictions in Screen Time.")
        case is StoreKitError, is Product.PurchaseError: return AppLanguage.text("The App Store is unavailable now. Try again later.")
        default: break
        }
        let error = self as NSError
        switch (error.domain, error.code) {
        case (NSURLErrorDomain, NSURLErrorTimedOut): return AppLanguage.text("The request timed out. Try again.")
        case (NSURLErrorDomain, NSURLErrorCancelled): return AppLanguage.text("The request was cancelled.")
        // The download arrived, but the phone could not keep it.
        case (NSURLErrorDomain, NSURLErrorDownloadDecodingFailedToComplete...NSURLErrorCannotCreateFile),
             (NSCocoaErrorDomain, CocoaError.Code.fileWriteUnknown.rawValue...CocoaError.Code.fileWriteVolumeReadOnly.rawValue),
             (NSPOSIXErrorDomain, Int(ENOSPC)):
            return AppLanguage.text("The file could not be saved. Check the free space on the device and try again.")
        // What the player says about a recording that is missing or damaged.
        case (AVFoundationErrorDomain, AVError.fileFormatNotRecognized.rawValue), (AVFoundationErrorDomain, AVError.fileFailedToParse.rawValue),
             (AVFoundationErrorDomain, AVError.decodeFailed.rawValue), (NSURLErrorDomain, NSURLErrorFileDoesNotExist):
            return AppLanguage.text("The recording could not be played. Add its file again or download the book again.")
        case (NSURLErrorDomain, _): return AppLanguage.text("No network connection. Check the connection and try again.")
        case (NSCocoaErrorDomain, CocoaError.Code.fileNoSuchFile.rawValue),
             (NSCocoaErrorDomain, CocoaError.Code.fileReadUnknown.rawValue...CocoaError.Code.fileReadUnknownStringEncoding.rawValue):
            return AppLanguage.text("The file could not be read. Choose it again.")
        default: break
        }
        if isOfTheApp || Self.ownDomains.contains(error.domain) { return AppLanguage.text(error.localizedDescription) }
        return AppLanguage.format("Something went wrong. Please try again. (%@)", "\(error.domain) \(error.code)")
    }

    /// The system has `LocalizedError`s too, `DecodingError` among them, so the module of the type decides.
    private var isOfTheApp: Bool { self is any LocalizedError && String(reflecting: type(of: self)).hasPrefix("ForeignLanguageLearner.") }
    /// The `NSError`s the app makes itself.
    private static var ownDomains: Set<String> { ["BuiltinLibrary", "CloudAlignment", "SyncReport"] }
}
