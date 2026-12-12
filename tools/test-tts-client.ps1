#requires -Version 7.0
<#
.SYNOPSIS
Run the independent Android client against the currently configured AniTTS engine on user 0.
.DESCRIPTION
Requires the probe APK and an activated Japanese voice. Use 44100 for Fish and 24000 for Qwen
or Pocket. The first file, repeat and speak requests are ordinary calls. Check the service's
diagnostic source before classifying a request as a cache hit. No route or system settings
are read or changed. Generated files stay in the probe's private directory.

Use -TestDebugBypass only with a debug AniTTS APK to exercise forced inference, cancellation
and recovery. Leave fallback disabled in AniTTS for source-controlled comparisons.
.EXAMPLE
pwsh tools/test-tts-client.ps1 -Adb C:\Android-sdk\platform-tools\adb.exe -SampleRate 44100 -TestDebugBypass
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Adb,
    [Parameter(Mandatory)] [ValidateSet(24000, 44100)] [int] $SampleRate,
    [string] $Serial,
    [ValidateRange(10, 900)] [int] $TimeoutSeconds = 240,
    [switch] $TestDebugBypass
)

$ErrorActionPreference = 'Stop'
$executable = (Get-Command $Adb -CommandType Application -ErrorAction Stop).Source
$deviceArgs = if ($Serial) { @('-s', $Serial) }

function Invoke-ProbeShell([string[]] $ShellArgs, [int] $DeadlineSeconds = 15) {
    $start = [System.Diagnostics.ProcessStartInfo]::new($executable)
    foreach ($arg in (@($deviceArgs) + @('shell') + $ShellArgs)) {
        if ($arg) { $start.ArgumentList.Add($arg) }
    }
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($DeadlineSeconds * 1000)) {
            $process.Kill()
            $null = $process.WaitForExit(3000)
            if ($ShellArgs[1] -eq 'instrument') {
                # Only the independent test process. Never force-stop the TTS service.
                $null = Invoke-ProbeShell @('am', 'force-stop', '--user', '0', 'dev.animetts.probe')
            }
            throw "Probe command timed out after $DeadlineSeconds seconds"
        }
        if ($process.ExitCode -ne 0) { throw "ADB failed ($($process.ExitCode)) $($stderr.Result)" }
        return $stdout.Result.Trim()
    } finally { $process.Dispose() }
}

if ((Invoke-ProbeShell @('am', 'get-current-user')) -ne '0') {
    throw 'Select Android user 0 before testing.'
}
if ($TestDebugBypass) {
    # Release builds ignore the debug-only flag and would give misleading timings.
    $null = Invoke-ProbeShell @('run-as', 'dev.animetts', 'id')
}

$run = [Guid]::NewGuid().ToString('N').Substring(0, 10)
function Test-ClientCase([string] $Name, [string] $Mode, [string[]] $Flags) {
    $prefix = "probe-$run-$Name"
    $arguments = @('am', 'instrument', '--user', '0', '-w', '-r',
        '-e', 'mode', $Mode, '-e', 'sampleRate', "$SampleRate", '-e', 'timeout', "$TimeoutSeconds",
        '-e', 'text', '百五十メートル進んだ後、左折して、再び左車線を通行します。',
        '-e', 'outputPrefix', $prefix) + $Flags + @('dev.animetts.probe/.TtsProbe')
    $log = Invoke-ProbeShell $arguments ($TimeoutSeconds + 180)
    $fields = [ordered]@{ test = $Name }
    foreach ($line in ($log -split '\r?\n')) {
        if ($line -match '^INSTRUMENTATION_RESULT: ([a-z0-9_]+)=(.*)$') { $fields[$Matches[1]] = $Matches[2] }
    }
    if ($log -notmatch '(?m)^INSTRUMENTATION_CODE: -1\s*$' -or $fields.mode -ne $Mode) {
        throw "Probe $Name failed. $($fields.failure) $($fields.callback) $($fields.file_status)"
    }
    if ($Mode -eq 'file') { $fields.private_file_prefix = $prefix }
    [pscustomobject]$fields
}

$plain = @('-e', 'plain', 'true')
$play = @('-e', 'mediaPlayer', 'true')
$bypass = @('-e', 'bypassCache', 'true')
$invalid = $plain + @('-e', 'invalidRequest', 'true')
Test-ClientCase 'first' file ($plain + $play)
Test-ClientCase 'repeat' file ($plain + $play + @('-e', 'extension', 'mp3'))
Test-ClientCase 'speak' speak $plain
Test-ClientCase 'invalid-file' file $invalid
Test-ClientCase 'invalid-speak' speak $invalid
if ($TestDebugBypass) {
    Test-ClientCase 'forced-file' file ($bypass + $play + @('-e', 'extension', 'mp3'))
    Test-ClientCase 'forced-speak' speak $bypass
    Test-ClientCase 'cancel-file' file ($bypass + @('-e', 'cancel', 'true'))
    Test-ClientCase 'cancel-speak' speak ($bypass + @('-e', 'cancel', 'true', '-e', 'cancelAfterPcm', 'true'))
    Test-ClientCase 'recovery' file ($plain + $play)
}
