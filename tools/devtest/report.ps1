param(
    [Parameter(Mandatory = $true)][string]$Action,
    [Parameter(Mandatory = $true)][string]$Directory,
    [string]$Device,
    [string]$App,
    [string]$Scenario,
    [string]$Expected,
    [string]$Stable,
    [int]$BottomLimit,
    [string]$BottomStable
)
$ErrorActionPreference = 'Stop'
$tracePath = Join-Path $Directory trace.json
$checkerPath = Join-Path $Directory checker.txt
$trace = if (Test-Path -LiteralPath $tracePath) { Get-Content -Raw -Encoding UTF8 -LiteralPath $tracePath | ConvertFrom-Json }

switch ($Action) {
    path { Write-Output $trace.output.path }
    bounds {
        $last = $trace.frames | Where-Object result -eq ADDED | Select-Object -Last 1
        if ($last.target) { Write-Output ($last.target -join ',') }
    }
    fingerprint {
        Add-Type -AssemblyName System.Drawing
        $last = $trace.frames | Where-Object result -eq ADDED | Select-Object -Last 1
        $image = [Drawing.Bitmap]::new((Join-Path $Directory bottom.png))
        try {
            $left = [Math]::Max(0, $last.target[0])
            $right = [Math]::Min($image.Width, $last.target[2])
            $top = [Math]::Max(0, $last.target[1])
            $bottom = [Math]::Min($image.Height, $last.target[3])
            $gutter = [Math]::Floor(($right - $left) / 50)
            $rect = [Drawing.Rectangle]::new($left + $gutter, $top, $right - $left - 2 * $gutter, $bottom - $top)
            $crop = $image.Clone($rect, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
            $stream = [IO.MemoryStream]::new()
            $sha = [Security.Cryptography.SHA256]::Create()
            try {
                $crop.Save($stream, [Drawing.Imaging.ImageFormat]::Png)
                [Convert]::ToBase64String($sha.ComputeHash($stream.ToArray()))
            } finally {
                $sha.Dispose()
                $stream.Dispose()
                $crop.Dispose()
            }
        } finally { $image.Dispose() }
    }
    record {
        $check = if (Test-Path -LiteralPath $checkerPath) {
            Get-Content -LiteralPath $checkerPath -Encoding UTF8 -TotalCount 1 | ConvertFrom-Json
        }
        $reason = if ($trace.stopReason) { $trace.stopReason } else { 'no_trace' }
        $stopPass = $Expected -ceq 'any' -or $reason -cin ($Expected -split ',')
        $needsMessage = $reason -cnotin @('end_of_page', 'no_scroll_area', 'manual_save')
        $stopPass = $stopPass -and $reason -cnotin @('no_trace', 'in_progress', 'dismissed') -and
            (!$needsMessage -or $trace.message)
        $seams = if ($check.seamResult) { $check.seamResult } else { 'unavailable' }
        $end = if ($BottomLimit -eq 0) { 'skipped' } elseif ($BottomStable -ne 'yes') { 'unstable' } else { $check.endResult }
        $savedOrRefused = ($check.pass -and $check.size.pass) -or
            ($Expected -ceq 'secure_window' -and $reason -ceq 'secure_window' -and @($trace.frames).Count -eq 0)
        $passed = $savedOrRefused -and $stopPass -and $Stable -eq 'yes' -and $end -notin @('fail', 'unstable') -and
            ($seams -eq 'pass' -or $Expected -ne 'end_of_page')
        $result = if ($passed) { 'pass' } else { 'fail' }
        $frameCount = @($trace.frames | Where-Object result -eq ADDED).Count
        $row = @((Get-Date).ToString('o'), $Device, $App, $Scenario, $frameCount, $reason,
            $seams, $end, $result, $tracePath)
        $table = 'C:/Users/User/.t3/projects/longshot-testrun/results.tsv'
        $utf8 = [Text.UTF8Encoding]::new($false)
        if (!(Test-Path -LiteralPath $table)) {
            $header = "timestamp`tdevice`tapp+version`tscenario`tframes`tstop reason`tseam result`tend result`tpass/fail`ttrace path"
            [IO.File]::WriteAllText($table, $header + [Environment]::NewLine, $utf8)
        }
        [IO.File]::AppendAllText($table, ($row -join [char]9) + [Environment]::NewLine, $utf8)
        Write-Output "$result $Scenario ($reason, stability=$Stable) $Directory"
        if (!$passed) { exit 1 }
    }
    default { throw "Unknown report action $Action" }
}
