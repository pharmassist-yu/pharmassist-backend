param(
    [string]$Image = 'pharmassist-backend:scrum114-reviewed',
    [string]$LocalImage = 'pharmassist-backend:scrum114-local-reviewed',
    [string]$MySqlImage = 'mysql:8.0',
    [string]$EvidenceDirectory = ''
)

# Opt-in verification against generated local MySQL/TLS resources only. No cloud access.
# Run from the repository root with Docker Desktop/Engine available:
# powershell -NoProfile -File scripts/verify-staging.ps1
$ErrorActionPreference = 'Stop'
$prefix = 'pharmassist-scrum114-review-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$network = "$prefix-network"
$volume = "$prefix-certificates"
$mysql = "$prefix-mysql"
$containers = [System.Collections.Generic.List[string]]::new()
$checks = [System.Collections.Generic.List[string]]::new()
$savedEnvironment = @{}
$createdNetwork = $false
$createdVolume = $false
$temporaryDirectory = $null
$secretValues = @()
$expectedSqlModes = @('ONLY_FULL_GROUP_BY', 'STRICT_TRANS_TABLES', 'NO_ZERO_IN_DATE',
    'NO_ZERO_DATE', 'ERROR_FOR_DIVISION_BY_ZERO')

function Invoke-Docker {
    param([string[]]$Arguments, [switch]$AllowFailure)
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    # Windows PowerShell 5 uses legacy native argument quoting.
    # Normalize Windows line endings for Linux shell commands.
    $Arguments = @($Arguments | ForEach-Object { $_ -replace "`r", '' })
    $nativeArguments = $Arguments
    if ($PSVersionTable.PSVersion.Major -lt 7) {
        $nativeArguments = @($Arguments | ForEach-Object { $_.Replace('"', '\"') })
    }
    try { $lines = @(& docker @nativeArguments 2>&1); $code = $LASTEXITCODE }
    finally { $ErrorActionPreference = $previousPreference }
    $output = ($lines | ForEach-Object { $_.ToString() }) -join "`n"
    if ($code -ne 0 -and -not $AllowFailure) {
        # Do not echo commands, environment data or raw container logs.
        $operation = $Arguments[0]
        $containerName = 'not-applicable'

        $nameIndex = [Array]::IndexOf($Arguments, '--name')

        if ($nameIndex -ge 0 -and
            ($nameIndex + 1) -lt $Arguments.Count) {

            $candidate = $Arguments[$nameIndex + 1]

            if ($candidate -match '^pharmassist-scrum114-review-[a-f0-9]{12}-[a-z0-9-]+$') {
                $containerName = $candidate
            }
        }

        throw "Docker $operation failed (exit $code; fixture: $containerName)."
    }
    [pscustomobject]@{ Code = $code; Output = $output }
}

function Set-TestEnvironment([string]$Name, [string]$Value) {
    if (-not $savedEnvironment.ContainsKey($Name)) {
        $savedEnvironment[$Name] = [Environment]::GetEnvironmentVariable($Name, 'Process')
    }
    [Environment]::SetEnvironmentVariable($Name, $Value, 'Process')
}

function Assert-Check([bool]$Condition, [string]$Description) {
    if (-not $Condition) { throw "Verification failed: $Description" }
    $checks.Add($Description)
    Write-Host "PASS: $Description"
}

function Run-Helper([string]$Suffix, [string]$HelperImage, [string]$ShellScript, [string[]]$Extra = @()) {
    $name = "$prefix-$Suffix"
    $containers.Add($name)
    Invoke-Docker -Arguments (@('run', '--name', $name, '--entrypoint', 'sh', '--mount',
        "type=volume,src=$volume,dst=/tls") + $Extra + @($HelperImage, '-c', $ShellScript)) | Out-Null
}

