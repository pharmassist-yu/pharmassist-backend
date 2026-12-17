param(
    [string]$Image = 'pharmassist-backend:scrum114-privsep',
    [string]$MySqlImage = 'mysql:8.4@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378',
    [string]$EvidenceDirectory = '',
    [switch]$RunMaven,
    # Optional SCRUM-111/112/113 acceptance: a pharmassist-data checkout with the sample importer and the
    # 20 SCRUM-119 JSON samples. Requires -RunMaven, Python and mysql-connector-python.
    [string]$DataRepository = '',
    # Defaults to <DataRepository>/samples/scrum-119.
    [string]$Scrum119Samples = ''
)

# SCRUM-114 phase 2.2: local-only verification of the admin / migrator / runtime account model and of
# the M1-gated Maven database tests. Every resource is new, uniquely named and removed in `finally`.
# No cloud host is contacted. Secrets are random per run, live only in process environment variables
# and are never printed. Run from the repository root:
#   powershell -NoProfile -File scripts/verify-privilege-separation.ps1 [-RunMaven]
$ErrorActionPreference = 'Stop'
$repository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$prefix = 'pharmassist-scrum114-privsep-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$network = "$prefix-network"
$tlsVolume = "$prefix-tls"
$dataVolume = "$prefix-data"
$mysql = "$prefix-mysql"
$schema = 'pharmassist_staging'
$schemaGrantName = $schema.Replace('_', '\_').Replace('%', '\%')
$schemaGrant = '`' + $schemaGrantName + '`'
$nearSchema = $schema.Replace('_', 'x')
$nonce = [guid]::NewGuid().ToString('N')
$testSchema = 'pharmassist_test_' + $nonce.Substring(0, 12)
$containers = [System.Collections.Generic.List[string]]::new()
$checks = [System.Collections.Generic.List[string]]::new()
$argumentInspections = 0
$runSucceeded = $false
$savedEnvironment = @{}
$created = @{ Network = $false; Tls = $false; Data = $false }
$fixtureDirectory = Join-Path ([IO.Path]::GetTempPath()) $prefix
$expectedHistory = "1`t1238033334`t1`n2`t270210483`t1`n2.1`t-1481248648`t1`n3`t871703047`t1`n4`t772848217`t1`n5`t2075387523`t1`n6`t-605039843`t1`n7`t-553852777`t1`n8`t1975835585`t1`n9`t215617505`t1"
# Check the reviewed pins before allocating Docker resources. Never derive the trusted checksum from new SQL.
$v6Files = @(Get-ChildItem -LiteralPath (Join-Path $repository 'src/main/resources/db/migration') -File -Filter 'V6__*.sql')
$v7Files = @(Get-ChildItem -LiteralPath (Join-Path $repository 'src/main/resources/db/migration') -File -Filter 'V7__*.sql')
$v8Files = @(Get-ChildItem -LiteralPath (Join-Path $repository 'src/main/resources/db/migration') -File -Filter 'V8__*.sql')
$v9Files = @(Get-ChildItem -LiteralPath (Join-Path $repository 'src/main/resources/db/migration') -File -Filter 'V9__*.sql')
$pinnedVersions = @(($expectedHistory -split "`n") | ForEach-Object { ($_ -split "`t")[0] })
if ($v9Files.Count -ne 1 -or $v8Files.Count -ne 1 -or $v7Files.Count -ne 1 -or $v6Files.Count -ne 1 -or ($pinnedVersions -join ',') -notmatch '(^|,)5,6,7,8,9$') {
    throw 'Reconcile SCRUM-130 V6 SQL, reviewed checksum, grants and upgrade rollback before testing V6 to V7.'
}
$applicationTables = @('connection_check', 'pharmaceutical_form', 'route_of_administration', 'unit',
    'active_ingredient', 'dataset_version', 'source_document', 'medication_product', 'medication_source',
    'medication_route', 'medication_active_ingredient', 'sample_medication_import', 'medication_section_coverage',
    'validation_record', 'user_account', 'spring_session', 'spring_session_attributes', 'auth_session_activity',
    'auth_rate_limit', 'patient_tckn', 'tckn_rate_limit',
    'patient_health_profile', 'patient_profile_list_state', 'patient_profile_entry', 'excipient', 'excipient_source')
# Tables added after the V1/V2 baseline that the incremental upgrade scenario rolls back and re-applies.
$upgradeTables = @('sample_medication_import', 'medication_section_coverage', 'validation_record', 'user_account',
    'spring_session', 'spring_session_attributes', 'auth_session_activity', 'auth_rate_limit', 'patient_tckn', 'tckn_rate_limit',
    'patient_health_profile', 'patient_profile_list_state', 'patient_profile_entry', 'excipient', 'excipient_source')
if ($DataRepository -and -not $RunMaven) { throw '-DataRepository requires -RunMaven.' }
if (-not $EvidenceDirectory) {
    $EvidenceDirectory = Join-Path ([Environment]::GetFolderPath('Desktop')) ("PharmAssist-SCRUM114-Evidence\" +
        (Get-Date -Format 'yyyy-MM-dd') + '-privsep-' + $prefix.Substring($prefix.Length - 12))
}
$results = [ordered]@{ Prefix = $prefix; MySqlImage = $MySqlImage; Image = $Image; CloudAccessed = $false }
$results.M1 = [ordered]@{ Status = 'NOT_RUN'; FreshReports = $false }
$results.M2 = [ordered]@{ Status = 'UNRESOLVED'; MigratorPrivileges = @('SELECT', 'INSERT', 'CREATE', 'INDEX', 'REFERENCES') }
$results.M3 = [ordered]@{ Status = 'UNRESOLVED'; SqlTransport = 'stdin'; ProcessArgumentsInspected = 0; NoSecretLogs = $false }
$results.L1 = [ordered]@{ Status = 'UNRESOLVED'; Scenarios = @(); NoHttpDuringFailures = $false }

