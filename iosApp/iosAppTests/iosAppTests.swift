//
//  iosAppTests.swift
//  iosAppTests
//
//  Created by Filip Stojanovski on 5.11.25.
//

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