function Start-App([string]$Suffix, [string]$Url, [string]$Truststore = 'trusted.p12',
                   [hashtable]$ExtraEnvironment = @{}, [switch]$Publish,
                   [string]$Profile = 'staging', [switch]$OmitProfile,
                   [switch]$Local, [int]$ContainerPort = 8080) {
    $name = "$prefix-$Suffix"
    Set-TestEnvironment 'DB_URL' $Url
    Set-TestEnvironment 'DB_TRUSTSTORE_URL' "file:/run/secrets/$Truststore"
    $environmentNames = @('DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'PHARMASSIST_CORS_ALLOWED_ORIGINS',
        'DB_TRUSTSTORE_URL', 'DB_TRUSTSTORE_PASSWORD', 'DB_TRUSTSTORE_TYPE', 'PHARMASSIST_RATE_LIMIT_HMAC_KEY',
        'PHARMASSIST_TCKN_ENCRYPTION_KEY', 'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY')
    if (-not $Local) {
        Set-TestEnvironment 'SPRING_FLYWAY_ENABLED' 'false'
        $environmentNames += 'SPRING_FLYWAY_ENABLED'
    }
    if ($Local) {
        $driverProperties = @{
            SSLMODE = 'VERIFY_IDENTITY'
            TLSVERSIONS = 'TLSv1.2,TLSv1.3'
            FALLBACKTOSYSTEMTRUSTSTORE = 'false'
            TRUSTCERTIFICATEKEYSTOREURL = [Environment]::GetEnvironmentVariable('DB_TRUSTSTORE_URL', 'Process')
            TRUSTCERTIFICATEKEYSTOREPASSWORD = [Environment]::GetEnvironmentVariable('DB_TRUSTSTORE_PASSWORD', 'Process')
            TRUSTCERTIFICATEKEYSTORETYPE = 'PKCS12'
        }
        foreach ($key in $driverProperties.Keys) {
            $variableName = "SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_$key"
            Set-TestEnvironment $variableName $driverProperties[$key]
            $environmentNames += $variableName
        }
    }
    foreach ($key in $ExtraEnvironment.Keys) {
        Set-TestEnvironment $key $ExtraEnvironment[$key]
        $environmentNames += $key
    }
    $arguments = @('run', '--detach', '--name', $name, '--network', $network,
        '--mount', "type=volume,src=$volume,dst=/run/secrets,readonly")
    if ($Publish) { $arguments += @('--publish', "127.0.0.1::${ContainerPort}") }
    # Pass the literal assignment so an explicitly empty profile stays empty on Windows.
    if (-not $OmitProfile) { $arguments += @('--env', "SPRING_PROFILES_ACTIVE=$Profile") }
    foreach ($key in $environmentNames) { $arguments += @('--env', $key) }
    $containers.Add($name)
    $targetImage = if ($Local) { $LocalImage } else { $Image }
    $applicationArguments = @()
    if ($Local) {
        # Keep exact Connector/J key casing when binding a map from environment variables.
        # Only literal placeholders are command arguments; secret values stay in the environment.
        $applicationArguments = @(
            '--spring.datasource.hikari.data-source-properties.sslMode=VERIFY_IDENTITY',
            '--spring.datasource.hikari.data-source-properties.tlsVersions=TLSv1.2,TLSv1.3',
            '--spring.datasource.hikari.data-source-properties.fallbackToSystemTrustStore=false',
            '--spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreUrl=${DB_TRUSTSTORE_URL}',
            '--spring.datasource.hikari.data-source-properties.trustCertificateKeyStorePassword=${DB_TRUSTSTORE_PASSWORD}',
            '--spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreType=${DB_TRUSTSTORE_TYPE}',
            '--logging.level.com.zaxxer.hikari.HikariConfig=INFO'
        )
    }
    try { Invoke-Docker -Arguments ($arguments + @($targetImage) + $applicationArguments) | Out-Null }
    finally {
        foreach ($key in $ExtraEnvironment.Keys) {
            [Environment]::SetEnvironmentVariable($key, $savedEnvironment[$key], 'Process')
        }
    }
    return $name
}

function Get-AppUrl([string]$Name, [int]$ContainerPort = 8080) {
    $binding = (Invoke-Docker -Arguments @('port', $Name, "$ContainerPort/tcp")).Output.Trim()
    if ($binding -notmatch '^127\.0\.0\.1:(\d+)$') { throw 'Unexpected loopback HTTP port binding.' }
    return 'http://127.0.0.1:' + $Matches[1]
}