function Invoke-Docker {
    param([string[]]$Arguments, [switch]$AllowFailure, [AllowEmptyString()][string]$StandardInput)
    foreach ($secret in @($script:secretValues)) {
        $escaped = if ($secret) { "'" + $secret.Replace('\','\\').Replace("'","''") + "'" } else { '' }
        if ($secret -and @($Arguments | Where-Object { $_.Contains($secret) -or $_.Contains($escaped) }).Count -ne 0) {
            throw 'Secret handling check failed: a generated secret would enter a process argument.'
        }
    }
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    # Shell/SQL snippets must reach Linux containers with LF line endings regardless of file encoding.
    $Arguments = @($Arguments | ForEach-Object { $_ -replace "`r", '' })
    $nativeArguments = $Arguments
    if ($PSVersionTable.PSVersion.Major -lt 7) {
        $nativeArguments = @($Arguments | ForEach-Object { $_.Replace('"', '\"') })
    }
    try {
        if ($PSBoundParameters.ContainsKey('StandardInput')) {
            $lines = @($StandardInput | & docker @nativeArguments 2>&1)
        } else { $lines = @(& docker @nativeArguments 2>&1) }
        $code = $LASTEXITCODE
    }
    finally { $ErrorActionPreference = $previousPreference }
    $output = ($lines | ForEach-Object { $_.ToString() }) -join "`n"
    Assert-NoSecrets $output 'Docker output'
    if ($code -ne 0 -and -not $AllowFailure) {
        # Never echo arguments, environment values or raw container output on failure.
        throw "Docker $($Arguments[0]) failed (exit $code)."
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

function New-Secret([string]$Label) {
    # Exercise SQL escaping and environment transport with quote/backslash/dollar characters.
    $value = "pa114-$Label-" + [guid]::NewGuid().ToString('N')
    # The official image bootstraps root itself; quoting probes target our account-creation path.
    if ($Label -ne 'admin') { $value += ([string][char]39) + ([string][char]92) + ([string][char]36) }
    return $value
}

function New-RateLimitKey {
    # SCRUM-132: a disposable HMAC key of 32 bytes from the OS CSPRNG. It travels only through
    # the environment (docker --env NAME), never argv, and is scanned for in every container log.
    $bytes = New-Object byte[] 32
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($bytes) } finally { $generator.Dispose() }
    [Convert]::ToBase64String($bytes)
}

function ConvertTo-SqlLiteral([string]$Value) {
    # The disposable server uses the explicit Azure SQL modes (no NO_BACKSLASH_ESCAPES).
    "'" + $Value.Replace('\', '\\').Replace("'", "''") + "'"
}

function Assert-NoSecrets([string]$Text, [string]$Location) {
    foreach ($secret in @($script:secretValues)) {
        if ($secret -and ($Text.Contains($secret) -or $Text.Contains((ConvertTo-SqlLiteral $secret)))) {
            throw "A generated secret appeared in $Location."
        }
    }
}

# SQL always travels over stdin, including CREATE USER statements. Passwords never enter mysql argv.
function Invoke-Sql {
    param([string]$User, [string]$Password, [string]$Sql, [string]$Database = '', [switch]$Socket,
          [string]$SslMode = 'VERIFY_IDENTITY', [switch]$AllowFailure, [switch]$InspectArguments)
    Set-TestEnvironment 'MYSQL_PWD' $Password
    Set-TestEnvironment 'PA_DB' $Database
    Set-TestEnvironment 'PA_USER' $User
    Set-TestEnvironment 'PA_SSL' $SslMode
    $client = if ($Socket) { 'mysql --protocol=socket -u"$PA_USER"' }
              else { 'mysql --protocol=TCP -h mysql-tls -P 3306 -u"$PA_USER" --ssl-mode="$PA_SSL" --ssl-ca=/tls/ca.pem' }
    $arguments = @('exec', '--interactive', '-e', 'MYSQL_PWD', '-e', 'PA_DB', '-e', 'PA_USER', '-e', 'PA_SSL')
    $shell = 'export MYSQL_HISTFILE=/dev/null; if [ -n "${PA_DB:-}" ]; then set -- "$PA_DB"; else set --; fi; exec ' + $client + ' -N -s --raw "$@"'
    if ($InspectArguments) {
        for ($index = 0; $index -lt $script:sqlSecretValues.Count; $index++) {
            $key = "PA_SCAN_SECRET_$index"
            Set-TestEnvironment $key $script:sqlSecretValues[$index]
            $arguments += @('-e', $key)
            $escapedKey = "PA_SCAN_ESCAPED_$index"
            Set-TestEnvironment $escapedKey (ConvertTo-SqlLiteral $script:sqlSecretValues[$index])
            $arguments += @('-e', $escapedKey)
        }
        # SLEEP keeps the real mysql client alive while its argv is inspected. awk reads
        # secrets from ENVIRON, so the scanner itself never receives a secret argument.
        $shell = @'
set -eu
export MYSQL_HISTFILE=/dev/null
if [ -n "${PA_DB:-}" ]; then set -- "$PA_DB"; else set --; fi
exec 3<&0
CLIENT <&3 &
client_pid=$!
sleep 0.2
case "$(readlink /proc/$client_pid/exe)" in */mysql) ;; *) exit 78 ;; esac
if ! awk 'BEGIN { RS="\0"; found=0 } { if(index($0,"mysql")>0) found=1; if($0=="-e" || $0~/^--execute($|=)/ || index(toupper($0),"CREATE USER")>0 || index(toupper($0),"IDENTIFIED BY")>0) exit 77; for(i=0;i<5;i++) { value=ENVIRON["PA_SCAN_SECRET_" i]; escaped=ENVIRON["PA_SCAN_ESCAPED_" i]; if((length(value)>0 && index($0,value)>0) || (length(escaped)>0 && index($0,escaped)>0)) exit 77 } } END { if(!found) exit 78 }' "/proc/$client_pid/cmdline"; then
    kill "$client_pid" 2>/dev/null || true
    wait "$client_pid" 2>/dev/null || true
    exit 77
fi
wait "$client_pid"
'@
        $shell = $shell.Replace('CLIENT', ($client + ' -N -s --raw "$@"'))
        $Sql += "`nSELECT SLEEP(2);"
    }
    try {
        $result = Invoke-Docker -Arguments ($arguments + @($mysql, 'sh', '-c', $shell)) -StandardInput ($Sql -replace "`r", '') -AllowFailure
    } finally { Set-TestEnvironment 'MYSQL_PWD' $null }
    if ($InspectArguments -and $result.Code -eq 0) { $script:argumentInspections++ }
    if ($result.Code -ne 0 -and -not $AllowFailure) {
        $vendorCode = [regex]::Match($result.Output, 'ERROR (\d+)').Groups[1].Value
        $component = if ($result.Output -match '(?i)awk') { 'argv scanner' }
                     elseif ($result.Output -match '(?i)mysql:') { 'mysql client' }
                     elseif ($result.Output -match '(?i)sh:|syntax error') { 'shell' }
                     elseif ($result.Output -match '(?i)docker|daemon|exec|stdin|input') { 'docker input' }
                     else { 'SQL transport' }
        $shellReason = [regex]::Match($result.Output, '(?i)Permission denied|Bad file descriptor|No such file or directory|syntax error|unbound variable|not found|ambiguous redirect|invalid option').Value
        $shellLine = [regex]::Match($result.Output, '(?i)(?:line )?\d+(?=: )').Value
        throw "SQL step failed for account $User (client exit $($result.Code), MySQL code $vendorCode, component $component, shell line $shellLine, reason $shellReason)."
    }
    $result
}

function Assert-Denied([string]$User, [string]$Password, [string]$Sql, [string]$Codes, [string]$Description) {
    $result = Invoke-Sql -User $User -Password $Password -Sql $Sql -Database $schema -AllowFailure
    Assert-Check ($result.Code -ne 0 -and $result.Output -match "ERROR ($Codes)\b") $Description
}

function Set-AppEnvironment([string]$User, [string]$Password, [string]$Url) {
    Set-TestEnvironment 'SPRING_PROFILES_ACTIVE' 'staging'
    Set-TestEnvironment 'DB_URL' $Url
    Set-TestEnvironment 'DB_USERNAME' $User
    Set-TestEnvironment 'DB_PASSWORD' $Password
    Set-TestEnvironment 'PHARMASSIST_CORS_ALLOWED_ORIGINS' 'https://app.example.invalid'
    Set-TestEnvironment 'DB_TRUSTSTORE_URL' 'file:/run/secrets/trusted.p12'
    Set-TestEnvironment 'DB_TRUSTSTORE_TYPE' 'PKCS12'
}

$appEnvironment = @('SPRING_PROFILES_ACTIVE', 'DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'PHARMASSIST_CORS_ALLOWED_ORIGINS',
    'DB_TRUSTSTORE_URL', 'DB_TRUSTSTORE_PASSWORD', 'DB_TRUSTSTORE_TYPE', 'PHARMASSIST_RATE_LIMIT_HMAC_KEY',
    'PHARMASSIST_TCKN_ENCRYPTION_KEY', 'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY')

function Start-Runtime([string]$Suffix, [string]$User, [string]$Password, [string]$Url = $script:stagingUrl,
                       [switch]$Publish, [hashtable]$ExtraEnvironment = @{}) {
    Set-AppEnvironment $User $Password $Url
    Set-TestEnvironment 'SPRING_FLYWAY_ENABLED' 'false'
    $name = "$prefix-$Suffix"
    $containers.Add($name)
    $arguments = @('run', '--detach', '--name', $name, '--network', $network,
        '--mount', "type=volume,src=$tlsVolume,dst=/run/secrets,readonly")
    $names = @('SPRING_FLYWAY_ENABLED') + $appEnvironment
    $restore = @{}
    foreach ($key in $ExtraEnvironment.Keys) {
        $restore[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        Set-TestEnvironment $key $ExtraEnvironment[$key]
        if ($null -eq $ExtraEnvironment[$key]) { $names = @($names | Where-Object { $_ -ne $key }) }
        elseif ($key -notin $names) { $names += $key }
    }
    foreach ($key in $names) { $arguments += @('--env', $key) }
    if ($Publish) { $arguments += @('--publish', '127.0.0.1::8080') }
    try { Invoke-Docker -Arguments ($arguments + @($Image)) | Out-Null }
    finally { foreach ($key in $restore.Keys) { [Environment]::SetEnvironmentVariable($key, $restore[$key], 'Process') } }
    $name
}

function Invoke-Migrator([string]$Suffix, [string]$Password) {
    # Same cloud image and JAR, different entry point: no web server, no published port.
    Set-AppEnvironment 'pharmassist_migrator' $Password $script:stagingUrl
    $name = "$prefix-$Suffix"
    $containers.Add($name)
    $arguments = @('run', '--name', $name, '--network', $network,
        '--mount', "type=volume,src=$tlsVolume,dst=/run/secrets,readonly")
    # Migration jobs receive no runtime cryptographic keys.
    foreach ($key in ($appEnvironment | Where-Object { $_ -notin @('PHARMASSIST_RATE_LIMIT_HMAC_KEY', 'PHARMASSIST_TCKN_ENCRYPTION_KEY', 'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY') })) { $arguments += @('--env', $key) }
    $arguments += @('--entrypoint', 'java', $Image, '-XX:MaxRAMPercentage=75.0',
        '-Dloader.main=com.pharmassist.migration.MigrationApplication', '-cp', '/app/app.jar',
        'org.springframework.boot.loader.launch.PropertiesLauncher')
    $run = Invoke-Docker -Arguments $arguments -AllowFailure
    $logs = (Invoke-Docker -Arguments @('logs', $name)).Output
    Assert-NoSecrets $logs 'migration logs'
    $logs | Set-Content -Encoding utf8 -LiteralPath (Join-Path $EvidenceDirectory ($Suffix + '.log'))
    $ports = (Invoke-Docker -Arguments @('inspect', '--format', '{{json .HostConfig.PortBindings}}', $name)).Output.Trim()
    [pscustomobject]@{ Name = $name; Code = $run.Code; Logs = $logs; Ports = $ports }
}

function Wait-Exited([string]$Name, [int]$Seconds = 90) {
    $httpObserved = $false
    $binding = (Invoke-Docker -Arguments @('port', $Name, '8080/tcp') -AllowFailure).Output.Trim()
    $base = if ($binding -match '^127\.0\.0\.1:(\d+)$') { 'http://127.0.0.1:' + $Matches[1] } else { $null }
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    do {
        $state = (Invoke-Docker -Arguments @('inspect', '--format', '{{.State.Running}}', $Name)).Output.Trim()
        if ($base) {
            try { $null = Invoke-WebRequest "$base/api/ping" -UseBasicParsing -TimeoutSec 1; $httpObserved = $true }
            catch { if ($null -ne $_.Exception.Response) { $httpObserved = $true } }
        }
        if ($state -eq 'false') { break }
        Start-Sleep -Seconds 1
    } while ([DateTime]::UtcNow -lt $deadline)
    [pscustomobject]@{
        Exited = ($state -eq 'false')
        ExitCode = (Invoke-Docker -Arguments @('inspect', '--format', '{{.State.ExitCode}}', $Name)).Output.Trim()
        Logs = (Invoke-Docker -Arguments @('logs', $Name)).Output
        HttpObserved = $httpObserved
    }
}

function Assert-RuntimeRejected([string]$Name, [string]$Rule, [string]$Description, [switch]$BeforeConnection) {
    $state = Wait-Exited $Name
    $valid = $state.Exited -and $state.ExitCode -ne '0' -and $state.Logs -match ('\[' + [regex]::Escape($Rule) + '\]') -and
        -not $state.HttpObserved -and $state.Logs -notmatch '(?i)Tomcat started|Netty started|Undertow started|Started BackendApplication'
    if ($BeforeConnection) { $valid = $valid -and $state.Logs -notmatch 'HikariPool.*Starting|HikariDataSource.*Starting' }
    Assert-Check $valid $Description
    return $state
}

function Wait-Healthy([string]$Name) {
    $binding = (Invoke-Docker -Arguments @('port', $Name, '8080/tcp')).Output.Trim()
    if ($binding -notmatch '^127\.0\.0\.1:(\d+)') { throw 'Unexpected HTTP port binding.' }
    $base = 'http://127.0.0.1:' + $Matches[1]
    $deadline = [DateTime]::UtcNow.AddSeconds(120)
    do {
        try { $health = Invoke-RestMethod "$base/actuator/health" -TimeoutSec 3; if ($health.status -eq 'UP') { return $base } } catch { }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    $null
}

function Get-History {
    (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Database $schema -Sql (
        'SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank')).Output.Trim() -replace "`r", ''
}

function Assert-DeploymentReady {
    # Admin-only read-only preflight. Runtime receives no metadata-management privileges.
    $appGrantee = "CONCAT(CHAR(39),'pharmassist_app',CHAR(39),'@',CHAR(39),'%',CHAR(39))"
    $migratorGrantee = "CONCAT(CHAR(39),'pharmassist_migrator',CHAR(39),'@',CHAR(39),'%',CHAR(39))"
    $grantScope = '(' + (ConvertTo-SqlLiteral $schema) + ',' + (ConvertTo-SqlLiteral $schemaGrantName) + ')'
    $actualApp = (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Sql (
        "SELECT TABLE_NAME, GROUP_CONCAT(PRIVILEGE_TYPE ORDER BY PRIVILEGE_TYPE SEPARATOR ',') FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE=$appGrantee AND TABLE_SCHEMA='$schema' GROUP BY TABLE_NAME ORDER BY TABLE_NAME")).Output.Trim() -replace "`r", ''
    $expectedApp = @($applicationTables | ForEach-Object { "$_`tDELETE,INSERT,SELECT,UPDATE" }) + @("active_ingredient_retirement`tSELECT", "flyway_schema_history`tSELECT")
    $expectedApp = ($expectedApp | Sort-Object) -join "`n"
    Assert-Check ($actualApp -eq $expectedApp) ("Admin preflight confirms exactly $($applicationTables.Count * 4) runtime DML grants plus retirement and history SELECT")
    $actualMigrator = (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Sql (
        "SELECT GROUP_CONCAT(PRIVILEGE_TYPE ORDER BY PRIVILEGE_TYPE SEPARATOR ',') FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE=$migratorGrantee AND TABLE_SCHEMA IN $grantScope")).Output.Trim()
    $scope = (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Sql (@"
SELECT
 (SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES WHERE GRANTEE IN ($appGrantee,$migratorGrantee) AND PRIVILEGE_TYPE <> 'USAGE'),
 (SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE (GRANTEE=$appGrantee OR (GRANTEE=$migratorGrantee AND TABLE_SCHEMA NOT IN $grantScope))),
 (SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE (GRANTEE=$migratorGrantee AND NOT (TABLE_SCHEMA='$schema' AND TABLE_NAME='flyway_schema_history' AND PRIVILEGE_TYPE='UPDATE' AND IS_GRANTABLE='NO')) OR (GRANTEE=$appGrantee AND TABLE_SCHEMA <> '$schema')),
 (SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE=$migratorGrantee AND IS_GRANTABLE='YES'),
 (SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE=$appGrantee AND IS_GRANTABLE='YES'),
 (SELECT COUNT(*) FROM mysql.role_edges WHERE TO_USER IN ('pharmassist_app','pharmassist_migrator'));
"@)).Output.Trim()
    $historyPrivilege = (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Sql (
        "SELECT PRIVILEGE_TYPE FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE=$migratorGrantee AND TABLE_SCHEMA='$schema' AND TABLE_NAME='flyway_schema_history'")).Output.Trim()
    Assert-Check ($actualMigrator -eq 'CREATE,INDEX,INSERT,REFERENCES,SELECT' -and $historyPrivilege -eq 'UPDATE' -and $scope -eq "0`t0`t0`t0`t0`t0" -and
        $script:results.M2.NearNameDenied) 'Migrator has only five literal-schema privileges; runtime has no schema/global/role/GRANT OPTION privileges'
    $accounts = (Invoke-Sql -User 'root' -Password $script:rootPassword -Socket -Sql (
        "SELECT CONCAT(User,':',ssl_type,':',account_locked) FROM mysql.user WHERE Host='%' AND User IN ('pharmassist_app','pharmassist_migrator') ORDER BY User")).Output.Trim() -replace "`r", ''
    Assert-Check ($accounts -eq "pharmassist_app:ANY:N`npharmassist_migrator:ANY:Y" -and
        (Get-History) -eq $expectedHistory -and $script:migrationComplete) 'Admin preflight confirms completed migration, REQUIRE SSL and locked migrator before runtime deployment'
    $script:results.M2.ExactPrivilegesVerified = $true
    $script:results.M2.RuntimeTableGrants = $actualApp
    $script:results.M2.MigratorSchemaGrants = $actualMigrator
    $script:results.M2.MigratorHistoryGrant = $historyPrivilege
    $script:results.M2.DeploymentPreflight = 'migration complete; app DML/history SELECT; migrator locked; no global grants'
}

try {
    Invoke-Docker -Arguments @('image', 'inspect', $Image) | Out-Null
    New-Item -ItemType Directory -Force -Path $EvidenceDirectory | Out-Null
    $rootPassword = New-Secret 'admin'; $migratorPassword = New-Secret 'migrator'; $appPassword = New-Secret 'app'
    $testPassword = New-Secret 'test'; $truststorePassword = New-Secret 'store'
    $rateLimitKey = New-RateLimitKey
    $tcknEncryptionKey = New-RateLimitKey
    $tcknLookupKey = New-RateLimitKey
    $sqlSecretValues = @($rootPassword, $migratorPassword, $appPassword, $testPassword, $truststorePassword)
    $secretValues = $sqlSecretValues + @($rateLimitKey, $tcknEncryptionKey, $tcknLookupKey)
    Set-TestEnvironment 'PHARMASSIST_RATE_LIMIT_HMAC_KEY' $rateLimitKey
    Set-TestEnvironment 'PHARMASSIST_TCKN_ENCRYPTION_KEY' $tcknEncryptionKey
    Set-TestEnvironment 'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY' $tcknLookupKey
    Set-TestEnvironment 'MYSQL_ROOT_PASSWORD' $rootPassword
    Set-TestEnvironment 'DB_TRUSTSTORE_PASSWORD' $truststorePassword
    Set-TestEnvironment 'PA_NONCE' $nonce

    Invoke-Docker -Arguments @('network', 'create', $network) | Out-Null; $created.Network = $true
    Invoke-Docker -Arguments @('volume', 'create', $tlsVolume) | Out-Null; $created.Tls = $true
    Invoke-Docker -Arguments @('volume', 'create', $dataVolume) | Out-Null; $created.Data = $true

    # Synthetic CA bound to this run's nonce (required by the M1 Maven gate); server cert valid for the
    # Docker alias and literal loopback only; an unrelated CA for negative checks.
    $certificates = @'
set -eu
cd /tls
openssl req -x509 -newkey rsa:2048 -sha256 -days 1 -nodes -keyout ca.key -out ca.pem -subj "/CN=PharmAssist isolated test $PA_NONCE" -addext basicConstraints=critical,CA:TRUE -addext keyUsage=critical,keyCertSign,cRLSign >/dev/null 2>&1
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj '/CN=mysql-tls' >/dev/null 2>&1
printf 'subjectAltName=DNS:mysql-tls,IP:127.0.0.1\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n' > server.ext
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 1 -sha256 -extfile server.ext -out server.pem >/dev/null 2>&1
rm -f ca.key server.csr ca.srl
chown 999:999 server.key
chmod 0400 server.key
chmod 0644 ca.pem server.pem
'@
    $containers.Add("$prefix-certificates")
    Invoke-Docker -Arguments @('run', '--name', "$prefix-certificates", '--env', 'PA_NONCE', '--entrypoint', 'sh',
        '--mount', "type=volume,src=$tlsVolume,dst=/tls", $MySqlImage, '-c', $certificates) | Out-Null
    $truststore = @'
set -eu
keytool -importcert -noprompt -alias ca -file /tls/ca.pem -keystore /tls/trusted.p12 -storetype PKCS12 -storepass:env DB_TRUSTSTORE_PASSWORD >/dev/null 2>&1
chown 10001:10001 /tls/trusted.p12
chmod 0400 /tls/trusted.p12
'@
    $containers.Add("$prefix-truststore")
    Invoke-Docker -Arguments @('run', '--name', "$prefix-truststore", '--env', 'DB_TRUSTSTORE_PASSWORD', '--entrypoint', 'sh',
        '--mount', "type=volume,src=$tlsVolume,dst=/tls", 'eclipse-temurin:21-jdk', '-c', $truststore) | Out-Null

    # Azure-matched server settings recorded from the earlier read-only Azure evidence.
    $containers.Add($mysql)
    Invoke-Docker -Arguments @('run', '--detach', '--name', $mysql, '--network', $network, '--network-alias', 'mysql-tls',
        '--network-alias', 'mysql-wrong', '--publish', '127.0.0.1::3306', '--env', 'MYSQL_ROOT_PASSWORD',
        '--mount', "type=volume,src=$tlsVolume,dst=/tls,readonly", '--mount', "type=volume,src=$dataVolume,dst=/var/lib/mysql",
        $MySqlImage, '--lower-case-table-names=1', '--character-set-server=utf8mb4', '--collation-server=utf8mb4_0900_ai_ci',
        '--sql-mode=ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO',
        '--require-secure-transport=ON', '--ssl-ca=/tls/ca.pem', '--ssl-cert=/tls/server.pem', '--ssl-key=/tls/server.key',
        '--tls-version=TLSv1.2,TLSv1.3') | Out-Null
    $deadline = [DateTime]::UtcNow.AddSeconds(180)
    do {
        $ready = Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql 'SELECT 1' -AllowFailure
        if ($ready.Code -eq 0 -and $ready.Output.Trim() -eq '1') { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    Assert-Check ($ready.Code -eq 0) 'Disposable MySQL 8.4 is ready'
    $server = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        'SELECT VERSION(), @@server_uuid, @@lower_case_table_names, @@character_set_server, @@collation_server, @@require_secure_transport')).Output.Trim().Split("`t")
    $results.ServerVersion = $server[0]
    Assert-Check ($server[0] -like '8.4.*' -and $server[2] -eq '1' -and $server[3] -eq 'utf8mb4' -and
        $server[4] -eq 'utf8mb4_0900_ai_ci' -and $server[5] -eq '1') 'Server matches the Azure case, charset, collation and secure-transport settings'
    $serverUuid = $server[1]

    # ---- Admin: database and accounts. The database collation is explicit and equals the migrations' table collation.
    $setup = @"
CREATE DATABASE $schema CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE $nearSchema CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE TABLE $nearSchema.scope_probe (id INT PRIMARY KEY);
CREATE USER 'pharmassist_migrator'@'%' IDENTIFIED BY $(ConvertTo-SqlLiteral $migratorPassword) REQUIRE SSL;
GRANT SELECT, INSERT, CREATE, INDEX, REFERENCES ON $schemaGrant.* TO 'pharmassist_migrator'@'%';
CREATE USER 'pharmassist_app'@'%' IDENTIFIED BY $(ConvertTo-SqlLiteral $appPassword) REQUIRE SSL;
GRANT SELECT ON $schemaGrant.* TO 'pharmassist_app'@'%';
"@
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql $setup -InspectArguments | Out-Null
    Assert-Check ($argumentInspections -ge 1) 'Credential-bearing SQL uses stdin; real mysql process argv contains no generated secret'
    $collation = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT default_character_set_name, default_collation_name FROM information_schema.schemata WHERE schema_name='$schema'")).Output.Trim()
    Assert-Check ($collation -eq "utf8mb4`tutf8mb4_unicode_ci") 'Staging schema is created empty with explicit utf8mb4 / utf8mb4_unicode_ci'
    $sslTypes = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT CONCAT(user, ':', ssl_type) FROM mysql.user WHERE user IN ('pharmassist_migrator','pharmassist_app') ORDER BY user")).Output.Trim() -replace "`r", ''
    Assert-Check ($sslTypes -eq "pharmassist_app:ANY`npharmassist_migrator:ANY") 'Migrator and runtime accounts are created with REQUIRE SSL'

    $script:stagingUrl = "jdbc:mysql://mysql-tls:3306/$schema" + '?sslMode=VERIFY_IDENTITY&connectTimeout=3000&socketTimeout=30000'

    # ---- Deployment ordering: runtime must refuse an unmigrated schema.
    $earlyConnection = Invoke-Sql -User 'pharmassist_app' -Password $appPassword -Database $schema -Sql 'SELECT DATABASE(), 1'
    Assert-Check ($earlyConnection.Output.Trim() -eq "$schema`t1") 'Runtime account can connect over verified TLS to the empty schema before readiness is evaluated'
    $early = Start-Runtime 'runtime-before-migration' 'pharmassist_app' $appPassword -Publish
    $null = Assert-RuntimeRejected $early 'SCHEMA_NOT_READY' 'Missing migration history specifically fails SCHEMA_NOT_READY before HTTP'
    $results.L1.Scenarios += 'missing history: SCHEMA_NOT_READY'
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql "REVOKE SELECT ON $schemaGrant.* FROM 'pharmassist_app'@'%'" | Out-Null

    # Prove the actual locking privilege required by the installed Flyway/MySQL versions.
    $withoutLock = Invoke-Migrator 'migrator-without-history-lock' $migratorPassword
    $ordinaryHistoryRead = Invoke-Sql -User 'pharmassist_migrator' -Password $migratorPassword -Database $schema -Sql 'SELECT COUNT(*) FROM flyway_schema_history'
    $lockProbe = Invoke-Sql -User 'pharmassist_migrator' -Password $migratorPassword -Database $schema -Sql 'SELECT * FROM flyway_schema_history FOR UPDATE' -AllowFailure
    $deniedCommand = [regex]::Match($lockProbe.Output, '(?i)(SELECT|UPDATE|DELETE|LOCK) command denied').Groups[1].Value.ToUpperInvariant()
    Assert-Check ($withoutLock.Code -ne 0 -and $withoutLock.Logs -match 'MIGRATION_FAILED' -and
        $ordinaryHistoryRead.Output.Trim() -eq '0' -and $lockProbe.Code -ne 0 -and $lockProbe.Output -match 'ERROR 1142\b') 'Five schema privileges permit plain history SELECT but reject FOR UPDATE with MySQL 1142'
    $results.M2.WithoutHistoryUpdate = [ordered]@{ ExitCode = $withoutLock.Code; MySqlCode = 1142; DeniedCommand = $deniedCommand; Query = 'SELECT * FROM flyway_schema_history FOR UPDATE'; PlainSelectSucceeded = $true }
    $emptyHistory = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql 'SELECT COUNT(*) FROM flyway_schema_history').Output.Trim()
    $probeTables = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT GROUP_CONCAT(TABLE_NAME ORDER BY TABLE_NAME) FROM information_schema.tables WHERE table_schema='$schema'")).Output.Trim()
    $emptyV1 = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql 'SELECT COUNT(*) FROM connection_check').Output.Trim()
    Assert-Check ($emptyHistory -eq '0' -and $emptyV1 -eq '0' -and $probeTables -eq 'connection_check,flyway_schema_history') 'The failed local privilege probe left only empty V1/history tables; no runtime data exists'
    $results.M2.CalibrationState = 'Empty V1/history tables explicitly reset only in this disposable fixture; no automatic cloud retry'
    # MySQL DDL is not transactional: reset only these two proven-empty tables in this new fixture.
    # This calibration is not a recovery procedure for a real deployment. Pregrant CREATE is required when
    # granting UPDATE on a table that does not yet exist; Flyway still creates its own history.
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "DROP TABLE $schema.connection_check, $schema.flyway_schema_history; GRANT CREATE, UPDATE ON $schema.flyway_schema_history TO 'pharmassist_migrator'@'%';") | Out-Null

    # ---- One-shot migration with five schema privileges and history-only UPDATE.
    $migration = Invoke-Migrator 'migrator' $migratorPassword
    Assert-Check ($migration.Code -eq 0 -and $migration.Logs -match 'MIGRATION_COMPLETE') 'One-shot migrator applies migrations and exits 0'
    $migrationComplete = $true
    Assert-Check ($migration.Logs -notmatch '(?i)tomcat|netty|undertow|web server|Started BackendApplication' -and
        ($migration.Ports -eq '{}' -or $migration.Ports -eq 'null')) 'Migrator process starts no web server and publishes no port'
    $history = Get-History
    Assert-Check ($history -eq $expectedHistory) 'Flyway V1/V2/V2.1/V3/V4/V5/V6/V7/V8/V9 succeeded with checksums 1238033334 / 270210483 / -1481248648 / 871703047 / 772848217 / 2075387523 / -605039843 / -553852777 / 1975835585 / 215617505'
    $v4Keys = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (@"
SELECT
 (SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='$schema' AND TABLE_NAME='medication_product' AND INDEX_NAME='uq_medication_product_dataset_version' AND NON_UNIQUE=0),
 (SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY ORDINAL_POSITION) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA='$schema' AND TABLE_NAME='validation_record' AND CONSTRAINT_NAME='fk_validation_record_product_version' AND REFERENCED_TABLE_NAME='medication_product');
"@)).Output.Trim()
    Assert-Check ($v4Keys -eq "medication_id,dataset_version_id`tmedication_id,dataset_version_id") 'Restricted migrator creates the V4 unique index and composite dataset-version key without ALTER'
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql "REVOKE CREATE ON $schema.flyway_schema_history FROM 'pharmassist_migrator'@'%'" | Out-Null
    Assert-Denied 'pharmassist_migrator' $migratorPassword "UPDATE connection_check SET note='forbidden' WHERE id=-1" '1142' 'Migrator history UPDATE does not allow UPDATE on application tables'
    Assert-Denied 'pharmassist_migrator' $migratorPassword 'DELETE FROM connection_check WHERE id=-1' '1142' 'Migrator cannot DELETE application data'
    Assert-Denied 'pharmassist_migrator' $migratorPassword 'ALTER TABLE connection_check ADD COLUMN forbidden INT' '1142' 'Migrator cannot ALTER application tables'
    Assert-Denied 'pharmassist_migrator' $migratorPassword "SELECT COUNT(*) FROM $nearSchema.scope_probe" '1142' 'Migrator cannot access a near-name schema matched by an unescaped underscore pattern'
    $results.M2.NearNameDenied = $true
    $results.M2.SchemaGrantPattern = $schemaGrantName
    $tableCount = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$schema' AND table_type='BASE TABLE'")).Output.Trim()
    Assert-Check ($tableCount -eq [string]($applicationTables.Count + 2)) ("$($applicationTables.Count + 1) application tables plus flyway_schema_history exist")
    $historyIndex = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='$schema' AND TABLE_NAME='flyway_schema_history' AND COLUMN_NAME='success' AND NON_UNIQUE=1")).Output.Trim()
    Assert-Check ($historyIndex -eq '1') 'Flyway creates its history success index with the restricted five-privilege migrator'
    Assert-Check ((Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT COUNT(*) FROM mysql.user WHERE user='pharmassist_migrator' AND (Super_priv='Y' OR Grant_priv='Y' OR Create_user_priv='Y' OR Create_priv='Y' OR Drop_priv='Y')")).Output.Trim() -eq '0') 'Migrator has no global, GRANT OPTION or administrator privileges and no DROP'

    # ---- Admin: runtime grants on the application tables only; history is read-only. Then lock the migrator.
    $grants = (@($applicationTables | ForEach-Object { "GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.$_ TO 'pharmassist_app'@'%';" }) +
        "GRANT SELECT ON $schema.active_ingredient_retirement TO 'pharmassist_app'@'%';") -join "`n"
    $grants += "`nGRANT SELECT ON $schema.flyway_schema_history TO 'pharmassist_app'@'%';`nALTER USER 'pharmassist_migrator'@'%' ACCOUNT LOCK;"
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql $grants | Out-Null
    $locked = Invoke-Sql -User 'pharmassist_migrator' -Password $migratorPassword -Sql 'SELECT 1' -AllowFailure
    Assert-Check ($locked.Code -ne 0 -and $locked.Output -match 'ERROR 3118') 'Locked migrator account cannot log in'
    $lockedRun = Invoke-Migrator 'migrator-locked' $migratorPassword
    Assert-Check ($lockedRun.Code -ne 0 -and $lockedRun.Logs -match 'MIGRATION_FAILED') 'Migration job cannot run while the migrator account is locked'
    Assert-DeploymentReady

    foreach ($wrongUser in @('root', 'pharmassist_migrator')) {
        $wrongPassword = if ($wrongUser -eq 'root') { $rootPassword } else { $migratorPassword }
        $name = Start-Runtime ("runtime-forbidden-" + $wrongUser.Replace('_','-')) $wrongUser $wrongPassword -Publish
        $null = Assert-RuntimeRejected $name 'CLOUD_RUNTIME_ACCOUNT' "Normal cloud runtime rejects $wrongUser credentials before connecting" -BeforeConnection
    }
    foreach ($setting in @('missing','true')) {
        $override = if ($setting -eq 'missing') { $null } else { 'true' }
        $name = Start-Runtime "runtime-flyway-$setting" 'pharmassist_app' $appPassword -Publish -ExtraEnvironment @{ SPRING_FLYWAY_ENABLED = $override }
        $null = Assert-RuntimeRejected $name 'CLOUD_RUNTIME_FLYWAY' "Normal cloud runtime rejects $setting Flyway-disable configuration before connecting" -BeforeConnection
    }
    foreach ($setting in @('missing', 'invalid')) {
        $override = if ($setting -eq 'missing') { $null } else { 'not-base64-rate-limit-key' }
        $rule = if ($setting -eq 'missing') { 'REQUIRED_VARIABLE' } else { 'RATE_LIMIT_KEY' }
        $name = Start-Runtime "runtime-rate-limit-key-$setting" 'pharmassist_app' $appPassword -Publish -ExtraEnvironment @{ PHARMASSIST_RATE_LIMIT_HMAC_KEY = $override }
        $null = Assert-RuntimeRejected $name $rule "Normal cloud runtime rejects a $setting rate-limit HMAC key before connecting" -BeforeConnection
    }


    foreach ($key in @(
        'PHARMASSIST_TCKN_ENCRYPTION_KEY',
        'PHARMASSIST_TCKN_LOOKUP_HMAC_KEY'
    )) {
        $suffix = if ($key -like '*ENCRYPTION*') {
            'encryption'
        } else {
            'lookup'
        }

        foreach ($setting in @('missing', 'invalid', 'reused')) {
            $override = switch ($setting) {
                'missing' { $null }
                'invalid' { 'invalid-synthetic-tckn-key!' }
                'reused'  { $rateLimitKey }
            }

            $rule = if ($setting -eq 'missing') {
                'REQUIRED_VARIABLE'
            } else {
                'TCKN_KEY'
            }

            $extra = @{}
            $extra[$key] = $override

            $name = Start-Runtime "runtime-tckn-$suffix-$setting" `
                'pharmassist_app' $appPassword -Publish `
                -ExtraEnvironment $extra

            $null = Assert-RuntimeRejected $name $rule `
                "Runtime rejects $setting TCKN $suffix key before connecting" `
                -BeforeConnection
        }
    }

    $name = Start-Runtime 'runtime-tckn-identical-keys' `
        'pharmassist_app' $appPassword -Publish `
        -ExtraEnvironment @{
            PHARMASSIST_TCKN_LOOKUP_HMAC_KEY = $tcknEncryptionKey
        }

    $null = Assert-RuntimeRejected $name 'TCKN_KEY' `
        'Runtime rejects identical TCKN keys before connecting' `
        -BeforeConnection

    # ---- Runtime with the app account and Flyway disabled.
    $runtime = Start-Runtime 'runtime' 'pharmassist_app' $appPassword -Publish
    $base = Wait-Healthy $runtime
    Assert-Check ($null -ne $base) 'Runtime (pharmassist_app, SPRING_FLYWAY_ENABLED=false) passes Hibernate validation and reports health UP'
    Assert-Check ((Invoke-RestMethod "$base/api/ping" -TimeoutSec 3).status -eq 'ok') 'Runtime /api/ping returns ok'
    $runtimeLogs = (Invoke-Docker -Arguments @('logs', $runtime)).Output
    Assert-Check ($runtimeLogs -notmatch 'Migrating schema|Successfully applied|Creating Schema History' -and
        $runtimeLogs -match ("Successfully validated " + ($expectedHistory -split "`n").Count + " migrations")) 'Runtime only validates Flyway history read-only; it never migrates'
    $tls = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (
        "SELECT DISTINCT s.VARIABLE_VALUE FROM performance_schema.status_by_thread s JOIN performance_schema.threads t ON t.THREAD_ID=s.THREAD_ID WHERE t.PROCESSLIST_USER='pharmassist_app' AND s.VARIABLE_NAME='Ssl_version'")).Output.Trim()
    Assert-Check ($tls -match '^TLSv1\.[23]$') "Runtime sessions use verified TLS ($tls)"
    $results.RuntimeTls = $tls

    $dml = Invoke-Sql -User 'pharmassist_app' -Password $appPassword -Database $schema -Sql (
        "INSERT INTO connection_check (note) VALUES ('privsep-dml'); UPDATE connection_check SET note='privsep-dml-2' WHERE note='privsep-dml'; SELECT COUNT(*) FROM connection_check WHERE note='privsep-dml-2'; DELETE FROM connection_check WHERE note='privsep-dml-2'; SELECT COUNT(*) FROM connection_check WHERE note LIKE 'privsep%';")
    Assert-Check (($dml.Output.Trim() -replace "`r", '') -eq "1`n0") 'Runtime account can SELECT/INSERT/UPDATE/DELETE application data'
    # SCRUM-133 V9: ActiveIngredientCatalog.contains() locks the parent row and reads the SELECT-only retirement table.
    $retirementLookup = Invoke-Sql -User 'pharmassist_app' -Password $appPassword -Database $schema -Sql (
        "START TRANSACTION; SELECT COUNT(*) FROM active_ingredient WHERE ingredient_id=0 FOR UPDATE; SELECT COUNT(*) FROM active_ingredient_retirement WHERE ingredient_id=0 FOR SHARE; SELECT COUNT(*) FROM active_ingredient ai LEFT JOIN active_ingredient_retirement r ON r.ingredient_id=ai.ingredient_id WHERE r.ingredient_id IS NULL AND ai.ingredient_id=0; ROLLBACK;") -AllowFailure
    Assert-Check ($retirementLookup.Code -eq 0 -and ($retirementLookup.Output.Trim() -replace "`r", '') -eq "0`n0`n0") 'Runtime account runs the V9 retirement locking reads with SELECT-only retirement access'
    Assert-Denied 'pharmassist_app' $appPassword 'INSERT INTO active_ingredient_retirement (ingredient_id, dataset_version_id) VALUES (1, 1)' '1142' 'Runtime account cannot record an ingredient retirement'
    Assert-Denied 'pharmassist_app' $appPassword 'CREATE TABLE privsep_probe (id INT PRIMARY KEY)' '1142' 'Runtime account cannot CREATE TABLE'
    Assert-Denied 'pharmassist_app' $appPassword 'ALTER TABLE connection_check ADD COLUMN privsep_probe INT' '1142' 'Runtime account cannot ALTER TABLE'
    Assert-Denied 'pharmassist_app' $appPassword 'CREATE INDEX privsep_probe ON connection_check (note)' '1142' 'Runtime account cannot CREATE INDEX'
    Assert-Denied 'pharmassist_app' $appPassword 'DROP TABLE connection_check' '1142' 'Runtime account cannot DROP TABLE'
    Assert-Denied 'pharmassist_app' $appPassword 'TRUNCATE TABLE connection_check' '1142' 'Runtime account cannot TRUNCATE'
    Assert-Denied 'pharmassist_app' $appPassword "UPDATE flyway_schema_history SET checksum = 0 WHERE version = '1'" '1142' 'Runtime account cannot UPDATE Flyway history'
    Assert-Denied 'pharmassist_app' $appPassword "DELETE FROM flyway_schema_history WHERE version = '2'" '1142' 'Runtime account cannot DELETE Flyway history'
    Assert-Denied 'pharmassist_app' $appPassword "INSERT INTO flyway_schema_history (installed_rank, description, type, script, installed_by, execution_time, success) VALUES (99, 'x', 'SQL', 'x', 'x', 0, 1)" '1142' 'Runtime account cannot INSERT Flyway history'
    Assert-Denied 'pharmassist_app' $appPassword 'CREATE DATABASE privsep_other' '1044' 'Runtime account cannot create another database'
    Assert-Denied 'pharmassist_app' $appPassword 'SELECT user FROM mysql.user' '1142' 'Runtime account cannot read the mysql system schema'
    Assert-Denied 'pharmassist_app' $appPassword "CREATE USER 'privsep_probe'@'%' IDENTIFIED BY 'x'" '1227' 'Runtime account cannot manage users'
    Assert-Denied 'pharmassist_app' $appPassword "GRANT SELECT ON $schema.unit TO 'pharmassist_migrator'@'%'" '1044|1142|1410' 'Runtime account cannot GRANT'
    Assert-Denied 'pharmassist_app' $appPassword 'SET GLOBAL max_connections = 10' '1227' 'Runtime account cannot change global server settings'
    $databases = (Invoke-Sql -User 'pharmassist_app' -Password $appPassword -Sql 'SHOW DATABASES').Output.Trim() -replace "`r", ''
    Assert-Check (-not (($databases -split "`n") | Where-Object { $_ -notin @($schema, 'information_schema', 'performance_schema') })) 'Runtime account sees no other database'
    $plain = Invoke-Sql -User 'pharmassist_app' -Password $appPassword -Sql 'SELECT 1' -SslMode 'DISABLED' -AllowFailure
    Assert-Check ($plain.Code -ne 0 -and $plain.Output -match 'ERROR (3159|1045)\b') 'Runtime account cannot connect without TLS (server transport/authentication rejection)'
    $results.Grants = [ordered]@{
        Migrator = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql "SHOW GRANTS FOR 'pharmassist_migrator'@'%'").Output.Trim() -replace "`r", ''
        Runtime = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql "SHOW GRANTS FOR 'pharmassist_app'@'%'").Output.Trim() -replace "`r", ''
    }

    $wrong = Start-Runtime 'runtime-wrong-hostname' 'pharmassist_app' $appPassword ($script:stagingUrl.Replace('mysql-tls:', 'mysql-wrong:')) -Publish
    $wrongResult = Assert-RuntimeRejected $wrong 'DATABASE_UNAVAILABLE' 'Untrusted hostname fails DATABASE_UNAVAILABLE before HTTP, separately from schema readiness'
    Assert-Check ($wrongResult.Logs -match 'DATABASE_UNAVAILABLE[^\r\n]*(SSLHandshakeException|CertificateException)' -and
        $wrongResult.Logs -notmatch '\[SCHEMA_NOT_READY\]') 'Runtime rejects a certificate hostname mismatch during the TLS handshake'
    $results.L1.Scenarios += 'unavailable verified connection: DATABASE_UNAVAILABLE'

    # ---- Restart: no migration, unchanged history.
    Invoke-Docker -Arguments @('restart', $runtime) | Out-Null
    Assert-Check ($null -ne (Wait-Healthy $runtime)) 'Runtime restarts healthy'
    Assert-Check ((Get-History) -eq $expectedHistory -and (Invoke-Docker -Arguments @('logs', $runtime)).Output -notmatch 'Migrating schema') 'Restart re-runs no migration; Flyway history unchanged'

    # ---- Local admin fault injection only; neither production role gains history-write privileges.
    $restoreV2Sql = @'
SELECT CONCAT('INSERT INTO flyway_schema_history (installed_rank,version,description,type,script,checksum,installed_by,installed_on,execution_time,success) VALUES (',
 installed_rank,',',QUOTE(version),',',QUOTE(description),',',QUOTE(type),',',QUOTE(script),',',checksum,',',QUOTE(installed_by),',',QUOTE(CAST(installed_on AS CHAR)),',',execution_time,',',success,');')
FROM flyway_schema_history WHERE version='2';
'@
    $restoreV2 = (Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql $restoreV2Sql).Output.Trim()
    $faults = @(
        @{ Name='missing'; Change="INSERT INTO flyway_schema_history (installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) VALUES (999,'1.5','Synthetic missing','SQL','V1_5__synthetic_missing.sql',1,'local-fixture',0,1)"; Restore="DELETE FROM flyway_schema_history WHERE installed_rank=999" },
        @{ Name='pending'; Change="DELETE FROM flyway_schema_history WHERE version='2'"; Restore=$restoreV2 },
        @{ Name='future'; Change="INSERT INTO flyway_schema_history (installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) VALUES (999,'999','Synthetic future','SQL','V999__synthetic.sql',1,'local-fixture',0,1)"; Restore="DELETE FROM flyway_schema_history WHERE installed_rank=999" },
        @{ Name='failed'; Change="UPDATE flyway_schema_history SET success=0 WHERE version='2'"; Restore="UPDATE flyway_schema_history SET success=1 WHERE version='2'" },
        @{ Name='checksum'; Change="UPDATE flyway_schema_history SET checksum=checksum+1 WHERE version='2'"; Restore="UPDATE flyway_schema_history SET checksum=270210483 WHERE version='2'" }
    )
    foreach ($fault in $faults) {
        try {
            Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql $fault.Change | Out-Null
            $name = Start-Runtime ("runtime-history-" + $fault.Name) 'pharmassist_app' $appPassword -Publish
            $null = Assert-RuntimeRejected $name 'SCHEMA_NOT_READY' ("Runtime rejects " + $fault.Name + " migration history before HTTP")
            $results.L1.Scenarios += ($fault.Name + ' history: SCHEMA_NOT_READY')
        } finally {
            Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql $fault.Restore | Out-Null
        }
        Assert-Check ((Get-History) -eq $expectedHistory) ("History restored after the " + $fault.Name + ' probe')
    }
    # ---- Incremental upgrade for the historical baseline (V1/V2 applied; V2.1, V3, V4, V5, V6 and V7 not yet applied).
    # Local admin fault injection only: reproduce that state, prove the runtime refuses it, then apply V2.1-V7
    # with the same restricted migrator, unlocked only for the job, and restore the runtime grants.
    $rollback = (@($upgradeTables | ForEach-Object { "REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.$_ FROM 'pharmassist_app'@'%';" }) +
        "REVOKE SELECT ON $schema.active_ingredient_retirement FROM 'pharmassist_app'@'%';" +
        "DROP TABLE active_ingredient_retirement;" +
        "DROP TABLE excipient_source;" +
        "DROP TABLE excipient;" +
        "DROP TABLE patient_profile_entry;" +
        "DROP TABLE patient_profile_list_state, patient_health_profile;" +
        "DROP TABLE patient_tckn, tckn_rate_limit, auth_session_activity, spring_session_attributes, auth_rate_limit, spring_session, user_account;" +
        "DROP TABLE validation_record, medication_section_coverage, sample_medication_import;" +
        "DROP INDEX uq_medication_product_dataset_version ON medication_product;" +
        "DELETE FROM flyway_schema_history WHERE version IN ('2.1','3','4','5','6','7','8','9');") -join "`n"
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Database $schema -Sql $rollback | Out-Null
    Assert-Check ((Get-History) -eq "1`t1238033334`t1`n2`t270210483`t1") 'Upgrade fixture reproduces a V1/V2-only staging database'
    $beforeUpgrade = Start-Runtime 'runtime-before-upgrade' 'pharmassist_app' $appPassword -Publish
    $null = Assert-RuntimeRejected $beforeUpgrade 'SCHEMA_NOT_READY' 'Runtime refuses to serve a V1/V2 database before V2.1, V3, V4, V5, V6 and V7 are applied'
    $results.L1.Scenarios += 'pending V2.1-V7 upgrade: SCHEMA_NOT_READY'
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql "ALTER USER 'pharmassist_migrator'@'%' ACCOUNT UNLOCK;" | Out-Null
    $upgrade = Invoke-Migrator 'migrator-upgrade' $migratorPassword
    Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql ((@($upgradeTables | ForEach-Object {
        "GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.$_ TO 'pharmassist_app'@'%';" }) +
        "GRANT SELECT ON $schema.active_ingredient_retirement TO 'pharmassist_app'@'%';" +
        "ALTER USER 'pharmassist_migrator'@'%' ACCOUNT LOCK;") -join "`n") | Out-Null
    Assert-Check ($upgrade.Code -eq 0 -and $upgrade.Logs -match 'MIGRATION_COMPLETE' -and $upgrade.Logs -match 'to version "2\.1' -and
        $upgrade.Logs -match 'to version "3 ' -and $upgrade.Logs -match 'to version "4 ' -and $upgrade.Logs -match 'to version "5 ' -and
        $upgrade.Logs -match 'to version "6 ' -and
        $upgrade.Logs -match 'to version "7 ' -and $upgrade.Logs -match 'to version "8 ' -and $upgrade.Logs -match 'to version "9 ' -and $upgrade.Logs -notmatch 'to version "(1|2) ' -and (Get-History) -eq $expectedHistory) 'Restricted migrator applies only V2.1, V3, V4, V5, V6, V7, V8 and V9 to a V1/V2 database; V1/V2 history is unchanged'
    $afterUpgrade = Start-Runtime 'runtime-after-upgrade' 'pharmassist_app' $appPassword -Publish
    Assert-Check ($null -ne (Wait-Healthy $afterUpgrade)) 'Runtime reports health UP after V2.1-V7, the runtime grants and migrator re-lock'


    # ---- SCRUM-130 direct V5-through-V6-to-V7 upgrade.
    # Runs exclusively inside the disposable local fixture.
    # Never execute these downgrade probes against shared data.

    $v5Email = 'v5-upgrade@example.invalid'
    $v5InactiveEmail = 'v5-inactive@example.invalid'
    $v5Password = 'Synthetic-' + [guid]::NewGuid().ToString('N')

    $script:secretValues += @($v5Password)

    $v5Base = Wait-Healthy $afterUpgrade

    if (-not $v5Base) {
        throw 'Upgrade fixture runtime is unavailable.'
    }

    $nativeHeaders = @{
        'X-Auth-Transport' = 'native'
    }

    $registrationBody = @{
        fullName = 'Synthetic Upgrade Patient'
        email = $v5Email
        password = $v5Password
    } | ConvertTo-Json -Compress

    $loginBody = @{
        email = $v5Email
        password = $v5Password
    } | ConvertTo-Json -Compress

    try {
        $registrationResponse = Invoke-WebRequest `
            "$v5Base/api/v1/auth/register" `
            -Method POST `
            -Headers $nativeHeaders `
            -ContentType 'application/json' `
            -Body $registrationBody `
            -UseBasicParsing `
            -TimeoutSec 30

        $loginResponse = Invoke-WebRequest `
            "$v5Base/api/v1/auth/login" `
            -Method POST `
            -Headers $nativeHeaders `
            -ContentType 'application/json' `
            -Body $loginBody `
            -UseBasicParsing `
            -TimeoutSec 30
    }
    catch {
        throw 'Synthetic account or session creation failed.'
    }

    $v5Token = [string]$loginResponse.Headers['X-Auth-Token']

    if ([string]::IsNullOrWhiteSpace($v5Token)) {
        throw 'Synthetic session credential was not issued.'
    }

    $script:secretValues += @($v5Token)

    $loginState = $loginResponse.Content | ConvertFrom-Json

    Assert-Check (
        $registrationResponse.StatusCode -eq 201 -and
        $loginResponse.StatusCode -eq 200 -and
        $loginState.role -eq 'PATIENT' -and
        $loginState.tcknRegistered -eq $false
    ) 'V5 upgrade fixture has a real authenticated patient session'

    # Stop runtime processes before changing the disposable schema.

    foreach ($runningRuntime in @($runtime, $afterUpgrade)) {
        $running = (Invoke-Docker -Arguments @(
            'inspect', '--format', '{{.State.Running}}',
            $runningRuntime
        )).Output.Trim()

        if ($running -eq 'true') {
            Invoke-Docker -Arguments @(
                'stop', $runningRuntime
            ) | Out-Null
        }
    }

    $emptyTcknSql = @"
SELECT
 (SELECT COUNT(*) FROM patient_tckn),
 (SELECT COUNT(*) FROM tckn_rate_limit);
"@

    $emptyTckn = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $emptyTcknSql
    ).Output.Trim()

    Assert-Check (
        $emptyTckn -eq "0`t0"
    ) 'Disposable fixture contains no existing TCKN registrations or attempts'

    # Reproduce the V5-only schema using the local admin.
    # Existing authentication records are deliberately retained.

    $rollbackV6 = @"
REVOKE SELECT ON $schema.active_ingredient_retirement FROM 'pharmassist_app'@'%';
DROP TABLE active_ingredient_retirement;
REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.excipient_source FROM 'pharmassist_app'@'%';
REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.excipient FROM 'pharmassist_app'@'%';
DROP TABLE excipient_source;
DROP TABLE excipient;
REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.patient_profile_entry FROM 'pharmassist_app'@'%';
REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.patient_profile_list_state FROM 'pharmassist_app'@'%';
REVOKE SELECT, INSERT, UPDATE, DELETE ON $schema.patient_health_profile FROM 'pharmassist_app'@'%';
DROP TABLE patient_profile_entry;
DROP TABLE patient_profile_list_state, patient_health_profile;
REVOKE SELECT, INSERT, UPDATE, DELETE
 ON $schema.patient_tckn FROM 'pharmassist_app'@'%';

REVOKE SELECT, INSERT, UPDATE, DELETE
 ON $schema.tckn_rate_limit FROM 'pharmassist_app'@'%';

DROP TABLE patient_tckn, tckn_rate_limit;

DELETE FROM flyway_schema_history WHERE version IN ('6','7','8','9');
"@

    Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $rollbackV6 | Out-Null

    $v5ExpectedHistory = (
        $expectedHistory -split "`n" |
        Where-Object { $_ -notmatch '^[6789]\s' }
    ) -join "`n"

    $v5InventorySql = @"
SELECT COUNT(*)
FROM information_schema.tables
WHERE table_schema=DATABASE()
 AND table_type='BASE TABLE'
 AND table_name <> 'flyway_schema_history';
"@

    $v5TableCount = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $v5InventorySql
    ).Output.Trim()

    Assert-Check (
        (Get-History) -eq $v5ExpectedHistory -and
        $v5TableCount -eq '19'
    ) 'Direct upgrade fixture contains exactly the V5 schema and its six history entries'

    # Create a synthetic inactive account using an existing encoded
    # password hash. No plaintext password enters SQL.

    $inactiveSql = @"
INSERT INTO user_account (
 email, full_name, password_hash, role,
 account_status, deactivated_at
)
SELECT
 '$v5InactiveEmail',
 'Synthetic Inactive Patient',
 password_hash,
 'PATIENT',
 'INACTIVE',
 UTC_TIMESTAMP(6)
FROM user_account
WHERE email='$v5Email';
"@

    Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $inactiveSql | Out-Null

    $fixtureCountsSql = @"
SELECT
 (SELECT COUNT(*) FROM user_account
  WHERE email IN ('$v5Email','$v5InactiveEmail')),
 (SELECT COUNT(*) FROM spring_session) > 0,
 (SELECT COUNT(*) FROM spring_session_attributes) > 0,
 (SELECT COUNT(*) FROM auth_session_activity) > 0,
 (SELECT COUNT(*) FROM auth_rate_limit) > 0;
"@

    $fixtureCounts = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $fixtureCountsSql
    ).Output.Trim()

    Assert-Check (
        $fixtureCounts -eq "2`t1`t1`t1`t1"
    ) 'V5 fixture includes active and inactive accounts, session attributes, activity and rate limits'

    # Hash the existing rows for comparison in memory.
    # Never print or persist account hashes or session credentials.

    $v5SnapshotSql = @"
