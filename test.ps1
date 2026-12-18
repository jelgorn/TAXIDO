#requires -Version 7.0
[CmdletBinding()]
param(
    [ValidateSet('All','Backend','Web','Android','Load')]
    [string]$Suite = 'All'
)

$ErrorActionPreference = 'Stop'
$original = @{}
$failed = @()
function Invoke-Suite([string]$Name, [string]$Directory, [scriptblock]$Run) {
    if (![IO.Path]::IsPathRooted($Directory)) { $Directory = Join-Path $PSScriptRoot $Directory }
    Push-Location $Directory
    try { & $Run } catch { $script:failed += $Name; Write-Warning $_.Exception.Message }
    finally { Pop-Location }
}
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE) { throw "$Program exited with code $LASTEXITCODE." }
}

try {
    foreach ($item in Get-ChildItem Env:) {
        if ($item.Name -match '^(TAXIDO_|SPRING_|NEXT_PUBLIC_|GOOGLE_|GOPAY_|FIREBASE_|ORG_GRADLE_PROJECT_|MAVEN_|DOCKER_|TESTCONTAINERS_)|^(JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|GRADLE_OPTS|JAVA_OPTS|NODE_OPTIONS)$') {
            # Keep toolchain discovery, but drop environment-supplied runtime overrides.
            if ($item.Name -in 'MAVEN_HOME','MAVEN_USER_HOME') { continue }
            $original[$item.Name] = $item.Value
            [Environment]::SetEnvironmentVariable($item.Name, $null, 'Process')
        }
    }

    if ($Suite -in 'All','Backend') {
        Invoke-Suite 'Backend' 'backend' { Invoke-Checked .\mvnw.cmd @('-B','-ntp','verify') }
    }
    if ($Suite -eq 'Load') {
        Invoke-Suite 'Load' 'backend' {
            Invoke-Checked .\mvnw.cmd @('-B','-ntp',
                '-Dtest=LoopbackTestNetworkTest,OfflineRideLifecycleIntegrationTest,PilotDispatchLoadTest,RealtimeDeliveryIntegrationTest#measuresIdleTrackingOverheadAgainstAccountOnly',
                '-Dtaxido.pilot.load=true','-Dtaxido.rt02b.load=true','-Dtaxido.rt02b.load.connections=200','test')
        }
    }
    if ($Suite -in 'All','Web') {
        Invoke-Suite 'Web unit tests' 'web' { Invoke-Checked npm.cmd @('run','test') }
        Invoke-Suite 'Web browser tests' 'web' { Invoke-Checked npm.cmd @('run','test:browser') }
    }
    if ($Suite -in 'All','Android') {
        $androidRoot = $PSScriptRoot
        $androidArgs = @()
        $alias = 'C:/Android/Temp/taxido-ime-repo'
        if ($androidRoot -match '[^\x00-\x7F]' -and (Test-Path -LiteralPath $alias -PathType Container)) {
            $aliasTarget = (Get-Item -LiteralPath $alias).Target
            if ($aliasTarget -and [IO.Path]::GetFullPath($aliasTarget) -ieq [IO.Path]::GetFullPath($androidRoot)) {
                $androidRoot = $alias
                $output = Join-Path (Split-Path $alias -Parent) ('taxido-test-' + [guid]::NewGuid().ToString('N'))
                $null = New-Item -ItemType Directory -Path $output
                $init = Join-Path $output 'build.gradle'
                $gradlePath = $output.Replace('\','/')
                "gradle.beforeProject { p -> p.layout.buildDirectory.set(new File('$gradlePath', p.rootProject.name + '/' + p.name)) }" |
                    Set-Content -LiteralPath $init
                $androidArgs = @('--no-build-cache','--max-workers=1','--init-script',$init)
                if (!$env:GRADLE_USER_HOME -and (Test-Path -LiteralPath 'C:/Android/Gradle/user-home' -PathType Container)) {
                    $original['GRADLE_USER_HOME'] = $null
                    $env:GRADLE_USER_HOME = 'C:/Android/Gradle/user-home'
                }
                Write-Output "Android test build output: $output"
            }
        }
        foreach ($app in 'customer-android','driver-android') {
            Invoke-Suite $app (Join-Path $androidRoot "mobile/$app") {
                Invoke-Checked .\gradlew.bat ($androidArgs + @('--no-daemon','--console=plain','-Ptaxido.synthetic=true',
                    ':app:testDebugUnitTest',':app:lintDebug',':app:assembleDebug',':app:assembleDebugAndroidTest'))
            }
        }
    }
} finally {
    foreach ($name in $original.Keys) {
        [Environment]::SetEnvironmentVariable($name, $original[$name], 'Process')
    }
}
if ($failed.Count) { throw "Synthetic checks failed ($($failed -join ', '))." }