function Wait-Healthy([string]$BaseUrl) {
    $deadline = [DateTime]::UtcNow.AddSeconds(120)
    do {
        try {
            $health = Invoke-RestMethod "$BaseUrl/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { return $true }
        } catch { }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    return $false
}

function Assert-Rejected([string]$Name, [string]$ExpectedPattern, [string]$Description,
                         [switch]$BeforeConnection, [switch]$HandshakeFailure) {
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    do {
        $state = (Invoke-Docker -Arguments @('inspect', '--format', '{{.State.Running}}', $Name)).Output.Trim()
        if ($state -eq 'false') { break }
        Start-Sleep -Seconds 1
    } while ([DateTime]::UtcNow -lt $deadline)
    $exitCode = (Invoke-Docker -Arguments @('inspect', '--format', '{{.State.ExitCode}}', $Name)).Output.Trim()
    $logs = (Invoke-Docker -Arguments @('logs', $Name)).Output
    $valid = $state -eq 'false' -and $exitCode -ne '0' -and $logs -match $ExpectedPattern
    if ($BeforeConnection) { $valid = $valid -and $logs -notmatch 'HikariPool' }
    if ($HandshakeFailure) {
        $valid = $valid -and $logs -notmatch '\[(PROFILE_POLICY|DB_URL_TLS|TRUSTSTORE_[A-Z_]+)\]|Tomcat started'
    }
    foreach ($secret in $secretValues) {
        if ($logs.Contains($secret)) { throw 'A synthetic secret appeared in application logs.' }
    }
    Assert-Check $valid $Description
    if ($HandshakeFailure) {
        $diagnostic = [regex]::Match($logs, $ExpectedPattern, [Text.RegularExpressions.RegexOptions]::IgnoreCase).Value
        Write-Host "TLS rejection diagnostic: $diagnostic"
    }
}

try {
    Invoke-Docker -Arguments @('image', 'inspect', $Image) | Out-Null
    Invoke-Docker -Arguments @('image', 'inspect', $LocalImage) | Out-Null
    $secretValues = @(('pa114-root-' + [guid]::NewGuid().ToString('N')),
        ('pa114-app-' + [guid]::NewGuid().ToString('N')),
        ('pa114-store-' + [guid]::NewGuid().ToString('N')),
        ('pa114-migrator-' + [guid]::NewGuid().ToString('N')))
    # SCRUM-132: disposable HMAC key, 32 bytes from the OS CSPRNG, passed only by environment name.
    $rateLimitKeyBytes = New-Object byte[] 32
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($rateLimitKeyBytes) } finally { $generator.Dispose() }
    $secretValues += [Convert]::ToBase64String($rateLimitKeyBytes)

    # SCRUM-130: independent disposable TCKN runtime keys.
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        for ($index = 0; $index -lt 2; $index++) {
            $keyBytes = New-Object byte[] 32
            $generator.GetBytes($keyBytes)
            $secretValues += [Convert]::ToBase64String($keyBytes)
            [Array]::Clear($keyBytes, 0, $keyBytes.Length)
        }
    }
    finally {
        $generator.Dispose()
    }
    Set-TestEnvironment 'MYSQL_ROOT_PASSWORD' $secretValues[0]
    Set-TestEnvironment 'MYSQL_DATABASE' 'pharmassist'
    Set-TestEnvironment 'MYSQL_USER' 'pharmassist_app'
    Set-TestEnvironment 'MYSQL_PASSWORD' $secretValues[1]
    Set-TestEnvironment 'DB_USERNAME' 'pharmassist_app'
    Set-TestEnvironment 'DB_PASSWORD' $secretValues[1]
    Set-TestEnvironment 'DB_TRUSTSTORE_PASSWORD' $secretValues[2]
    Set-TestEnvironment 'DB_TRUSTSTORE_TYPE' 'PKCS12'
    Set-TestEnvironment 'PHARMASSIST_CORS_ALLOWED_ORIGINS' 'https://app.example.invalid'
    Set-TestEnvironment 'PHARMASSIST_RATE_LIMIT_HMAC_KEY' $secretValues[4]
    Set-TestEnvironment 'PHARMASSIST_TCKN_ENCRYPTION_KEY' $secretValues[5]
    Set-TestEnvironment 'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY' $secretValues[6]

    Invoke-Docker -Arguments @('network', 'create', $network) | Out-Null
    $createdNetwork = $true
    Invoke-Docker -Arguments @('volume', 'create', $volume) | Out-Null
    $createdVolume = $true

    $certificateScript = @'
