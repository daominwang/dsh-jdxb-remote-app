[CmdletBinding()]
param(
    [string]$SigningDir = (Join-Path $env:LOCALAPPDATA 'dsh-jdxb\android-signing'),
    [string]$KeystoreName = 'dsh-jdxb-release.p12',
    [string]$KeyAlias = 'dsh-jdxb-release',
    [string]$PasswordFileName = 'store-password.dpapi',
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArgs
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$gradlew = Join-Path $projectRoot 'gradlew.bat'
if (-not (Test-Path -LiteralPath $gradlew -PathType Leaf)) { throw "Gradle wrapper not found: $gradlew" }

$keystorePath = Join-Path $SigningDir $KeystoreName
$passwordPath = Join-Path $SigningDir $PasswordFileName
if (-not (Test-Path -LiteralPath $keystorePath -PathType Leaf)) { throw "Release keystore not found: $keystorePath" }
if (-not (Test-Path -LiteralPath $passwordPath -PathType Leaf)) { throw "Protected release signing password not found: $passwordPath" }

if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe') -PathType Leaf)) {
$jdkCandidates = @(
        (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'),
        (Join-Path ${env:ProgramFiles(x86)} 'Android\Android Studio\jbr')
    )
    $detectedJdk = $jdkCandidates | Where-Object { Test-Path -LiteralPath (Join-Path $_ 'bin\java.exe') -PathType Leaf } | Select-Object -First 1
    if (-not $detectedJdk) { throw 'JAVA_HOME is not set and the Android Studio JBR was not found.' }
    $env:JAVA_HOME = $detectedJdk
}
if (-not $env:ANDROID_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:ANDROID_HOME 'platforms') -PathType Container)) {
    $sdkCandidate = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    if (-not (Test-Path -LiteralPath $sdkCandidate -PathType Container)) { throw 'ANDROID_HOME is not set and the default Android SDK path was not found.' }
    $env:ANDROID_HOME = $sdkCandidate
}
if (-not $env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME }

Add-Type -AssemblyName System.Security
$protectedBytes = [IO.File]::ReadAllBytes($passwordPath)
$passwordBytes = $null
$password = $null
try {
    $passwordBytes = [Security.Cryptography.ProtectedData]::Unprotect(
        $protectedBytes, $null, [Security.Cryptography.DataProtectionScope]::CurrentUser
    )
    $password = [Text.Encoding]::UTF8.GetString($passwordBytes)
    if ([string]::IsNullOrWhiteSpace($password)) { throw 'The protected release signing password is empty.' }
    $env:JDXB_RELEASE_STORE_FILE = $keystorePath
    $env:JDXB_RELEASE_STORE_PASSWORD = $password
    $env:JDXB_RELEASE_KEY_ALIAS = $KeyAlias
    $env:JDXB_RELEASE_KEY_PASSWORD = $password
    if (-not $GradleArgs -or $GradleArgs.Count -eq 0) {
        $GradleArgs = @(
            'testDebugUnitTest', 'testReleaseUnitTest', 'assembleRelease', 'lintRelease', '--rerun-tasks',
            '--console=plain', '--no-daemon', '--offline'
        )
    }
    & $gradlew @GradleArgs
    $exitCode = $LASTEXITCODE
    if ($exitCode -ne 0) { throw "Gradle release build failed with exit code $exitCode." }
    Write-Host 'Release build finished successfully.'
} finally {
    if ($passwordBytes) { [Array]::Clear($passwordBytes, 0, $passwordBytes.Length) }
    $password = $null
    Remove-Item Env:JDXB_RELEASE_STORE_FILE -ErrorAction SilentlyContinue
    Remove-Item Env:JDXB_RELEASE_STORE_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:JDXB_RELEASE_KEY_ALIAS -ErrorAction SilentlyContinue
    Remove-Item Env:JDXB_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
}
