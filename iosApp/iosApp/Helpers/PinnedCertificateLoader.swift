//
//  PinnedCertificateLoader.swift
//  iosApp
//

import Foundation
import PrinceOfVersions
import Security

/// A custom Loader implementation that pins the server's certificate.
///
/// This replaces `PoVRequestOptions.shouldPinCertificates` from the native iOS library.
/// Like that option, it reads every `.cer`, `.crt` and `.der` file in the bundle and only
/// accepts the server if its certificate has the same public key as one of them.
/// Unlike that option, the server's certificate must also pass the system's normal trust
/// checks (valid chain, not expired, matching host name).
///
/// It only loads `https` URLs and rejects redirects to anything else, so the pinning
/// can't be skipped by an `http` URL.
///
/// Every error except cancellation is thrown as the library's `IoException`, so callers
/// handle a pinning failure like any other network error.
///
/// Example usage:
/// ```swift
/// let loader = PinnedCertificateLoader(
///     url: URL(string: "https://example.com/config.json")!
/// )
/// let result = try await pov.checkForUpdates(source: loader)
/// ```
final class PinnedCertificateLoader: NSObject, Loader {
    private let url: URL
    private let timeout: TimeInterval
    private let pinnedKeys: Set<Data>

    /// Creates a new loader that pins the certificates found in a bundle.
    /// - Parameters:
    ///   - url: The `https` URL to fetch the configuration from.
    ///   - bundle: The bundle that contains the pinned certificates. Defaults to the main bundle.
    ///   - timeout: The request timeout in seconds. Defaults to 60 seconds.
    init(url: URL, bundle: Bundle = .main, timeout: TimeInterval = 60) {
        self.url = url
        self.timeout = timeout
        self.pinnedKeys = Self.publicKeys(ofCertificatesIn: bundle)
    }

    func __load() async throws -> String {
        guard url.scheme?.lowercased() == "https" else {
            throw Self.ioError("Certificate pinning needs an https URL, got \(url.absoluteString)")
        }
        guard !pinnedKeys.isEmpty else {
            throw Self.ioError("No .cer, .crt or .der certificates found to pin")
        }

        let delegate = PinningDelegate(pinnedKeys: pinnedKeys)
        let session = URLSession(configuration: .ephemeral, delegate: delegate, delegateQueue: nil)
        // A session keeps a strong reference to its delegate until it is invalidated.
        defer { session.finishTasksAndInvalidate() }

        let request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            if let failure = delegate.failure {
                throw Self.ioError(failure)
            }
            if Task.isCancelled {
                throw CancellationError()
            }
            throw Self.ioError(error.localizedDescription)
        }

        // A rejected redirect still returns the redirect response, so check this first.
        if let failure = delegate.failure {
            throw Self.ioError(failure)
        }

        guard let httpResponse = response as? HTTPURLResponse else {
            throw Self.ioError("Expected HTTP response")
        }

        guard (200...299).contains(httpResponse.statusCode) else {
            throw Self.ioError(
                "HTTP \(httpResponse.statusCode): \(HTTPURLResponse.localizedString(forStatusCode: httpResponse.statusCode))"
            )
        }

        return String(data: data, encoding: .utf8) ?? ""
    }

    private static func ioError(_ message: String) -> Error {
        IoException(message: message, cause: nil).asError()
    }

    private static func publicKeys(ofCertificatesIn bundle: Bundle) -> Set<Data> {
        let paths = ["cer", "CER", "crt", "CRT", "der", "DER"]
            .flatMap { bundle.paths(forResourcesOfType: $0, inDirectory: nil) }

        return Set(
            Set(paths)
                .compactMap { FileManager.default.contents(atPath: $0) }
                .compactMap { SecCertificateCreateWithData(nil, $0 as CFData) }
                .compactMap { publicKeyData(of: $0) }
        )
    }

    fileprivate static func publicKeyData(of certificate: SecCertificate) -> Data? {
        guard let key = SecCertificateCopyKey(certificate) else { return nil }
        return SecKeyCopyExternalRepresentation(key, nil) as Data?
    }
}

/// Accepts the server only if its certificate passes the system's trust checks
/// and its public key matches one of the pinned keys, and only follows `https` redirects.
private final class PinningDelegate: NSObject, URLSessionTaskDelegate {
    private let pinnedKeys: Set<Data>
    private let lock = NSLock()
    private var storedFailure: String?

    /// Why the delegate stopped the request, if it did.
    var failure: String? {
        lock.lock()
        defer { lock.unlock() }
        return storedFailure
    }

    init(pinnedKeys: Set<Data>) {
        self.pinnedKeys = pinnedKeys
    }

    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge
    ) async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        guard
            challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
            let trust = challenge.protectionSpace.serverTrust
        else {
            return (.performDefaultHandling, nil)
        }

        guard
            SecTrustEvaluateWithError(trust, nil),
            let serverCertificate = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first,
            let serverKey = PinnedCertificateLoader.publicKeyData(of: serverCertificate),
            pinnedKeys.contains(serverKey)
        else {
            fail("Certificate pinning failed for \(challenge.protectionSpace.host)")
            return (.cancelAuthenticationChallenge, nil)
        }

        return (.useCredential, URLCredential(trust: trust))
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest
    ) async -> URLRequest? {
        guard request.url?.scheme?.lowercased() == "https" else {
            fail("Rejected a redirect to a URL that is not https: \(request.url?.absoluteString ?? "")")
            return nil
        }
        return request
    }

    private func fail(_ reason: String) {
        lock.lock()
        defer { lock.unlock() }
        storedFailure = reason
    }
}