set -eu
cd /tls
openssl req -x509 -newkey rsa:2048 -sha256 -days 2 -nodes -keyout ca.key -out ca.pem -subj '/CN=PharmAssist synthetic review CA' >/dev/null 2>&1
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj '/CN=mysql-tls' >/dev/null 2>&1
printf 'subjectAltName=DNS:mysql-tls,IP:127.0.0.1\nextendedKeyUsage=serverAuth\n' > server.ext
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 2 -sha256 -extfile server.ext -out server.pem >/dev/null 2>&1
openssl req -x509 -newkey rsa:2048 -sha256 -days 2 -nodes -keyout unrelated.key -out unrelated.pem -subj '/CN=Unrelated synthetic review CA' >/dev/null 2>&1
chown 999:999 server.key
chmod 0400 ca.key unrelated.key server.key
chmod 0644 ca.pem server.pem unrelated.pem
'@
    Write-Host "Generating disposable TLS certificates..."
    Run-Helper 'create-certificates' $MySqlImage $certificateScript
    $mysqlMetadata = (Invoke-Docker -Arguments @('image', 'inspect', '--format', '{{json .}}', $MySqlImage)).Output | ConvertFrom-Json
    $versionEnvironment = @($mysqlMetadata.Config.Env | Where-Object { $_ -match '^MYSQL_VERSION=' })
    if ($versionEnvironment.Count -ne 1 -or $versionEnvironment[0] -notmatch '^MYSQL_VERSION=(8\.(0|4)\.\d+)') {
        throw 'Selected official MySQL image must declare an 8.0 or 8.4 MYSQL_VERSION.'
    }
    $expectedPatch = $Matches[1]
    Write-Host "Selected MySQL image: $MySqlImage"
    Write-Host "MySQL image ID: $($mysqlMetadata.Id)"
    Write-Host ('MySQL repository digest(s): ' + (@($mysqlMetadata.RepoDigests) -join ', '))
    Write-Host "MySQL image-declared patch: $expectedPatch"
    $truststoreScript = @'
set -eu
keytool -importcert -noprompt -alias ca -file /tls/ca.pem -keystore /tls/trusted.p12 -storetype PKCS12 -storepass:env DB_TRUSTSTORE_PASSWORD >/dev/null 2>&1
keytool -importcert -noprompt -alias unrelated -file /tls/unrelated.pem -keystore /tls/untrusted.p12 -storetype PKCS12 -storepass:env DB_TRUSTSTORE_PASSWORD >/dev/null 2>&1
cp /tls/trusted.p12 /tls/unreadable.p12
chown 10001:10001 /tls/trusted.p12 /tls/untrusted.p12 /tls/unreadable.p12
chmod 0400 /tls/trusted.p12 /tls/untrusted.p12
chmod 0000 /tls/unreadable.p12
'@
    Write-Host "Generating disposable PKCS12 truststores..."
    Run-Helper 'create-truststores' 'eclipse-temurin:21-jdk' $truststoreScript @('--env', 'DB_TRUSTSTORE_PASSWORD')

    $containers.Add($mysql)
    Invoke-Docker -Arguments @('run', '--detach', '--name', $mysql, '--network', $network,
        '--network-alias', 'mysql-tls', '--network-alias', 'mysql-wrong', '--mount',
        "type=volume,src=$volume,dst=/tls,readonly", '--env', 'MYSQL_ROOT_PASSWORD', '--env',
        'MYSQL_DATABASE', '--env', 'MYSQL_USER', '--env', 'MYSQL_PASSWORD', $MySqlImage,
        '--require-secure-transport=ON', '--ssl-ca=/tls/ca.pem', '--ssl-cert=/tls/server.pem',
        '--ssl-key=/tls/server.key', '--tls-version=TLSv1.2,TLSv1.3', '--lower-case-table-names=1',
        '--character-set-server=utf8mb4', '--collation-server=utf8mb4_0900_ai_ci',
        ('--sql-mode=' + ($expectedSqlModes -join ','))) | Out-Null
    $deadline = [DateTime]::UtcNow.AddSeconds(120)
    do {
        $ready = Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c',
            'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem -Nse "SELECT 1"') -AllowFailure
        if ($ready.Code -eq 0 -and $ready.Output.Trim() -eq '1') { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    Assert-Check ($ready.Code -eq 0 -and $ready.Output.Trim() -eq '1') 'Isolated MySQL is ready with verified TLS transport'

    $configurationScript = @'
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem -Nse "SELECT VERSION(), @@lower_case_table_names, @@character_set_server, @@collation_server, @@GLOBAL.sql_mode, @@require_secure_transport;"
'@
    $configuration = (Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $configurationScript)).Output.Trim() -split "`t"
    Assert-Check ($configuration.Count -eq 6 -and $configuration[0] -match ('^' + [regex]::Escape($expectedPatch) + '($|[-+])')) 'Observed MySQL server patch matches the selected image metadata'
    Write-Host "Observed MySQL server version: $($configuration[0])"
    $actualModes = @($configuration[4] -split ',' | Sort-Object) -join ','
    $azureModes = @($expectedSqlModes | Sort-Object) -join ','
    Assert-Check ($configuration[1] -eq '1' -and $configuration[2] -eq 'utf8mb4' -and
        $configuration[3] -eq 'utf8mb4_0900_ai_ci' -and $actualModes -eq $azureModes -and $configuration[5] -eq '1') 'Fresh database matches Azure case/charset/collation/SQL modes and requires secure transport'
    Write-Host "Observed MySQL configuration: lower_case_table_names=$($configuration[1]); character_set_server=$($configuration[2]); collation_server=$($configuration[3]); require_secure_transport=$($configuration[5])"
    Write-Host "Observed MySQL SQL modes: $($configuration[4])"

    $permissionScript = @'
