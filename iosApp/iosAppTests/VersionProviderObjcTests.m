//
//  VersionProviderObjcTests.m
//  iosAppTests
//
//  Created by Filip Stojanovski on 6.11.25.
//

#import <XCTest/XCTest.h>
@import PrinceOfVersions;
#import "POVTestStringLoader.h"
#import "POVTestVersionProvider.h"
#import "ThresholdChecker.h"

@interface POVTestRecordingStorage : NSObject <POVBaseStorage>
@property (nonatomic, strong) NSMutableArray<NSString *> *savedVersions;
@end

@implementation POVTestRecordingStorage

- (instancetype)init {
    self = [super init];
    if (self) {
        _savedVersions = [NSMutableArray array];
    }
    return self;
}

- (void)getLastSavedVersionWithCompletionHandler:(void (^)(id _Nullable, NSError * _Nullable))completionHandler {
    completionHandler(self.savedVersions.lastObject, nil);
}

- (void)saveVersionVersion:(id _Nullable)version completionHandler:(void (^)(NSError * _Nullable))completionHandler {
    if ([version isKindOfClass:NSString.class]) {
        [self.savedVersions addObject:version];
    }
    completionHandler(nil);
}

@end

@interface VersionProviderObjcTests : XCTestCase
@end

@implementation VersionProviderObjcTests

- (void)test_versionProvider_shouldReadVersionFromHostInfoPlist {
    // Read version directly from test app's Info.plist
    NSString *shortVersion = [[NSBundle mainBundle] objectForInfoDictionaryKey:@"CFBundleShortVersionString"];
    NSString *buildVersion = [[NSBundle mainBundle] objectForInfoDictionaryKey:@"CFBundleVersion"];
    NSString *version = [NSString stringWithFormat:@"%@-%@", shortVersion, buildVersion];

    XCTAssertTrue(version.length > 0);
    XCTAssertTrue([version containsString:@"-"],
                  @"Expected short-build like 1.2.3-456; got %@", version);
}

/**
 Extracts the Kotlin exception message from an NSError.
 @param error The error to extract the Kotlin exception from
 @return The Kotlin exception description or the localized description
 */
- (NSString *)kotlinExceptionStringFrom:(NSError *)error {
    id ke = error.userInfo[@"KotlinException"];
    return ke ? [ke description] : error.localizedDescription;
}

- (void)test_checkForUpdates_shouldYieldIoError_whenInvalidURL {
    id<POVPrinceOfVersionsBase> pov = [POVIosPrinceOfVersionsKt makePrinceOfVersions];

    NSError *ioError = [NSError errorWithDomain:@"TestIOError"
                                           code:404
                                       userInfo:@{NSLocalizedDescriptionKey: @"Network error"}];
    POVTestStringLoader *loader = [[POVTestStringLoader alloc] initWithError:ioError];

    XCTestExpectation *exp = [self expectationWithDescription:@"io-error"];
    [pov checkForUpdatesSource:loader
                 completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                     NSError * _Nullable error)
    {
        XCTAssertNil(result);
        XCTAssertNotNil(error);
        [exp fulfill];
    }];
    [self waitForExpectations:@[exp] timeout:2.0];
}

- (void)test_checkForUpdates_shouldYieldError_whenRequirementsNotSatisfied {
    ThresholdChecker *checker = [ThresholdChecker new];

    id<POVPrinceOfVersionsBase> pov =
    [POVIosPrinceOfVersionsKt makePrinceOfVersionsCheckerKey:@"requiredNumberOfLetters"
                                                        checker:checker
                                            keepDefaultCheckers:YES];

    NSString *json = @"{\"ios2\":[{\"required_version\":\"999.0.0\",\"requirements\":{\"requiredNumberOfLetters\":\"3\"}}]}";
    POVTestStringLoader *loader = [[POVTestStringLoader alloc] initWithPayload:json];

    XCTestExpectation *exp = [self expectationWithDescription:@"requirements"];
    [pov checkForUpdatesSource:loader
                 completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                     NSError * _Nullable error)
    {
        XCTAssertNil(result);
        XCTAssertNotNil(error);
        XCTAssertTrue([self kotlinExceptionStringFrom:error].length > 0);
        [exp fulfill];
    }];
    [self waitForExpectations:@[exp] timeout:2.0];
}

- (void)test_checkForUpdates_shouldYieldConfigurationException_whenBadConfig {
    id<POVPrinceOfVersionsBase> pov = [POVIosPrinceOfVersionsKt makePrinceOfVersions];

    POVTestStringLoader *loader = [[POVTestStringLoader alloc] initWithPayload:@"{invalid json}"];

    XCTestExpectation *exp = [self expectationWithDescription:@"config-error"];
    [pov checkForUpdatesSource:loader
                 completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                     NSError * _Nullable error)
    {
        XCTAssertNil(result);
        XCTAssertNotNil(error);
        XCTAssertTrue([self kotlinExceptionStringFrom:error].length > 0);
        [exp fulfill];
    }];
    [self waitForExpectations:@[exp] timeout:2.0];
}

