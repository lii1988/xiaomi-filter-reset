param(
    [string] $Sdk = $env:ANDROID_HOME,
    [string] $Platform = 'android-34',
    [string] $BuildTools = '36.1.0',
    [string] $JavaHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if ($JavaHome) { $env:JAVA_HOME = (Resolve-Path -LiteralPath $JavaHome).Path }

function Get-JdkTool {
    param([string] $Name)
    if ($JavaHome) { return Join-Path $env:JAVA_HOME "bin\$Name.exe" }
    return (Get-Command "$Name.exe" -CommandType Application).Source
}

function Invoke-Tool {
    param([string] $Tool, [string[]] $ToolArgs)
    & $Tool @ToolArgs
    if ($LASTEXITCODE -ne 0) { throw "$Tool failed with exit code $LASTEXITCODE" }
}

$tools = Join-Path $Sdk "build-tools\$BuildTools"
$platformJar = Join-Path $Sdk "platforms\$Platform\android.jar"
if (-not (Test-Path -LiteralPath $platformJar -PathType Leaf)) {
    throw "Android platform jar not found: $platformJar"
}
if (-not (Test-Path -LiteralPath $tools -PathType Container)) {
    throw "Android Build Tools not found: $tools"
}

$build = Join-Path $PSScriptRoot 'build'
$work = Join-Path $build ([Guid]::NewGuid().ToString())
$classes = Join-Path $work 'classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
try {
    $java = Join-Path $PSScriptRoot 'src\com\example\ndefreader\MainActivity.java'
    $manifest = Join-Path $PSScriptRoot 'AndroidManifest.xml'
    $jar = Join-Path $work 'app.jar'
    $unsigned = Join-Path $work 'unsigned.apk'
    $aligned = Join-Path $work 'aligned.apk'
    $signed = Join-Path $work 'signed.apk'
    $apk = Join-Path $build 'nfc-ndef-debug.apk'
    $key = Join-Path $build 'debug.keystore'

    $jarTool = Get-JdkTool 'jar'
    Invoke-Tool (Get-JdkTool 'javac') @('--release', '8', '-encoding', 'UTF-8', '-Xlint:all',
        '-classpath', $platformJar, '-d', $classes, $java)
    Invoke-Tool $jarTool @('cf', $jar, '-C', $classes, '.')
    Invoke-Tool (Join-Path $tools 'd8.bat') @('--min-api', '21', '--lib', $platformJar,
        '--output', $work, $jar)
    Invoke-Tool (Join-Path $tools 'aapt2.exe') @('link', '-I', $platformJar,
        '--manifest', $manifest, '-o', $unsigned)
    Push-Location $work
    try {
        Invoke-Tool $jarTool @('uf', $unsigned, 'classes.dex')
    } finally {
        Pop-Location
    }
    Invoke-Tool (Join-Path $tools 'zipalign.exe') @('-f', '4', $unsigned, $aligned)
    if (-not (Test-Path -LiteralPath $key -PathType Leaf)) {
        Invoke-Tool (Get-JdkTool 'keytool') @('-genkeypair', '-keystore', $key, '-storepass', 'android',
            '-keypass', 'android', '-alias', 'androiddebugkey', '-keyalg', 'RSA',
            '-keysize', '2048', '-validity', '10000', '-dname', 'CN=Android Debug,O=Android,C=US')
    }
    $signer = Join-Path $tools 'apksigner.bat'
    Invoke-Tool $signer @('sign', '--ks', $key, '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', $signed, $aligned)
    Invoke-Tool $signer @('verify', '--verbose', $signed)
    Move-Item -LiteralPath $signed -Destination $apk -Force
    Write-Output $apk
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