set -eu
test "$(id -u)" = 10001
test -r /run/secrets/trusted.p12
test ! -r /run/secrets/unreadable.p12
test ! -w /app/app.jar
test ! -w /app
test "$(stat -c '%u:%g:%a' /app/app.jar)" = '0:0:444'
test "$(stat -c '%u:%g:%a' /app/.cloud-runtime)" = '0:0:444'
test ! -w /app/.cloud-runtime
if rm /app/.cloud-runtime 2>/dev/null; then exit 1; fi
test -f /app/.cloud-runtime
test "$(stat -c '%u:%g:%a' /run/secrets/trusted.p12)" = '10001:10001:400'
'@
    $permissions = "$prefix-permissions"
    $containers.Add($permissions)
    Invoke-Docker -Arguments @('run', '--name', $permissions, '--entrypoint', 'sh', '--mount',
        "type=volume,src=$volume,dst=/run/secrets,readonly", $Image, '-c', $permissionScript) | Out-Null
    Assert-Check $true 'UID 10001 reads truststore and cannot modify/remove runtime JAR or cloud marker'

    $localPermissions = "$prefix-local-permissions"
    $containers.Add($localPermissions)
    Invoke-Docker -Arguments @('run', '--name', $localPermissions, '--entrypoint', 'sh', $LocalImage,
        '-c', 'test "$(id -u)" = 10001 && test ! -e /app/.cloud-runtime && test ! -w /app && test "$(stat -c ''%u:%g:%a'' /app/app.jar)" = ''0:0:444''') | Out-Null
    Assert-Check $true 'Local image has no cloud marker and preserves non-root/read-only JAR permissions'

    $url = 'jdbc:mysql://mysql-tls:3306/pharmassist?sslMode=VERIFY_IDENTITY&connectTimeout=3000&socketTimeout=3000'
    $missingProfile = Start-App 'profile-missing' $url -OmitProfile
    Assert-Rejected $missingProfile '\[PROFILE_POLICY\]' 'Cloud image rejects a missing active profile before a connection opens' -BeforeConnection
    foreach ($profile in @('', 'prod', 'Staging', 'default', 'local', 'staging,local')) {
        $suffix = if ($profile -eq '') { 'empty' } else { $profile.ToLowerInvariant().Replace(',', '-') }
        $invalidProfile = Start-App "profile-$suffix" $url -Profile $profile
        Assert-Rejected $invalidProfile '\[PROFILE_POLICY\]' "Cloud image rejects unsupported profile configuration ($suffix) before a connection opens" -BeforeConnection
    }
    $runtimeOverride = Start-App 'profile-runtime-override' $url -Profile 'local' -ExtraEnvironment @{
        PHARMASSIST_RUNTIME = 'local'
        _JAVA_OPTIONS = '-Dpharmassist.runtime=local'
    }
    Assert-Rejected $runtimeOverride '\[PROFILE_POLICY\]' 'Environment/JVM runtime hints cannot disable the cloud marker policy' -BeforeConnection

    # Provision only this generated database. Credential-bearing SQL is expanded by the shell's
    # printf builtin into a pipe; the mysql process receives SQL on stdin, never in its argv.
    Set-TestEnvironment 'PA_MIGRATOR_PASSWORD' $secretValues[3]
    $migrationAccountScript = @'
