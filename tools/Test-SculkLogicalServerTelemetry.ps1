param(
    [string] $LogPath = (Join-Path $env:APPDATA ".minecraft\logs\latest.log"),
    [ValidateSet("integrated-logical-server", "dedicated-logical-server")]
    [string] $Component = "integrated-logical-server",
    [switch] $RequireWorkload,
    [switch] $AsJson
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

if (-not (Test-Path -LiteralPath $LogPath -PathType Leaf)) {
    throw "Sculk logical-server telemetry log does not exist: $LogPath"
}

$resolvedLog = (Resolve-Path -LiteralPath $LogPath).Path
$lines = Get-Content -LiteralPath $resolvedLog
$activePattern = "(?:\[LOGICAL_SERVER_LANE_ACTIVE\] component=$Component .* |Logical-server parallel runtime active: component=$Component, )workers=(\d+)"
$stoppedPattern = "(?:\[LOGICAL_SERVER_LANE_STOPPED\] component=$Component .* summary=|Logical-server parallel runtime stopped: component=$Component, )(?<payload>.+)"
$activeMatches = @($lines | Select-String -Pattern $activePattern)
$stoppedLines = @($lines | Select-String -Pattern $stoppedPattern)
$blockers = [Collections.Generic.List[string]]::new()

if ($activeMatches.Count -eq 0) {
    $blockers.Add("No active runtime line was found for component $Component.")
}
if ($stoppedLines.Count -eq 0) {
    $blockers.Add("No stopped runtime summary was found for component $Component. Leave the world or stop the server cleanly first.")
}

$metrics = @{}
$latestSummary = if ($stoppedLines.Count -gt 0) { $stoppedLines[-1].Line } else { "" }
if ($latestSummary.Length -gt 0) {
    $payload = $stoppedLines[-1].Matches[0].Groups["payload"].Value
    if ($activeMatches.Count -gt 0 -and $activeMatches[-1].LineNumber -gt $stoppedLines[-1].LineNumber) {
        $blockers.Add("The latest runtime session has not stopped.")
    }
    foreach ($field in $payload.Split(',')) {
        $separator = $field.IndexOf('=')
        if ($separator -gt 0) {
            $metrics[$field.Substring(0, $separator)] = $field.Substring($separator + 1)
        }
    }
}

function Read-LongMetric {
    param([string] $Name)

    if (-not $metrics.ContainsKey($Name)) {
        $blockers.Add("Runtime summary is missing metric $Name.")
        return 0L
    }
    $value = 0L
    if (-not [long]::TryParse($metrics[$Name], [Globalization.NumberStyles]::Integer, [Globalization.CultureInfo]::InvariantCulture, [ref] $value)) {
        $blockers.Add("Runtime metric $Name is not an integer: $($metrics[$Name]).")
        return 0L
    }
    return $value
}

$tickMetrics = $null
if ($metrics.ContainsKey("ticks")) {
    $tickMetrics = [ordered]@{}
    foreach ($name in "ticks", "pausedCalls", "recentTicks", "recentIntervals", "tickIntervals", "ticksOver50ms") {
        $tickMetrics[$name] = Read-LongMetric $name
    }
    $decimalMetrics = @("recentTps", "averageTps", "recentMspt", "averageMspt", "lastMspt", "minMspt", "maxMspt")
    if ($metrics.ContainsKey("percentileSamples")) {
        $tickMetrics["percentileSamples"] = Read-LongMetric "percentileSamples"
        $decimalMetrics += @("p95Mspt", "p99Mspt", "p999Mspt")
    }
    if ($metrics.ContainsKey("workerBusyNanos")) {
        foreach ($name in "workerBusyNanos", "activeWorkers", "queuedPreparations") {
            $tickMetrics[$name] = Read-LongMetric $name
        }
        $decimalMetrics += "workerUtilisationPercent"
    }
    foreach ($name in $decimalMetrics) {
        $value = 0.0
        if ($metrics[$name] -eq "n/a") {
            $tickMetrics[$name] = $null
        } elseif ($metrics[$name] -match '^\d+\.\d+$' -and [double]::TryParse(
            $metrics[$name], [Globalization.NumberStyles]::AllowDecimalPoint,
            [Globalization.CultureInfo]::InvariantCulture, [ref] $value
        )) {
            $tickMetrics[$name] = $value
        } else {
            $blockers.Add("Missing or invalid tick metric $name.")
        }
    }
}

$workers = if ($activeMatches.Count -gt 0) {
    [int] $activeMatches[-1].Matches[0].Groups[1].Value
} else {
    0
}
$state = if ($metrics.ContainsKey("state")) { $metrics["state"] } else { "missing" }
$inFlight = Read-LongMetric "inFlight"
$queued = Read-LongMetric "queued"
$pendingCommits = Read-LongMetric "pendingCommits"
$selections = Read-LongMetric "chunkPrioritySelections"
$inputPositions = Read-LongMetric "chunkPriorityInputPositions"
$selectedPositions = Read-LongMetric "chunkPrioritySelectedPositions"
$detachedBatches = Read-LongMetric "detachedBatches"
$detachedTasks = Read-LongMetric "detachedBatchTasks"
$completedDetachedTasks = Read-LongMetric "detachedBatchTasksCompleted"
$detachedFallbacks = Read-LongMetric "detachedBatchFallbacks"
$ownerAverageNanos = Read-LongMetric "chunkPriorityOwnerAvgNanos"
$ownerMaximumNanos = Read-LongMetric "chunkPriorityOwnerMaxNanos"
$chunkPacketSerialEncodes = Read-LongMetric "chunkPacketSerialEncodes"
$chunkPacketSerialBytes = Read-LongMetric "chunkPacketSerialBytes"
$chunkPacketSerialNanos = Read-LongMetric "chunkPacketSerialNanos"
$chunkPacketSerialAverageNanos = Read-LongMetric "chunkPacketSerialAvgNanos"
$chunkPacketParallelEncodes = Read-LongMetric "chunkPacketParallelEncodes"
$chunkPacketParallelBytes = Read-LongMetric "chunkPacketParallelBytes"
$chunkPacketParallelNanos = Read-LongMetric "chunkPacketParallelNanos"
$chunkPacketParallelAverageNanos = Read-LongMetric "chunkPacketParallelAvgNanos"
$chunkPacketPreferredMode = if ($metrics.ContainsKey("chunkPacketPreferredMode")) {
    $metrics["chunkPacketPreferredMode"]
} else {
    $blockers.Add("Runtime summary is missing metric chunkPacketPreferredMode.")
    "missing"
}
$chunkPacketEncodingSamples = $chunkPacketSerialEncodes + $chunkPacketParallelEncodes

$chunkPacketSerialNanosPerByte = if ($chunkPacketSerialBytes -gt 0L) {
    $chunkPacketSerialNanos / [double] $chunkPacketSerialBytes
} else {
    $null
}
$chunkPacketParallelNanosPerByte = if ($chunkPacketParallelBytes -gt 0L) {
    $chunkPacketParallelNanos / [double] $chunkPacketParallelBytes
} else {
    $null
}
$chunkPacketParallelSpeedupPercent = if (
    $null -ne $chunkPacketSerialNanosPerByte -and
    $null -ne $chunkPacketParallelNanosPerByte -and
    $chunkPacketParallelNanosPerByte -gt 0.0
) {
    (($chunkPacketSerialNanosPerByte / $chunkPacketParallelNanosPerByte) - 1.0) * 100.0
} else {
    $null
}
$chunkPacketParallelTimeReductionPercent = if (
    $null -ne $chunkPacketSerialNanosPerByte -and
    $null -ne $chunkPacketParallelNanosPerByte -and
    $chunkPacketSerialNanosPerByte -gt 0.0
) {
    (1.0 - ($chunkPacketParallelNanosPerByte / $chunkPacketSerialNanosPerByte)) * 100.0
} else {
    $null
}

if ($state -ne "STOPPED") {
    $blockers.Add("Runtime did not stop cleanly; state=$state.")
}
if ($inFlight -ne 0 -or $queued -ne 0 -or $pendingCommits -ne 0) {
    $blockers.Add("Runtime retained work after stop: inFlight=$inFlight, queued=$queued, pendingCommits=$pendingCommits.")
}
if ($selectedPositions -gt $inputPositions) {
    $blockers.Add("Selected chunk positions exceed input positions.")
}
if ($completedDetachedTasks -gt $detachedTasks) {
    $blockers.Add("Completed detached tasks exceed submitted detached tasks.")
}
if ($chunkPacketSerialEncodes -eq 0L -and (
    $chunkPacketSerialBytes -ne 0L -or
    $chunkPacketSerialNanos -ne 0L -or
    $chunkPacketSerialAverageNanos -ne 0L
)) {
    $blockers.Add("Serial chunk-packet metrics contain timings or bytes without an encode count.")
}
if ($chunkPacketParallelEncodes -eq 0L -and (
    $chunkPacketParallelBytes -ne 0L -or
    $chunkPacketParallelNanos -ne 0L -or
    $chunkPacketParallelAverageNanos -ne 0L
)) {
    $blockers.Add("Parallel chunk-packet metrics contain timings or bytes without an encode count.")
}
if ($chunkPacketSerialEncodes -gt 0L -and $chunkPacketSerialBytes -le 0L) {
    $blockers.Add("Serial chunk-packet encodes did not report serialized bytes.")
}
if ($chunkPacketParallelEncodes -gt 0L -and $chunkPacketParallelBytes -le 0L) {
    $blockers.Add("Parallel chunk-packet encodes did not report serialized bytes.")
}
if ($chunkPacketPreferredMode -notin @("PROBING", "SERIAL", "PARALLEL")) {
    $blockers.Add("Chunk-packet preferred mode is invalid: $chunkPacketPreferredMode.")
}
if ($RequireWorkload -and $selections -eq 0L -and $chunkPacketEncodingSamples -eq 0L) {
    $blockers.Add("No chunk-priority or eligible chunk-packet workload was observed. Join and move through a world before stopping it.")
}
if ($lines -match "Sculk logical-server parallel runtime failed") {
    $blockers.Add("The log contains a Sculk logical-server runtime failure.")
}

$result = [ordered]@{
    LogPath = $resolvedLog
    Component = $Component
    RequireWorkload = [bool] $RequireWorkload
    Result = if ($blockers.Count -eq 0) { "pass" } else { "fail" }
    Workers = $workers
    State = $state
    TickMetrics = if ($null -ne $tickMetrics) { [pscustomobject] $tickMetrics } else { $null }
    ChunkPrioritySelections = $selections
    ChunkPriorityInputPositions = $inputPositions
    ChunkPrioritySelectedPositions = $selectedPositions
    DetachedBatches = $detachedBatches
    DetachedBatchTasks = $detachedTasks
    DetachedBatchTasksCompleted = $completedDetachedTasks
    DetachedBatchFallbacks = $detachedFallbacks
    ChunkPriorityOwnerAverageNanos = $ownerAverageNanos
    ChunkPriorityOwnerMaximumNanos = $ownerMaximumNanos
    ChunkPacketSerialEncodes = $chunkPacketSerialEncodes
    ChunkPacketSerialBytes = $chunkPacketSerialBytes
    ChunkPacketSerialNanos = $chunkPacketSerialNanos
    ChunkPacketSerialAverageNanos = $chunkPacketSerialAverageNanos
    ChunkPacketParallelEncodes = $chunkPacketParallelEncodes
    ChunkPacketParallelBytes = $chunkPacketParallelBytes
    ChunkPacketParallelNanos = $chunkPacketParallelNanos
    ChunkPacketParallelAverageNanos = $chunkPacketParallelAverageNanos
    ChunkPacketPreferredMode = $chunkPacketPreferredMode
    ChunkPacketSerialNanosPerByte = $chunkPacketSerialNanosPerByte
    ChunkPacketParallelNanosPerByte = $chunkPacketParallelNanosPerByte
    ChunkPacketParallelVsSerialSpeedupPercent = $chunkPacketParallelSpeedupPercent
    ChunkPacketParallelVsSerialTimeReductionPercent = $chunkPacketParallelTimeReductionPercent
    ChunkPacketComparisonScope = "Clientbound level-chunk section packet encoding only; normalized by serialized bytes"
    ChunkPacketEncodingObserved = $chunkPacketEncodingSamples -gt 0L
    ParallelExecutionObserved = $detachedBatches -gt 0L
    InFlightAfterStop = $inFlight
    QueuedAfterStop = $queued
    PendingCommitsAfterStop = $pendingCommits
    LatestSummaryLine = $latestSummary
    Blockers = @($blockers)
}

if ($AsJson) {
    [pscustomobject] $result | ConvertTo-Json -Depth 4
} else {
    [pscustomobject] $result | Format-List
}

if ($blockers.Count -gt 0) {
    exit 1
}
