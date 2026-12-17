# Local, offline regression. Explicit allowlist excludes MySQL and all acceptance classes.
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$minimum = [ordered]@{
    ProfileEncryptionServiceTest = 9
    EnvironmentProfileKeyProviderTest = 12
    WhoIcdConditionCatalogTest = 13
    ProfileRepositoryTest = 9
    ProfileAccessWiringTest = 6
    ProfileSecurityHttpTest = 18
    ProfileOpenApiContractTest = 3
    ProfileAccountTest = 18
    ProfileConfigurationTest = 2
    DemographicsInputTest = 35
    ListItemInputTest = 12
    MedicationInputTest = 46
    FailClosedTcknRegistrationStatusTest = 1
    JsonNumberHandlingTest = 3
    AuthRequestBodyLimitFilterTest = 11
    AccountInputTest = 31
    AuthControllerHttpTest = 40
    AuthenticationOpenApiContractTest = 11
    PatientTcknGateHttpTest = 18
    TcknControllerHttpTest = 33
    TcknCryptoTest = 17
    TcknKeyPolicyTest = 19
    TcknRateLimiterTest = 15
    TcknValidatorTest = 12
    AuthServiceTest = 8
    AuthSessionGuardTest = 3
    AuthTimeTest = 3
    AuthTransportTest = 6
    ClientAddressTest = 7
    PasswordHashingTest = 3
    PasswordPolicyTest = 15
    RateLimitTest = 20
    SessionBoundCsrfTokenRepositoryTest = 4
    SessionTableConfigurationTest = 4
    CorsConfigTest = 4
    PingControllerTest = 1
    MedicationDetailsHttpContractTest = 20
    MedicationDetailsUnitTest = 40
    MedicationSearchHttpContractTest = 19
    MedicationSearchUnitTest = 91
    ProfileDomainTest = 8
    ProfileCatalogResolverTest = 18
    ProfileControllerHttpTest = 66
    ProfileCatalogUnavailableHttpTest = 5
    ExcipientImportTest = 8
    ExcipientImportApplicationTest = 16
    StagingConfigurationTest = 215
    TestDatabaseIsolationTest = 81
}
# Use the wrapper's already installed distribution. The wrapper bootstrap itself can download even with -o.
$properties = Get-Content -Raw -LiteralPath (Join-Path $repo '.mvn/wrapper/maven-wrapper.properties') | ConvertFrom-StringData
$url = $properties.distributionUrl
if ($url -notmatch '/(apache-maven-[0-9.]+)-bin\.zip$') { throw 'Unexpected Maven distribution URL' }
$distribution = $Matches[1]
$sha = [Security.Cryptography.SHA256]::Create()
try {
    $hash = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($url))).Replace('-', '').ToLowerInvariant()
} finally { $sha.Dispose() }
$cache = if ($env:MAVEN_USER_HOME) { $env:MAVEN_USER_HOME } else { Join-Path $HOME '.m2' }
$maven = Join-Path $cache "wrapper/dists/$distribution/$hash/bin/mvn.cmd"
if (-not (Test-Path -LiteralPath $maven -PathType Leaf)) { throw "Missing cached $distribution. No download attempted." }
$run = 'profile-' + [guid]::NewGuid().ToString('N')
Push-Location -LiteralPath $repo
try {
    $classes = $minimum.Keys -join ','
    & $maven -o -B "-Dtest=$classes" "-Dsurefire.reportNameSuffix=$run" test
    if ($LASTEXITCODE -ne 0) { throw "Maven failed ($LASTEXITCODE)" }
    $reports = @(Get-ChildItem -LiteralPath 'target/surefire-reports' -Filter "TEST-*-$run.xml" -File)
    $total = 0
    foreach ($name in $minimum.Keys) {
        $files = @($reports | Where-Object { $_.Name.EndsWith(".$name-$run.xml") })
        if ($files.Count -ne 1) { throw "Missing or duplicate fresh XML for $name" }
        $suite = ([xml](Get-Content -LiteralPath $files[0].FullName -Raw -Encoding utf8)).testsuite
        if ([int]$suite.tests -lt $minimum[$name] -or [int]$suite.failures -or [int]$suite.errors -or [int]$suite.skipped) {
            throw "Incomplete or unsuccessful suite: $name"
        }
        $total += [int]$suite.tests
    }
    if ($reports.Count -ne $minimum.Count) { throw 'Unexpected offline test suite' }
    Write-Output "Verified $total tests in $($reports.Count) fresh XML reports ($run)."
} finally { Pop-Location }