set -eu
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
printf "CREATE USER 'pharmassist_migrator'@'%%' IDENTIFIED BY '%s' REQUIRE SSL;\nGRANT SELECT, INSERT, CREATE, INDEX, REFERENCES ON pharmassist.* TO 'pharmassist_migrator'@'%%';\nGRANT CREATE, UPDATE ON pharmassist.flyway_schema_history TO 'pharmassist_migrator'@'%%';\n" "$PA_MIGRATOR_PASSWORD" |
mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem
'@
    Invoke-Docker -Arguments @('exec', '--env', 'PA_MIGRATOR_PASSWORD', $mysql, 'sh', '-c', $migrationAccountScript) | Out-Null
    Set-TestEnvironment 'DB_URL' $url
    Set-TestEnvironment 'DB_PASSWORD' $secretValues[3]
    Set-TestEnvironment 'DB_TRUSTSTORE_URL' 'file:/run/secrets/trusted.p12'
    $migrationContainer = "$prefix-migrator"
    $containers.Add($migrationContainer)
    $migrationArguments = @('run', '--name', $migrationContainer, '--network', $network,
        '--mount', "type=volume,src=$volume,dst=/run/secrets,readonly", '--env', 'SPRING_PROFILES_ACTIVE=staging',
        '--env', 'DB_USERNAME=pharmassist_migrator')
    foreach ($key in @('DB_URL', 'DB_PASSWORD', 'PHARMASSIST_CORS_ALLOWED_ORIGINS',
        'DB_TRUSTSTORE_URL', 'DB_TRUSTSTORE_PASSWORD', 'DB_TRUSTSTORE_TYPE')) { $migrationArguments += @('--env', $key) }
    $migrationResult = Invoke-Docker -Arguments ($migrationArguments + @('--entrypoint', 'java', $Image,
        '-Dloader.main=com.pharmassist.migration.MigrationApplication', '-cp', '/app/app.jar',
        'org.springframework.boot.loader.launch.PropertiesLauncher')) -AllowFailure
    $migrationLogs = (Invoke-Docker -Arguments @('logs', $migrationContainer)).Output
    foreach ($secret in $secretValues) {
        if ($migrationLogs.Contains($secret)) { throw 'A synthetic secret appeared in migration logs.' }
    }
    if ($EvidenceDirectory) {
        New-Item -ItemType Directory -Path $EvidenceDirectory -Force | Out-Null
        $migrationLogs | Set-Content -Encoding utf8 -LiteralPath (Join-Path $EvidenceDirectory 'staging-migrator.log')
    }
    Assert-Check ($migrationResult.Code -eq 0 -and $migrationLogs -match 'MIGRATION_COMPLETE' -and $migrationLogs -notmatch 'Tomcat started') 'One-shot staging migration completes before the runtime starts'
    Set-TestEnvironment 'DB_PASSWORD' $secretValues[1]
    $runtimeGrantsScript = @'
