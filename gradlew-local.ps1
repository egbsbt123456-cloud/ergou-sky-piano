# Project-local ASCII cache avoids Windows JVM argument-file encoding problems.
$ErrorActionPreference = 'Stop'
& "$PSScriptRoot\gradlew.bat" --gradle-user-home "$PSScriptRoot\.gradle-user-home" @args
exit $LASTEXITCODE
