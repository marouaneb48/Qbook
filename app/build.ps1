param([switch]$Test)
$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME/bin/javac.exe")) {
    $studioJbr = 'C:/Program Files/Android/Android Studio/jbr'
    if (Test-Path "$studioJbr/bin/java.exe") { $env:JAVA_HOME = $studioJbr }
    else { throw 'Set JAVA_HOME to a Java 17+ JDK, or install Android Studio.' }
}
if (-not $env:ANDROID_HOME) {
    $sdkCandidate = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
    if (Test-Path $sdkCandidate) { $env:ANDROID_HOME = $sdkCandidate }
    else { throw 'Set ANDROID_HOME to your Android SDK directory.' }
}
Push-Location $PSScriptRoot
try {
    $tasks = @(':app:assembleDebug')
    if ($Test) { $tasks += @(':app:testDebugUnitTest', ':app:lintDebug') }
    & ./gradlew.bat @tasks --console plain
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
    Write-Output "APK: $PSScriptRoot/app/build/outputs/apk/debug/app-debug.apk"
} finally { Pop-Location }