set -eu
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
{
    printf "REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'pharmassist_app'@'%%';\nALTER USER 'pharmassist_app'@'%%' REQUIRE SSL;\n"
    for table in connection_check pharmaceutical_form route_of_administration unit active_ingredient dataset_version source_document medication_product medication_source medication_route medication_active_ingredient sample_medication_import medication_section_coverage validation_record user_account spring_session spring_session_attributes auth_session_activity auth_rate_limit patient_tckn tckn_rate_limit patient_health_profile patient_profile_list_state patient_profile_entry excipient excipient_source; do
        printf "GRANT SELECT, INSERT, UPDATE, DELETE ON pharmassist.%s TO 'pharmassist_app'@'%%';\n" "$table"
    done
    printf "GRANT SELECT ON pharmassist.flyway_schema_history TO 'pharmassist_app'@'%%';\nREVOKE CREATE ON pharmassist.flyway_schema_history FROM 'pharmassist_migrator'@'%%';\nALTER USER 'pharmassist_migrator'@'%%' ACCOUNT LOCK;\n"
} | mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem
'@
    Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $runtimeGrantsScript) | Out-Null
    $grantCheckScript = @'
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem -Nse "SELECT COUNT(*) FROM information_schema.table_privileges WHERE TABLE_SCHEMA='pharmassist' AND GRANTEE LIKE '%pharmassist_app%'; SELECT account_locked FROM mysql.user WHERE user='pharmassist_migrator';"
'@
    $grantCheck = (Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $grantCheckScript)).Output.Trim() -replace "`r", ''
    Assert-Check ($grantCheck -eq "105`nY") 'Runtime receives table DML and history SELECT after migration; migrator is locked'

    $app = Start-App 'valid-staging' $url -Publish
    $baseUrl = Get-AppUrl $app
    Assert-Check (Wait-Healthy $baseUrl) 'Valid staging with trusted CA and matching hostname reports health UP'
    $ping = Invoke-RestMethod "$baseUrl/api/ping" -TimeoutSec 3
    Assert-Check ($ping.status -eq 'ok') 'Ping endpoint returns ok'
    $migrationScript = @'
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem -Nse "SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM pharmassist.flyway_schema_history WHERE success=1; SELECT GROUP_CONCAT(checksum ORDER BY installed_rank) FROM pharmassist.flyway_schema_history WHERE success=1 AND version IN ('6','7','8'); SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='pharmassist' AND table_name='medication_product';"
'@
    $expectedMigrations = '^1,2,2\.1,3,4,5,6,7,8\r?\n-605039843,-553852777,1975835585\r?\n1$'
    $migrations = (Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $migrationScript)).Output.Trim()
    Assert-Check ($migrations -match $expectedMigrations) 'Flyway history through V8, V6/V7/V8 checksums and core medication table verified'
    $tlsScript = @'
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --protocol=TCP -h127.0.0.1 -uroot --ssl-mode=VERIFY_IDENTITY --ssl-ca=/tls/ca.pem -Nse "SELECT DISTINCT s.VARIABLE_VALUE FROM performance_schema.status_by_thread s JOIN performance_schema.threads t ON t.THREAD_ID=s.THREAD_ID WHERE t.PROCESSLIST_USER='pharmassist_app' AND s.VARIABLE_NAME='Ssl_version';"
'@
    $tls = (Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $tlsScript)).Output.Trim()
    Assert-Check ($tls -match '^TLSv1\.[23](\r?\nTLSv1\.[23])*$') 'Application database sessions negotiate TLS 1.2 or TLS 1.3'
    Write-Host ('Observed application TLS version(s): ' + ($tls -replace '\r?\n', ', '))

    $wrongHostname = Start-App 'wrong-hostname' ($url.Replace('mysql-tls:', 'mysql-wrong:'))
    Assert-Rejected $wrongHostname '\[DATABASE_UNAVAILABLE\][^\r\n]*CertificateException' 'Wrong certificate hostname is rejected by TLS identity verification before HTTP' -HandshakeFailure
    $untrusted = Start-App 'untrusted-ca' $url 'untrusted.p12'
    Assert-Rejected $untrusted '\[DATABASE_UNAVAILABLE\][^\r\n]*(CertPathValidatorException|CertPathBuilderException|ValidatorException)' 'Untrusted synthetic CA is rejected by certificate-path validation before HTTP' -HandshakeFailure
    $disabled = Start-App 'disabled-tls' ($url.Replace('VERIFY_IDENTITY', 'DISABLED'))
    Assert-Rejected $disabled '\[DB_URL_TLS\]' 'Disabled TLS fails before a datasource connection opens' -BeforeConnection
    $unreadable = Start-App 'unreadable-truststore' $url 'unreadable.p12'
    Assert-Rejected $unreadable '\[TRUSTSTORE_UNREADABLE\]' 'Unreadable runtime truststore fails before a datasource connection opens' -BeforeConnection
    foreach ($spelling in @('DATA_SOURCE_PROPERTIES', 'DATASOURCEPROPERTIES')) {
        $variableName = "SPRING_DATASOURCE_HIKARI_${spelling}_SSLMODE"
        $overrides = @{}
        $overrides[$variableName] = 'DISABLED'
        $suffix = $spelling.ToLowerInvariant().Replace('_', '-')
        $conflicting = Start-App "conflicting-$suffix" $url 'trusted.p12' -ExtraEnvironment $overrides
        Assert-Rejected $conflicting '\[DATASOURCE_TLS_PROPERTY\]' "Conflicting datasource TLS property ($spelling) fails before a connection opens" -BeforeConnection
    }

    $localUrl = $url
    $localApp = Start-App 'valid-local' $localUrl -Local -OmitProfile -Publish -ExtraEnvironment @{ PORT = '9099' }
    $localBaseUrl = Get-AppUrl $localApp
    Assert-Check (Wait-Healthy $localBaseUrl) 'Local image verifies the CA/hostname and ignores ambient PORT on port 8080'
    $localPing = Invoke-RestMethod "$localBaseUrl/api/ping" -TimeoutSec 3
    Assert-Check ($localPing.status -eq 'ok') 'Local image ping endpoint returns ok'
    $localMigrations = (Invoke-Docker -Arguments @('exec', $mysql, 'sh', '-c', $migrationScript)).Output.Trim()
    Assert-Check ($localMigrations -match $expectedMigrations) 'Local image preserves Flyway history through V8 and V6/V7/V8 checksums on the isolated database'
    $localOverride = Start-App 'local-server-port' $localUrl -Local -OmitProfile -Publish -ContainerPort 8181 -ExtraEnvironment @{
        PORT = '9099'
        SERVER_PORT = '8181'
    }
    Assert-Check (Wait-Healthy (Get-AppUrl $localOverride 8181)) 'Local image preserves explicit SERVER_PORT override'

    $imageConfiguration = (Invoke-Docker -Arguments @('image', 'inspect', '--format', '{{json .Config}}', $Image)).Output
    $imageHistory = (Invoke-Docker -Arguments @('history', '--no-trunc', '--format', '{{.CreatedBy}}', $Image)).Output
    $validLogs = (Invoke-Docker -Arguments @('logs', $app)).Output
    $localLogs = (Invoke-Docker -Arguments @('logs', $localApp)).Output
    $localImageConfiguration = (Invoke-Docker -Arguments @('image', 'inspect', '--format', '{{json .Config}}', $LocalImage)).Output
    foreach ($secret in $secretValues) {
        if ($imageConfiguration.Contains($secret) -or $imageHistory.Contains($secret) -or $validLogs.Contains($secret) -or
            $localImageConfiguration.Contains($secret) -or $localLogs.Contains($secret)) {
            throw 'A synthetic secret appeared in image metadata/history or application logs.'
        }
    }
    Assert-Check $true 'Image metadata/history and application logs contain none of the synthetic secret sentinels'
    $payloadContainer = "$prefix-image-payload"
    $containers.Add($payloadContainer)
    $files = (Invoke-Docker -Arguments @('run', '--name', $payloadContainer, '--entrypoint', 'sh', $Image,
        '-c', 'find /app /run/secrets -type f')).Output.Trim()
    $payloadFiles = @($files -split '\r?\n' | Sort-Object)
    Assert-Check (($payloadFiles -join ',') -eq '/app/.cloud-runtime,/app/app.jar,/app/start-cloud.sh') 'Cloud image payload contains only the application JAR, immutable runtime marker and cloud startup script before mounts'

    $temporaryDirectory = Join-Path ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../target'))) $prefix
    New-Item -ItemType Directory -Path $temporaryDirectory -Force | Out-Null
    $jarPath = Join-Path $temporaryDirectory 'app.jar'
    Invoke-Docker -Arguments @('cp', "${payloadContainer}:/app/app.jar", $jarPath) | Out-Null
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        foreach ($entry in $archive.Entries) {
            if ($entry.FullName -match '(?i)(^|/)(\.env[^/]*|[^/]+\.(pem|crt|cer|der|key|p12|pfx|jks|jceks|pkcs12|keystore|truststore))$') {
                throw 'An unexpected certificate/key/environment resource is packaged in the application JAR.'
            }
            $stream = $entry.Open()
            $reader = [IO.StreamReader]::new($stream)
            try { $content = $reader.ReadToEnd() }
            finally { $reader.Dispose(); $stream.Dispose() }
            foreach ($secret in $secretValues) {
                if ($content.Contains($secret)) { throw 'A synthetic secret was found in an application JAR entry.' }
            }
        }
    }
    finally { $archive.Dispose() }
    Assert-Check $true 'Application JAR has no synthetic secrets or provider certificate/key/truststore/environment resources'
    Write-Host "Completed $($checks.Count) checks against isolated local resources. No cloud verification performed."
}
finally {
    foreach ($container in $containers) {
        Invoke-Docker -Arguments @('rm', '--force', '--volumes', $container) -AllowFailure | Out-Null
    }
    if ($createdVolume) { Invoke-Docker -Arguments @('volume', 'rm', $volume) -AllowFailure | Out-Null }
    if ($createdNetwork) { Invoke-Docker -Arguments @('network', 'rm', $network) -AllowFailure | Out-Null }
    if ($temporaryDirectory -and (Test-Path -LiteralPath $temporaryDirectory)) {
        # Validate this generated path before the recursive delete on Windows.
        $resolved = [IO.Path]::GetFullPath($temporaryDirectory)
        $separator = [IO.Path]::DirectorySeparatorChar
        $verificationRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../target')).TrimEnd($separator) + $separator
        if ($resolved.StartsWith($verificationRoot, [StringComparison]::OrdinalIgnoreCase) -and
            [IO.Path]::GetFileName($resolved) -eq $prefix) {
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    }
    foreach ($name in $savedEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process')
    }
}
