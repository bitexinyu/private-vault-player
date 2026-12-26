[CmdletBinding()]
param(
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$LocalToolchain = Join-Path $ProjectRoot '.build-toolchain'
$Downloads = Join-Path $LocalToolchain 'downloads'

$JdkUrl = 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip'
$CmdlineToolsUrl = 'https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip'
$CompileSdk = '36'
$BuildTools = '36.0.0'

function Write-Step([string]$Message) {
    Write-Host ''
    Write-Host ('==> ' + $Message) -ForegroundColor Cyan
}

function Test-JdkPath([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    return (Test-Path -LiteralPath (Join-Path $Path 'bin\java.exe') -PathType Leaf)
}

function Find-Jdk {
    $candidates = @(
        $env:PV_JDK_HOME,
        $env:JAVA_HOME,
        (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'),
        (Join-Path ${env:ProgramFiles(x86)} 'Android\Android Studio\jbr'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr')
    )
    foreach ($candidate in $candidates) {
        if (Test-JdkPath $candidate) { return $candidate }
    }
    $jdkRoot = Join-Path $LocalToolchain 'jdk'
    if (Test-Path -LiteralPath $jdkRoot) {
        $child = Get-ChildItem -LiteralPath $jdkRoot -Directory -ErrorAction SilentlyContinue |
            Where-Object { Test-JdkPath $_.FullName } |
            Select-Object -First 1
        if ($null -ne $child) { return $child.FullName }
    }
    return $null
}

function Test-SdkPath([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    $androidJar = Join-Path $Path ("platforms\android-{0}\android.jar" -f $CompileSdk)
    $aapt2 = Join-Path $Path ("build-tools\{0}\aapt2.exe" -f $BuildTools)
    return ((Test-Path -LiteralPath $androidJar -PathType Leaf) -and (Test-Path -LiteralPath $aapt2 -PathType Leaf))
}

function Find-Sdk {
    $candidates = @(
        $env:PV_ANDROID_HOME,
        $env:ANDROID_HOME,
        $env:ANDROID_SDK_ROOT,
        (Join-Path $env:LOCALAPPDATA 'Android\Sdk'),
        (Join-Path $LocalToolchain 'android-sdk')
    )
    foreach ($candidate in $candidates) {
        if (Test-SdkPath $candidate) { return $candidate }
    }
    return $null
}

function Get-Download([string]$Url, [string]$Destination) {
    if (Test-Path -LiteralPath $Destination) {
        $existing = Get-Item -LiteralPath $Destination
        if ($existing.Length -gt 10000000) {
            Write-Host ("Using cached download: " + $Destination)
            return
        }
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
    Write-Host ("Downloading: " + $Url)
    & curl.exe -L --fail --retry 3 --retry-delay 2 --connect-timeout 30 -sS -o $Destination $Url
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $Destination)) {
        Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
        Write-Host 'curl failed, falling back to Invoke-WebRequest...'
        Invoke-WebRequest -Uri $Url -OutFile $Destination -UseBasicParsing
    }
    $size = (Get-Item -LiteralPath $Destination).Length
    Write-Host ("Downloaded bytes: " + $size)
}

function Expand-Zip([string]$ZipPath, [string]$Destination) {
    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    Write-Host ("Extracting: " + $ZipPath)
    Expand-Archive -LiteralPath $ZipPath -DestinationPath $Destination -Force
}

function Write-Banner([string]$Text, [string]$Color = 'Yellow') {
    Write-Host ''
    Write-Host '============================================================' -ForegroundColor $Color
    Write-Host $Text -ForegroundColor $Color
    Write-Host '============================================================' -ForegroundColor $Color
}

try {
    Write-Banner 'YeXia (Night Vault) - Stage 2.3 one-click build'

    $jdk = Find-Jdk
    if ($null -eq $jdk) {
        Write-Step 'No usable JDK found. Downloading portable JDK 21 (about 205 MB, first run only)...'
        $jdkZip = Join-Path $Downloads 'jdk21.zip'
        Get-Download -Url $JdkUrl -Destination $jdkZip
        $jdkRoot = Join-Path $LocalToolchain 'jdk'
        Expand-Zip -ZipPath $jdkZip -Destination $jdkRoot
        $jdk = Find-Jdk
    }
    if ($null -eq $jdk) { throw 'JDK setup failed. Install Android Studio, then run this script again.' }
    $env:JAVA_HOME = $jdk
    $env:Path = (Join-Path $jdk 'bin') + ';' + $env:Path
    Write-Host ("JDK: " + $jdk)

    $sdk = Find-Sdk
    if ($null -eq $sdk) {
        $sdk = Join-Path $LocalToolchain 'android-sdk'
        $sdkManager = Join-Path $sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
        if (-not (Test-Path -LiteralPath $sdkManager -PathType Leaf)) {
            Write-Step 'Android SDK components missing. Downloading Android command-line tools (about 143 MB, first run only)...'
            $cmdZip = Join-Path $Downloads 'commandlinetools.zip'
            Get-Download -Url $CmdlineToolsUrl -Destination $cmdZip
            $extractDir = Join-Path $LocalToolchain 'cmdline-extract'
            if (Test-Path -LiteralPath $extractDir) { Remove-Item -LiteralPath $extractDir -Recurse -Force }
            Expand-Zip -ZipPath $cmdZip -Destination $extractDir
            $latest = Join-Path $sdk 'cmdline-tools\latest'
            New-Item -ItemType Directory -Force -Path $latest | Out-Null
            $source = Join-Path $extractDir 'cmdline-tools'
            if (-not (Test-Path -LiteralPath $source)) { $source = $extractDir }
            Copy-Item -Path (Join-Path $source '*') -Destination $latest -Recurse -Force
        }
        if (-not (Test-Path -LiteralPath $sdkManager -PathType Leaf)) {
            throw 'sdkmanager.bat was not found after extracting command-line tools.'
        }
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = $sdk
        Write-Step 'Accepting SDK licenses and installing platform-tools, Android platform 36 and build-tools 36.0.0...'
        Write-Host '(Large download on the first run. Keep this window open.)'
        $yes = 1..80 | ForEach-Object { 'y' }
        $yes | & $sdkManager --sdk_root="$sdk" --licenses | Out-Null
        & $sdkManager --sdk_root="$sdk" 'platform-tools' ("platforms;android-{0}" -f $CompileSdk) ("build-tools;{0}" -f $BuildTools) | Out-Host
        if (-not (Test-SdkPath $sdk)) {
            throw 'Android SDK component installation did not finish. Run this script again; it resumes from existing downloads.'
        }
    }
    $env:ANDROID_HOME = $sdk
    $env:ANDROID_SDK_ROOT = $sdk
    $env:Path = (Join-Path $sdk 'platform-tools') + ';' + $env:Path
    Write-Host ("Android SDK: " + $sdk)

    $gradlew = Join-Path $ProjectRoot 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $gradlew -PathType Leaf)) {
        throw 'gradlew.bat is missing. Extract the complete project zip before building.'
    }

    $tasks = @(':app:assembleDebug')
    if (-not $SkipTests) { $tasks += ':app:testDebugUnitTest' }

    Write-Step 'Building debug APK and running unit tests (first run downloads Gradle dependencies)...'
    Push-Location $ProjectRoot
    try {
        & $gradlew @tasks --no-daemon --console=plain
        $gradleExit = $LASTEXITCODE
    }
    finally {
        Pop-Location
    }
    if ($gradleExit -ne 0) {
        throw ("Gradle build failed with exit code " + $gradleExit + ". Copy the last 30 lines of this window when asking for help.")
    }

    $apk = Join-Path $ProjectRoot 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw 'Build reported success but app-debug.apk was not found.'
    }
    $dist = Join-Path $ProjectRoot 'dist'
    New-Item -ItemType Directory -Force -Path $dist | Out-Null
    $distApk = Join-Path $dist 'yexia-stage2.3-debug.apk'
    Copy-Item -LiteralPath $apk -Destination $distApk -Force
    $hash = (Get-FileHash -LiteralPath $distApk -Algorithm SHA256).Hash.ToLowerInvariant()

    Write-Banner 'BUILD SUCCESSFUL' 'Green'
    Write-Host ("APK: " + $distApk)
    Write-Host ("Size: " + [math]::Round((Get-Item -LiteralPath $distApk).Length / 1MB, 2) + " MB")
    Write-Host ("SHA256: " + $hash)
    Write-Host ''
    Write-Host 'Copy the APK to your Android phone and install it, or use:'
    Write-Host ('adb install -r "' + $distApk + '"')
    exit 0
}
catch {
    Write-Banner ('BUILD FAILED: ' + $_.Exception.Message) 'Red'
    Write-Host 'First run downloads a lot of data. Check the network connection, then run this script again.'
    exit 1
}
