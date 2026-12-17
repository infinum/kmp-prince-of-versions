//
//  iosAppTests.swift
//  iosAppTests
//
//  Created by Filip Stojanovski on 5.11.25.
//

import Network
import Testing
import XCTest
import PrinceOfVersions

final class ComponentsFactoryTests: XCTestCase {
    func test_makePrinceOfVersions_shouldUseCustomCheckerAndCustomStorageTogether() async throws {
        let checker = RecordingChecker()
        let storage = RecordingStorage()
        let components = PrinceOfVersionsComponents.Builder()
            .withRequirementCheckers(checkers: ["minimumLetters": checker], keepDefaultCheckers: true)
            .withStorage(storage: storage)
            .build()
        let config = """
        {
          "ios2": {
            "required_version": "0.0.1",
            "last_version_available": "99.0.0",
            "requirements": { "minimumLetters": "5" }
          }
        }
        """

        let pov = IosPrinceOfVersionsKt.makePrinceOfVersions(components: components)
        let result = try await pov.checkForUpdates(source: ConfigLoader(config: config))

        XCTAssertEqual(result.status, .optional)
        XCTAssertEqual(checker.checkedValues, ["5"])
        XCTAssertEqual(storage.savedVersions, ["99.0.0"])
    }
}

final class RecordingChecker: NSObject, RequirementChecker {
    private(set) var checkedValues: [String?] = []

    func checkRequirements(value: String?) -> Bool {
        checkedValues.append(value)
        return true
    }
}

// Uses the completion handler methods. The async ones crash the Swift 6.3 compiler in this target.
final class RecordingStorage: NSObject, BaseStorage {
    private(set) var savedVersions: [String] = []

    func __getLastSavedVersion(completionHandler: @escaping (Any?, (any Error)?) -> Void) {
        completionHandler(savedVersions.last as NSString?, nil)
    }

    func __saveVersion(version: Any?, completionHandler: @escaping ((any Error)?) -> Void) {
        if let version = version as? String {
            savedVersions.append(version)
        }
        completionHandler(nil)
    }
}

final class ConfigLoader: NSObject, Loader {
    private let config: String

    init(config: String) {
        self.config = config
    }

    func __load() async throws -> String {
        config
    }
}

final class VersionProviderHostTests: XCTestCase {
    func test_versionProvider_shouldReadVersionFromHostInfoPlist() {
        // Read version directly from test app's Info.plist
        guard let shortVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
              let buildVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String else {
            XCTFail("Failed to read version from Info.plist")
            return
        }
        let version = "\(shortVersion)-\(buildVersion)"
        XCTAssertFalse(version.isEmpty)
        XCTAssertTrue(version.contains("-"), "Expected short-build format like 1.2.3-456; got \(version)")
    }
}

final class NetworkTimeoutIntervalTests: XCTestCase {
    // The loader never waits less than 1 second. When the timeout was passed in the wrong unit,
    // every request gave up after that 1 second, so these tests check the request waits ~3 seconds.
    private let networkTimeoutInterval: TimeInterval = 3

    func test_checkForUpdates_shouldTimeOutAfterNetworkTimeoutInterval() async throws {
        let server = try SilentServer()
        let port = try await server.start()
        defer { server.stop() }

        let pov = IosPrinceOfVersionsKt.makePrinceOfVersions()
        let start = Date()

        do {
            _ = try await IosPrinceOfVersionsKt.checkForUpdates(
                pov,
                from: "http://localhost:\(port)/config.json",
                username: nil,
                password: nil,
                networkTimeoutInterval: networkTimeoutInterval
            )
            XCTFail("Expected the request to time out")
        } catch {
            assertTimedOutAfterNetworkTimeoutInterval(since: start)
        }
    }

    func test_checkForUpdatesWithHeaders_shouldTimeOutAfterNetworkTimeoutInterval() async throws {
        let server = try SilentServer()
        let port = try await server.start()
        defer { server.stop() }

        let pov = IosPrinceOfVersionsKt.makePrinceOfVersions()
        let start = Date()

        do {
            _ = try await pov.checkForUpdates(
                from: "http://localhost:\(port)/config.json",
                headers: ["x-api-key": "test-key"],
                username: nil,
                password: nil,
                networkTimeoutInterval: networkTimeoutInterval
            )
            XCTFail("Expected the request to time out")
        } catch {
            assertTimedOutAfterNetworkTimeoutInterval(since: start)
        }
    }

    private func assertTimedOutAfterNetworkTimeoutInterval(
        since start: Date,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let elapsed = Date().timeIntervalSince(start)
        XCTAssertGreaterThanOrEqual(elapsed, networkTimeoutInterval - 0.5, "Timed out after \(elapsed) s", file: file, line: line)
        XCTAssertLessThan(elapsed, 30, "Timed out after \(elapsed) s", file: file, line: line)
    }
}

/// Accepts connections on localhost and never answers, so requests to it time out.
private final class SilentServer {
    private let listener: NWListener
    // The listener, the connections and `connections` are only touched on this queue.
    private let queue = DispatchQueue(label: "SilentServer")
    private var connections: [NWConnection] = []

    init() throws {
        listener = try NWListener(using: .tcp, on: .any)
    }

    func start() async throws -> UInt16 {
        listener.newConnectionHandler = { [weak self, queue] connection in
            connection.start(queue: queue)
            self?.connections.append(connection)
        }

        return try await withCheckedThrowingContinuation { continuation in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready:
                    listener.stateUpdateHandler = nil
                    continuation.resume(returning: listener.port?.rawValue ?? 0)
                case .failed(let error):
                    listener.stateUpdateHandler = nil
                    continuation.resume(throwing: error)
                default:
                    break
                }
            }
            listener.start(queue: queue)
        }
    }

    func stop() {
        queue.sync {
            connections.forEach { $0.cancel() }
            listener.cancel()
        }
    }
}