SELECT SHA2(CONCAT_WS('|',
 account_id, email, full_name, password_hash,
 role, account_status,
 COALESCE(CAST(deactivated_at AS CHAR),'NULL'),
 created_at, updated_at
),256)
FROM user_account ORDER BY account_id;

SELECT SHA2(CONCAT_WS('|',
 primary_id, session_id, creation_time, last_access_time,
 max_inactive_interval, expiry_time,
 COALESCE(principal_name,'NULL')
),256)
FROM spring_session ORDER BY primary_id;

SELECT SHA2(CONCAT_WS('|',
 session_primary_id, attribute_name, HEX(attribute_bytes)
),256)
FROM spring_session_attributes
ORDER BY session_primary_id, attribute_name;

SELECT SHA2(CONCAT_WS('|',
 session_primary_id, account_id, last_activity_at, created_at
),256)
FROM auth_session_activity ORDER BY session_primary_id;

SELECT SHA2(CONCAT_WS('|',
 limit_scope, HEX(subject_hash), window_started_at,
 attempt_count,
 COALESCE(CAST(blocked_until AS CHAR),'NULL'),
 updated_at
),256)
FROM auth_rate_limit ORDER BY limit_scope, subject_hash;

SELECT SHA2(CONCAT_WS('|',
 installed_rank, version, description, type, script,
 checksum, installed_by, installed_on, execution_time, success
),256)
FROM flyway_schema_history
WHERE version NOT IN ('6','7','8','9') ORDER BY installed_rank;
"@

    $v5Before = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $v5SnapshotSql
    ).Output.Trim() -replace "`r", ''

    # Current runtime must refuse a V5-only database.

    $beforeV6 = Start-Runtime `
        'runtime-before-v6' `
        'pharmassist_app' `
        $appPassword `
        -Publish

    $null = Assert-RuntimeRejected `
        $beforeV6 `
        'SCHEMA_NOT_READY' `
        'V7 runtime refuses a V5-only database before HTTP starts'

    $results.L1.Scenarios += 'pending V6/V7 upgrade: SCHEMA_NOT_READY'

    # Apply only V6 and V7 using the restricted migrator.

    Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Sql "ALTER USER 'pharmassist_migrator'@'%' ACCOUNT UNLOCK;" |
        Out-Null

    try {
        $v6Upgrade = Invoke-Migrator `
            'migrator-v5-to-v7' `
            $migratorPassword
    }
    finally {
        Invoke-Sql `
            -User 'root' `
            -Password $rootPassword `
            -Socket `
            -Sql "ALTER USER 'pharmassist_migrator'@'%' ACCOUNT LOCK;" |
            Out-Null
    }

    Assert-Check (
        $v6Upgrade.Code -eq 0 -and
        $v6Upgrade.Logs -match 'MIGRATION_COMPLETE' -and
        $v6Upgrade.Logs -match 'to version "6 ' -and
        $v6Upgrade.Logs -match 'to version "7 ' -and
        $v6Upgrade.Logs -match 'to version "8 ' -and
        $v6Upgrade.Logs -match 'to version "9 ' -and
        $v6Upgrade.Logs -notmatch 'to version "(1|2|2\.1|3|4|5) ' -and
        (Get-History) -eq $expectedHistory
    ) 'Restricted migrator applies only V6, V7, V8 and V9 to the populated V5 fixture'

    $v6After = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $v5SnapshotSql
    ).Output.Trim() -replace "`r", ''

    Assert-Check (
        $v5Before -ceq $v6After
    ) 'V5 accounts, password hashes, sessions, attributes, activity, rate limits and prior migration rows are unchanged'

    $newTablesEmpty = (Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Database $schema `
        -Sql $emptyTcknSql
    ).Output.Trim()

    Assert-Check (
        $newTablesEmpty -eq "0`t0"
    ) 'V6 creates empty TCKN tables without inventing registrations'

    $v6Grants = @"
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.patient_health_profile TO 'pharmassist_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.patient_profile_list_state TO 'pharmassist_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.patient_profile_entry TO 'pharmassist_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.excipient TO 'pharmassist_app'@'%';
GRANT SELECT ON $schema.active_ingredient_retirement TO 'pharmassist_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.excipient_source TO 'pharmassist_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
 ON $schema.patient_tckn TO 'pharmassist_app'@'%';