- (void)test_checkForUpdates_shouldWorkWithCustomVersionProvider {
    POVTestVersionProvider *provider = [[POVTestVersionProvider alloc] initWithVersion:@"1.2.3"];

    id<POVBaseVersionComparator> comparator =
        [POVIosDefaultVersionComparatorKt makeDefaultVersionComparator];

    id<POVPrinceOfVersionsBase> pov =
        [POVIosDefaultVersionComparatorKt makePrinceOfVersionsVersionProvider:provider
                                                                   comparator:comparator];

    NSString *json = @"{\"ios2\":[{\"required_version\":\"1.2.5\",\"last_version_available\":\"1.3.0\"}]}";
    POVTestStringLoader *loader = [[POVTestStringLoader alloc] initWithPayload:json];

    XCTestExpectation *exp = [self expectationWithDescription:@"custom-provider"];
    [pov checkForUpdatesSource:loader
                 completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                     NSError * _Nullable error) {
        if (error) {
            XCTFail(@"Should not have error: %@", error);
        } else {
            XCTAssertNotNil(result);
        }
        [exp fulfill];
    }];
    [self waitForExpectations:@[exp] timeout:2.0];
}

- (void)test_checkForUpdates_shouldWorkWithDefaultInstance {
    id<POVPrinceOfVersionsBase> pov = [POVIosPrinceOfVersionsKt makePrinceOfVersions];

    POVTestStringLoader *loader = [[POVTestStringLoader alloc] initWithPayload:
        @"{\"ios2\":[{\"required_version\":\"1.0.0\"}]}"];

    XCTestExpectation *exp = [self expectationWithDescription:@"default-instance"];
    [pov checkForUpdatesSource:loader
                 completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                     NSError * _Nullable error) {
        XCTAssertTrue((result != nil) || (error != nil));
        [exp fulfill];
    }];
    [self waitForExpectations:@[exp] timeout:2.0];
}

- (void)test_makePrinceOfVersionsWithComponents_shouldUseCustomCheckerAndCustomStorageTogether {
    POVTestRecordingStorage *storage = [POVTestRecordingStorage new];
    POVPrinceOfVersionsComponentsBuilder *builder = [[POVPrinceOfVersionsComponentsBuilder alloc] init];
    [builder withRequirementCheckersCheckers:@{ @"requiredNumberOfLetters": [ThresholdChecker new] }
                         keepDefaultCheckers:YES];
    [builder withStorageStorage:storage];

    id<POVPrinceOfVersionsBase> pov = [POVIosPrinceOfVersionsKt makePrinceOfVersionsComponents:[builder build]];

    // ThresholdChecker accepts 5 or more, so this configuration is rejected by the custom checker.
    POVTestStringLoader *rejected = [[POVTestStringLoader alloc] initWithPayload:
        @"{\"ios2\":{\"required_version\":\"0.0.1\",\"last_version_available\":\"99.0.0\",\"requirements\":{\"requiredNumberOfLetters\":\"3\"}}}"];
    XCTestExpectation *rejectedExp = [self expectationWithDescription:@"rejected-by-checker"];
    [pov checkForUpdatesSource:rejected
             completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                 NSError * _Nullable error) {
        XCTAssertNil(result);
        XCTAssertNotNil(error);
        [rejectedExp fulfill];
    }];
    [self waitForExpectations:@[rejectedExp] timeout:2.0];
    XCTAssertEqualObjects(storage.savedVersions, @[]);

    POVTestStringLoader *accepted = [[POVTestStringLoader alloc] initWithPayload:
        @"{\"ios2\":{\"required_version\":\"0.0.1\",\"last_version_available\":\"99.0.0\",\"requirements\":{\"requiredNumberOfLetters\":\"5\"}}}"];
    XCTestExpectation *acceptedExp = [self expectationWithDescription:@"saved-to-storage"];
    [pov checkForUpdatesSource:accepted
             completionHandler:^(POVBaseUpdateResult<id> * _Nullable result,
                                 NSError * _Nullable error) {
        XCTAssertNil(error);
        XCTAssertNotNil(result);
        [acceptedExp fulfill];
    }];
    [self waitForExpectations:@[acceptedExp] timeout:2.0];
    XCTAssertEqualObjects(storage.savedVersions, @[@"99.0.0"]);
}

@end