GRANT SELECT, INSERT, UPDATE, DELETE
 ON $schema.tckn_rate_limit TO 'pharmassist_app'@'%';
"@

    Invoke-Sql `
        -User 'root' `
        -Password $rootPassword `
        -Socket `
        -Sql $v6Grants | Out-Null

    $v6Locked = Invoke-Sql `
        -User 'pharmassist_migrator' `
        -Password $migratorPassword `
        -Sql 'SELECT 1' `
        -AllowFailure

    Assert-Check (
        $v6Locked.Code -ne 0 -and
        $v6Locked.Output -match 'ERROR 3118'
    ) 'Migrator is locked again after direct V5-through-V6-to-V7 migration'

    $afterV6 = Start-Runtime `
        'runtime-after-v6' `
        'pharmassist_app' `
        $appPassword `
        -Publish

    $afterV6Base = Wait-Healthy $afterV6

    Assert-Check (
        $null -ne $afterV6Base
    ) 'Runtime starts healthy after direct V5-through-V6-to-V7 migration'

    # Verify that the existing authenticated session still works.

    try {
        $preservedAccount = Invoke-RestMethod `
            "$afterV6Base/api/v1/auth/me" `
            -Headers @{ 'X-Auth-Token' = $v5Token } `
            -TimeoutSec 10
    }
    catch {
        throw 'The preserved synthetic session is not usable.'
    }

    Assert-Check (
        $preservedAccount.email -eq $v5Email -and
        $preservedAccount.role -eq 'PATIENT' -and
        $preservedAccount.tcknRegistered -eq $false
    ) 'Existing authenticated session survives V5-through-V6-to-V7 migration with unregistered TCKN status'

    $results.Scrum130V5Upgrade = [ordered]@{
        Status = 'PASSED'
        PreviousMigration = '5'
        AppliedMigrations = @('6', '7', '8')
        V8Checksum = 1975835585
        V9Checksum = 215617505
        V7Checksum = -553852777
        V6Checksum = -605039843
        PreviousRowsUnchanged = $true
        ExistingSessionUsable = $true
        NewTcknTablesEmpty = $true
        CloudAccessed = $false
    }

    Write-Host 'V5_TO_V6_TO_V7_UPGRADE_VERIFIED'

    $results.L1.NoHttpDuringFailures = $true
    $results.L1.NegativeScenarios = $results.L1.Scenarios.Count
    $results.L1.Status = 'RESOLVED'
    Assert-DeploymentReady
    $results.M2.Status = 'RESOLVED'

    # ---- Optional: the full Maven suite, gated by M1, against a separate disposable test schema.
    if ($RunMaven) {
        $results.M1.Status = 'UNRESOLVED'
        New-Item -ItemType Directory -Path $fixtureDirectory | Out-Null
        $testGrantName = $testSchema.Replace('_', '\_').Replace('%', '\%')
        $testGrant = '`' + $testGrantName + '`'
        $nearTestSchema = $testSchema.Replace('_', 'x')
        Invoke-Sql -User 'root' -Password $rootPassword -Socket -Sql (@"
CREATE DATABASE $testSchema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE $nearTestSchema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE TABLE $nearTestSchema.scope_probe (id INT PRIMARY KEY);
CREATE USER 'pharmassist_test'@'%' IDENTIFIED BY $(ConvertTo-SqlLiteral $testPassword) REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES, DROP ON $testGrant.* TO 'pharmassist_test'@'%';
"@) -InspectArguments | Out-Null
        $nearTest = Invoke-Sql -User 'pharmassist_test' -Password $testPassword -Database $testSchema -Sql "SELECT COUNT(*) FROM $nearTestSchema.scope_probe" -AllowFailure
        Assert-Check ($nearTest.Code -ne 0 -and $nearTest.Output -match 'ERROR 1142\b') 'Disposable test account cannot access a similarly named schema'
        $results.M1.TestGrantPattern = $testGrantName
        $results.M1.NearNameDenied = $true
        $hostTruststore = Join-Path $fixtureDirectory 'trusted.p12'
        Invoke-Docker -Arguments @('cp', "${prefix}-truststore:/tls/trusted.p12", $hostTruststore) | Out-Null
        $port = ((Invoke-Docker -Arguments @('port', $mysql, '3306/tcp')).Output.Trim() -split "`n")[0] -replace '^127\.0\.0\.1:', ''
        $testUrl = "jdbc:mysql://127.0.0.1:$port/$testSchema" + '?sslMode=VERIFY_IDENTITY'
        $store = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2Collection
        $store.Import($hostTruststore, $truststorePassword, 'DefaultKeySet')
        $sha = [System.Security.Cryptography.SHA256]::Create()
        $hex = { param($b) ([BitConverter]::ToString($sha.ComputeHash($b)) -replace '-', '').ToLowerInvariant() }
        $manifest = Join-Path $fixtureDirectory 'fixture.properties'
        $now = [DateTime]::UtcNow
        @(
            'format=pharmassist-disposable-mysql-v1', 'authority=generated-local-docker-fixture', "nonce=$nonce",
            ('jdbcUrl=' + $testUrl.Replace(':', '\:').Replace('=', '\=')), "serverUuid=$serverUuid",
            ('truststoreSha256=' + (& $hex ([IO.File]::ReadAllBytes($hostTruststore)))),
            ('caSha256=' + (& $hex $store[0].RawData)),
            ('createdAt=' + $now.ToString('yyyy-MM-ddTHH\:mm\:ssZ').Replace(':', '\:')),
            ('expiresAt=' + $now.AddHours(4).ToString('yyyy-MM-ddTHH\:mm\:ssZ').Replace(':', '\:'))
        ) | Set-Content -Encoding ascii -Path $manifest
        Set-AppEnvironment 'pharmassist_test' $testPassword $testUrl
        Set-TestEnvironment 'DB_TRUSTSTORE_URL' ([Uri]$hostTruststore).AbsoluteUri
        # CorsConfigTest asserts the Expo web origin; staging pins CORS from this variable.
        Set-TestEnvironment 'PHARMASSIST_CORS_ALLOWED_ORIGINS' 'http://localhost:8081'
        Set-TestEnvironment 'PHARMASSIST_TEST_DB_URL' $testUrl
        Set-TestEnvironment 'PHARMASSIST_TEST_DB_NONCE' $nonce
        Set-TestEnvironment 'PHARMASSIST_TEST_DB_SERVER_UUID' $serverUuid
        Set-TestEnvironment 'PHARMASSIST_TEST_DB_MANIFEST' $manifest
        Set-TestEnvironment 'PHARMASSIST_TEST_MYSQL_VERSION' '8.4'
        Set-TestEnvironment 'SPRING_FLYWAY_ENABLED' 'true'
        $mavenLog = Join-Path $EvidenceDirectory 'maven-clean-verify.log'
        $mavenStartedUtc = [DateTime]::UtcNow
        Push-Location $repository
        try {
            $previousPreference = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                & cmd /c "cd /d `"$repository`" && .\mvnw.cmd -B clean verify > `"$mavenLog`" 2>&1"
                $mavenExit = $LASTEXITCODE
            } finally { $ErrorActionPreference = $previousPreference }
        }
        finally { Pop-Location }
        $mavenFinishedUtc = [DateTime]::UtcNow
        $logText = Get-Content -Raw $mavenLog
        Assert-NoSecrets $logText 'the Maven log'
        $reportDirectory = Join-Path $repository 'target/surefire-reports'
        $reports = @(Get-ChildItem -LiteralPath $reportDirectory -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
        $fresh = $reports.Count -gt 0 -and @($reports | Where-Object {
            $_.LastWriteTimeUtc -lt $mavenStartedUtc.AddSeconds(-2) -or $_.LastWriteTimeUtc -gt $mavenFinishedUtc.AddSeconds(2)
        }).Count -eq 0
        $totals = [ordered]@{ Tests=0; Failures=0; Errors=0; Skipped=0; PreviousBaseline=831; AddedTests=0 }
        $profileDatabaseTests = 0
        # Extra unit tests cannot compensate for a missing database suite.
        $requiredDbSuites = [ordered]@{
            AuthenticationFlowTest = 42
            TcknSchemaTest = 9
            TcknRateLimitIntegrationTest = 7
            TcknServiceIntegrationTest = 12
            SessionPersistenceTest = 2
            BackendApplicationTests = 1
            DatabaseMigrationTest = 9
            HealthEndpointTest = 2
            MedicationTraceabilityServiceTest = 8
            SchemaCompatibilityTest = 29
            EncryptedProfilePersistenceTest = 11
            ExcipientImportIntegrationTest = 6
        }
        $dbSuites = [ordered]@{}
        $isolationTests = 0
        $lateOverrideTests = 0
        $realDatabaseTests = 0
        if ($fresh) {
            foreach ($report in $reports) {
                $xmlText = Get-Content -LiteralPath $report.FullName -Raw
                Assert-NoSecrets $xmlText 'a test report'
                [xml]$document = $xmlText
                $suite = $document.testsuite
                $simpleName = ([string]$suite.name).Split('.')[-1]
                if ($requiredDbSuites.Contains($simpleName)) {
                    if ($dbSuites.Contains($simpleName)) { throw "Duplicate database test report: $simpleName" }
                    $dbSuites[$simpleName] = [int]$suite.tests
                }
                $totals.Tests += [int]$suite.tests
                $totals.Failures += [int]$suite.failures
                $totals.Errors += [int]$suite.errors
                $totals.Skipped += [int]$suite.skipped
                if ($suite.name -match 'TestDatabaseIsolationTest$') {
                    $isolationTests += [int]$suite.tests
                    $lateOverrideTests += @($suite.testcase | Where-Object { $_.name -like 'dynamicRegistrarsCannotChangeVerifiedSettingsDuringActualRefresh*' }).Count
                }
                if ($suite.name -match 'EncryptedProfilePersistenceTest$') { $profileDatabaseTests += [int]$suite.tests }
                if ($suite.name -match '(DatabaseMigrationTest|SchemaCompatibilityTest|MedicationTraceabilityServiceTest|TcknSchemaTest|EncryptedProfilePersistenceTest)$') { $realDatabaseTests += [int]$suite.tests }
            }
            $totals.AddedTests = $totals.Tests - $totals.PreviousBaseline
            # Copy only reports produced during this run, never a leftover directory on a failed build.
            $destination = Join-Path $EvidenceDirectory 'surefire-reports'
            New-Item -ItemType Directory -Force -Path $destination | Out-Null
            foreach ($report in $reports) { Copy-Item -LiteralPath $report.FullName -Destination $destination -Force }
        }
        $results.MavenExitCode = $mavenExit
        $results.MavenSummary = ([regex]::Matches($logText, 'Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+(?=\r?\n)') | Select-Object -Last 1).Value
        $results.TestSchemaTarget = "127.0.0.1:$port/$testSchema"
        $results.M1.FreshReports = $fresh
        $results.M1.StartedUtc = $mavenStartedUtc.ToString('o')
        $results.M1.FinishedUtc = $mavenFinishedUtc.ToString('o')
        $results.M1.Totals = $totals
        $results.M1.IsolationTests = $isolationTests
        $results.M1.PreviousIsolationBaseline = 57
        $results.M1.NewIsolationTests = $isolationTests - 57
        $results.M1.DynamicRegistrarRegressionTests = $lateOverrideTests
        $results.M1.RealMySql84SchemaTests = $realDatabaseTests
        $results.M1.EncryptedProfilePersistenceTests = $profileDatabaseTests
        $results.M1.DatabaseSuites = $dbSuites
        foreach ($name in $requiredDbSuites.Keys) {
            Assert-Check ($dbSuites.Contains($name) -and $dbSuites[$name] -ge $requiredDbSuites[$name]) "Fresh MySQL coverage for $name"
        }
        Assert-Check ($mavenExit -eq 0 -and $fresh -and $logText -match 'BUILD SUCCESS' -and $totals.Tests -ge $totals.PreviousBaseline -and
            $profileDatabaseTests -gt 0 -and
            $totals.Failures -eq 0 -and $totals.Errors -eq 0 -and $totals.Skipped -eq 0 -and $lateOverrideTests -gt 0) "Maven clean verify and fresh XML reports passed against the gated disposable 8.4 schema ($($results.MavenSummary))"
        $results.M1.Status = 'RESOLVED'

        # ---- Optional reviewed-sample acceptance on the disposable test schema, which Maven has migrated.
        if ($DataRepository) {
            $importer = Join-Path $DataRepository 'source/sample_import/import_samples.py'
            if (-not $Scrum119Samples) { $Scrum119Samples = Join-Path $DataRepository 'samples/scrum-119' }
            $sampleFiles = @(Get-ChildItem -LiteralPath $Scrum119Samples -Filter 'S*.json' -ErrorAction SilentlyContinue |
                Sort-Object Name | ForEach-Object { $_.FullName })
            Assert-Check ((Test-Path -LiteralPath $importer) -and $sampleFiles.Count -eq 20) 'SCRUM-119 acceptance inputs: sample importer and 20 sample files found'
            # The importer connects to 127.0.0.1 with DB_PORT/DB_NAME and the DB_USERNAME/DB_PASSWORD
            # of the disposable test account set above. The server requires TLS for that account.
            Set-TestEnvironment 'DB_PORT' $port
            Set-TestEnvironment 'DB_NAME' $testSchema
            Set-TestEnvironment 'PYTHONIOENCODING' 'utf-8'
            $previousPreference = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                $importOutput = @(& python $importer @sampleFiles 2>&1 | ForEach-Object { $_.ToString() })
                $importExit = $LASTEXITCODE
                $backfillOutput = @(& python $importer --backfill-coverage @sampleFiles 2>&1 | ForEach-Object { $_.ToString() })
                $backfillExit = $LASTEXITCODE
            } finally { $ErrorActionPreference = $previousPreference }
            $importText = ($importOutput + $backfillOutput) -join "`n"
            Assert-NoSecrets $importText 'the SCRUM-119 import output'
            $importText | Set-Content -Encoding utf8 -LiteralPath (Join-Path $EvidenceDirectory 'scrum119-import.log')
            Assert-Check ($importExit -eq 0 -and @($importOutput | Where-Object { $_ -match ': imported \(medication_id=\d+\)$' }).Count -eq 20) 'Sample importer writes the 20 SCRUM-119 products as DRAFT into the isolated test schema'
            Assert-Check ($backfillExit -eq 0 -and @($backfillOutput | Where-Object { $_ -match ': coverage checked \(3 sections' }).Count -eq 20) 'Coverage backfill accepts all 20 SCRUM-119 samples'
            $coverageRows = (Invoke-Sql -User 'pharmassist_test' -Password $testPassword -Database $testSchema -Sql 'SELECT COUNT(*) FROM medication_section_coverage').Output.Trim()
            Assert-Check ($coverageRows -eq '60') 'Coverage backfill stores 60 section coverage rows'
            $reviewSql = (Get-Content -Raw -LiteralPath (Join-Path $repository 'scripts/scrum-119-reviews.sql')) + "`nCOMMIT;"
            $reviewed = (Invoke-Sql -User 'pharmassist_test' -Password $testPassword -Database $testSchema -Sql $reviewSql).Output.Trim()
            Assert-Check ($reviewed -eq '20') 'Documented SCRUM-119 field reviews are recorded for 20 DRAFT products'
            $acceptanceLog = Join-Path $EvidenceDirectory 'maven-scrum119-acceptance.log'
            Push-Location $repository
            try {
                $previousPreference = $ErrorActionPreference
                $ErrorActionPreference = 'Continue'
                try {
                    & cmd /c "cd /d `"$repository`" && .\mvnw.cmd -B -Dtest=Scrum119TraceabilityAcceptance test > `"$acceptanceLog`" 2>&1"
                    $acceptanceExit = $LASTEXITCODE
                } finally { $ErrorActionPreference = $previousPreference }
            }
            finally { Pop-Location }
            $acceptanceText = Get-Content -Raw $acceptanceLog
            Assert-NoSecrets $acceptanceText 'the SCRUM-119 acceptance Maven log'
            Assert-Check ($acceptanceExit -eq 0 -and $acceptanceText -match 'BUILD SUCCESS' -and
                $acceptanceText -match 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0') 'Scrum119TraceabilityAcceptance passes for all 20 samples on the isolated schema'
            $results.Scrum119Acceptance = [ordered]@{ Status = 'PASSED'; Products = 20; CoverageRows = 60; ReviewedProducts = 20 }

            # SCRUM-112 search acceptance on the same reviewed samples. The unit codes come from the
            # importer's own registry so that canonicalization is not duplicated in the backend.
            $unitCodes = Join-Path $fixtureDirectory 'importer-unit-codes.json'
            $previousPreference = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                $exportOutput = @(& python -I -c "import json, sys; sys.path.insert(0, sys.argv[1]); import import_samples as m; json.dump({k: m.unit(k)[0] for k in m.UNITS}, open(sys.argv[2], 'w', encoding='utf-8'), ensure_ascii=False)" (Split-Path -Parent $importer) $unitCodes 2>&1 | ForEach-Object { $_.ToString() })
                $exportExit = $LASTEXITCODE
            } finally { $ErrorActionPreference = $previousPreference }
            Assert-Check ($exportExit -eq 0 -and (Test-Path -LiteralPath $unitCodes)) ('Importer unit codes exported for the search acceptance ' + ($exportOutput -join ' '))
            Set-TestEnvironment 'PHARMASSIST_SCRUM112_SAMPLES' $Scrum119Samples
            Set-TestEnvironment 'PHARMASSIST_IMPORTER_UNIT_CODES' $unitCodes
            $searchLog = Join-Path $EvidenceDirectory 'maven-scrum112-search-acceptance.log'
            Push-Location $repository
            try {
                $previousPreference = $ErrorActionPreference
                $ErrorActionPreference = 'Continue'
                try {
                    & cmd /c "cd /d `"$repository`" && .\mvnw.cmd -B -Dtest=MedicationSearchAcceptance test > `"$searchLog`" 2>&1"
                    $searchExit = $LASTEXITCODE
                } finally { $ErrorActionPreference = $previousPreference }
            }
            finally { Pop-Location }
            $searchText = Get-Content -Raw $searchLog
            Assert-NoSecrets $searchText 'the SCRUM-112 search acceptance Maven log'
            Assert-Check ($searchExit -eq 0 -and $searchText -match 'BUILD SUCCESS' -and
                $searchText -match 'Tests run: 30, Failures: 0, Errors: 0, Skipped: 0') 'MedicationSearchAcceptance passes on the 20 reviewed samples under the SCRUM-111 review rules'
            $results.Scrum112SearchAcceptance = [ordered]@{ Status = 'PASSED'; Tests = 30; SearchableProducts = 20 }

            # SCRUM-113 details acceptance reuses the reviewed samples and the importer unit codes.
            $detailsLog = Join-Path $EvidenceDirectory 'maven-scrum113-details-acceptance.log'
            Push-Location $repository
            try {
                $previousPreference = $ErrorActionPreference
                $ErrorActionPreference = 'Continue'
                try {
                    & cmd /c "cd /d `"$repository`" && .\mvnw.cmd -B -Dtest=MedicationDetailsAcceptance test > `"$detailsLog`" 2>&1"
                    $detailsExit = $LASTEXITCODE
                } finally { $ErrorActionPreference = $previousPreference }
            }
            finally { Pop-Location }
            $detailsText = Get-Content -Raw $detailsLog
            Assert-NoSecrets $detailsText 'the SCRUM-113 details acceptance Maven log'
            Assert-Check ($detailsExit -eq 0 -and $detailsText -match 'BUILD SUCCESS' -and
                $detailsText -match 'Tests run: 22, Failures: 0, Errors: 0, Skipped: 0') 'MedicationDetailsAcceptance passes on the 20 reviewed samples under the SCRUM-111 review rules'
            $results.Scrum113DetailsAcceptance = [ordered]@{ Status = 'PASSED'; Tests = 22; Products = 20 }
        }
    }

    foreach ($name in $containers) {
        $logs = (Invoke-Docker -Arguments @('logs', $name) -AllowFailure).Output
        Assert-NoSecrets $logs 'container logs'
        $logs | Set-Content -Encoding utf8 -LiteralPath (Join-Path $EvidenceDirectory ($name + '.log'))
    }
    Assert-Check $true 'No synthetic secret appears in any container log'
    Assert-Check ($argumentInspections -ge 1) 'Credential SQL argv inspection passed with quote/backslash/dollar secrets and no execute option'
    $results.M3.ProcessArgumentsInspected = $argumentInspections
    $results.M3.NoSecretLogs = $true
    $results.M3.Status = 'RESOLVED'
    $runSucceeded = $true
    Write-Host "Completed $($checks.Count) checks against isolated local resources. No cloud connection was made."
}
finally {
    $results.Checks = @($checks)
    $results.ChecksPassed = $checks.Count
    $results.FinishedUtc = [DateTime]::UtcNow.ToString('o')
    $results.Completed = $runSucceeded
    $results.M3.ProcessArgumentsInspected = $argumentInspections
    foreach ($container in $containers) { Invoke-Docker -Arguments @('rm', '--force', '--volumes', $container) -AllowFailure | Out-Null }
    if ($created.Data) { Invoke-Docker -Arguments @('volume', 'rm', $dataVolume) -AllowFailure | Out-Null }
    if ($created.Tls) { Invoke-Docker -Arguments @('volume', 'rm', $tlsVolume) -AllowFailure | Out-Null }
    if ($created.Network) { Invoke-Docker -Arguments @('network', 'rm', $network) -AllowFailure | Out-Null }
    if (Test-Path -LiteralPath $fixtureDirectory) {
        $resolved = [IO.Path]::GetFullPath($fixtureDirectory)
        $separator = [IO.Path]::DirectorySeparatorChar
        $temporaryRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd($separator) + $separator
        if ($resolved.StartsWith($temporaryRoot, [StringComparison]::OrdinalIgnoreCase) -and
            [IO.Path]::GetFileName($resolved) -eq $prefix) { Remove-Item -LiteralPath $resolved -Recurse -Force }
    }
    foreach ($name in $savedEnvironment.Keys) { [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process') }
    if (Test-Path -LiteralPath $EvidenceDirectory) {
        $json = $results | ConvertTo-Json -Depth 7
        Assert-NoSecrets $json 'verification evidence'
        $json | Set-Content -Encoding utf8 -Path (Join-Path $EvidenceDirectory 'privilege-separation-results.json')
    }
}
