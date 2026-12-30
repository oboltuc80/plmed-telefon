#requires -Version 5.1
<#
  PL-Med Telefon - skrypt testowy (T1). Windows PowerShell 5.1, bez instalowania czegokolwiek.

  Pyta o adres telefonu i hasło z ekranu aplikacji (login: plmed). Hasło trzyma tylko w pamięci
  na czas działania skryptu - nigdzie go nie zapisuje.

  Menu:
    1 - stan (GET /api/v1/status)
    2 - zdarzenia na żywo (GET /api/v1/events, wait=25): godzina odbioru, typ, kierunek, numer,
        opóźnienie względem pola "time" (zegar komputera minus zegar telefonu)
    3 - zadzwoń (POST /api/v1/calls)
    4 - ostatnie 10 z rejestru połączeń (GET /api/v1/calls/log)

  Uruchomienie (w zwykłym oknie PowerShell, nie w ISE):
    powershell -ExecutionPolicy Bypass -File .\test_telefon.ps1
#>

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::Expect100Continue = $false

$Login = 'plmed'
$script:Base = $null
$script:Auth = $null

function Read-Address {
    while ($true) {
        $a = (Read-Host 'Adres telefonu z ekranu aplikacji (np. 192.168.1.20:8084)').Trim()
        $a = $a -replace '^https?://', ''
        $a = $a.TrimEnd('/')
        if ($a -eq '') { continue }
        if ($a -notmatch ':\d+$') { $a = "$a`:8084" }
        return "http://$a"
    }
}

function Read-Password {
    $sec = Read-Host "Hasło (login: $Login)" -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try {
        $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
        $bytes = [Text.Encoding]::UTF8.GetBytes("$($Login):$plain")
        return 'Basic ' + [Convert]::ToBase64String($bytes)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

function ConvertFrom-Body($Content) {
    $text = if ($Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($Content) } else { [string]$Content }
    if ($text.Trim() -eq '') { return $null }
    try { return $text | ConvertFrom-Json } catch { return [pscustomobject]@{ code = 'not_json'; message = $text } }
}

# Zwraca obiekt: Status (kod HTTP, 0 = brak połączenia), Json, Ms (czas odpowiedzi), Error (opis braku połączenia)
function Invoke-Api([string]$Method, [string]$Path, $Body = $null, [int]$TimeoutSec = 15) {
    $uri = "$($script:Base)$Path"
    $headers = @{ Authorization = $script:Auth }
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        if ($null -ne $Body) {
            $bytes = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Compress))
            $r = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -Body $bytes `
                -ContentType 'application/json; charset=utf-8' -TimeoutSec $TimeoutSec -UseBasicParsing
        } else {
            $r = Invoke-WebRequest -Uri $uri -Method $Method -Headers $headers -TimeoutSec $TimeoutSec -UseBasicParsing
        }
        return [pscustomobject]@{ Status = [int]$r.StatusCode; Json = (ConvertFrom-Body ([byte[]]$r.RawContentStream.ToArray())); Ms = $sw.ElapsedMilliseconds; Error = $null }
    } catch [System.Net.WebException] {
        $resp = $_.Exception.Response
        if ($null -eq $resp) {
            return [pscustomobject]@{ Status = 0; Json = $null; Ms = $sw.ElapsedMilliseconds; Error = $_.Exception.Message }
        }
        # PowerShell 5.1 sam czyta tresc odpowiedzi bledu do ErrorDetails.Message
        $text = if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $_.ErrorDetails.Message } else { '' }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Json = (ConvertFrom-Body $text); Ms = $sw.ElapsedMilliseconds; Error = $null }
    }
}

function Write-ApiError($r) {
    if ($r.Status -eq 0) {
        Write-Host "Brak połączenia z telefonem: $($r.Error)" -ForegroundColor Red
    } elseif ($r.Json) {
        Write-Host ("HTTP {0}  {1}: {2}" -f $r.Status, $r.Json.code, $r.Json.message) -ForegroundColor Red
    } else {
        Write-Host "HTTP $($r.Status)" -ForegroundColor Red
    }
}

function Format-Time([string]$Iso) {
    $t = [DateTimeOffset]::Parse($Iso, [Globalization.CultureInfo]::InvariantCulture)
    return $t.LocalDateTime.ToString('yyyy-MM-dd HH:mm:ss')
}

function Format-Number($Item) {
    if ($Item.number) { return $Item.number }
    if ($Item.numberHidden) { return '(zastrzeżony)' }
    return '(nieznany)'
}

function Show-Status {
    $r = Invoke-Api GET '/api/v1/status'
    $received = [DateTimeOffset]::Now
    if ($r.Status -ne 200) { Write-ApiError $r; return }
    $s = $r.Json
    Write-Host ''
    Write-Host ("  aplikacja     {0} {1}" -f $s.app, $s.version)
    Write-Host ("  api           {0}" -f $(if ($s.api) { $s.api } else { '(brak pola - aplikacja sprzed 0.6)' }))
    Write-Host ("  telefon       {0}, Android {1}" -f $s.model, $s.android)
    Write-Host ("  deviceId      {0}" -f $s.deviceId)
    Write-Host ("  działa od     {0}" -f (Format-Time $s.startedAt))
    $ok = { param($v) if ($v) { 'true' } else { 'false  <-- brak uprawnienia' } }
    Write-Host ("  phone         {0}" -f (& $ok $s.permissions.phone))
    Write-Host ("  callLog       {0}" -f (& $ok $s.permissions.callLog))
    Write-Host ("  defaultSim    {0}" -f $s.defaultSim)
    Write-Host ("  callState     {0}" -f $s.callState)
    Write-Host ("  lastEventId   {0}" -f $s.lastEventId)
    if ($s.time) {
        # zegar komputera w połowie czasu odpowiedzi minus zegar telefonu
        $t = [DateTimeOffset]::Parse($s.time, [Globalization.CultureInfo]::InvariantCulture)
        $diff = ($received.AddMilliseconds(-$r.Ms / 2) - $t).TotalSeconds
        Write-Host ("  czas telefonu {0}" -f $t.ToString('yyyy-MM-dd HH:mm:ss.fff zzz'))
        Write-Host ("  różnica       {0:N2} s (zegar komputera minus zegar telefonu)" -f $diff)
    } else {
        Write-Host '  czas telefonu brak (starsza wersja aplikacji)'
    }
    Write-Host ("  (odpowiedź w {0} ms)" -f $r.Ms) -ForegroundColor DarkGray
}

function Write-EventLine($e) {
    $t = [DateTimeOffset]::Parse($e.time, [Globalization.CultureInfo]::InvariantCulture)
    $delay = ([DateTimeOffset]::Now - $t).TotalSeconds
    # godzina zdarzenia z zegara telefonu (ringing, dialing) i poczatek rozmowy (answered, ended) - do porownania
    $clock = { param($iso) if ($iso) { [DateTimeOffset]::Parse($iso, [Globalization.CultureInfo]::InvariantCulture).LocalDateTime.ToString('HH:mm:ss.fff') } else { '-' } }
    $extra = ''
    if ($e.type -eq 'ringing' -or $e.type -eq 'dialing') { $extra = "godzina=$(& $clock $e.time)" }
    if ($e.type -eq 'answered') { $extra = "początek=$(& $clock $e.startTime)" }
    if ($e.type -eq 'ended') {
        $conn = if ($null -eq $e.connected) { '?' } else { $e.connected.ToString().ToLower() }
        $logId = if ($null -eq $e.logId) { '-' } else { $e.logId }
        $extra = "connected=$conn  czas=$($e.durationSec) s  źródło=$($e.source)  logId=$logId  początek=$(& $clock $e.startTime)"
    }
    if ($e.requestId) { $extra += "  requestId=$($e.requestId)" }
    $color = switch ($e.type) { 'ringing' { 'Yellow' } 'answered' { 'Green' } 'dialing' { 'Cyan' } default { 'White' } }
    Write-Host ('{0}  {1,-8} {2,-3}  {3,-16}  opóźnienie {4,6:N2} s  callId {5}  {6}' -f `
        [DateTime]::Now.ToString('HH:mm:ss.fff'), $e.type, $e.direction, (Format-Number $e), $delay, $e.callId, $extra) -ForegroundColor $color
}

function Test-KeyQ {
    try {
        while ([Console]::KeyAvailable) {
            $k = [Console]::ReadKey($true)
            if ($k.Key -eq [ConsoleKey]::Q -or $k.Key -eq [ConsoleKey]::Escape) { return $true }
        }
    } catch { }
    return $false
}

function Watch-Events {
    $r = Invoke-Api GET '/api/v1/events'
    if ($r.Status -ne 200) { Write-ApiError $r; return }
    $after = $r.Json.lastEventId
    Write-Host ''
    Write-Host 'Zdarzenia na żywo. Q albo Esc - powrót do menu (po najbliższej odpowiedzi, najwyżej 25 s).' -ForegroundColor DarkGray
    Write-Host 'Opóźnienie = zegar komputera minus czas zdarzenia z telefonu (zegary mogą się różnić o ułamek sekundy).' -ForegroundColor DarkGray
    while ($true) {
        if (Test-KeyQ) { break }
        $r = Invoke-Api GET "/api/v1/events?after=$after&wait=25" -TimeoutSec 40
        if ($r.Status -ne 200) {
            Write-ApiError $r
            if ($r.Status -eq 401) { return }
            Start-Sleep -Seconds 3
            continue
        }
        foreach ($e in @($r.Json.events)) { Write-EventLine $e }
        $after = $r.Json.lastEventId
    }
}

function Invoke-Call {
    $n = (Read-Host 'Numer do wybrania (np. +48600100200 albo 600 100 200)').Trim()
    if ($n -eq '') { return }
    $requestId = 'ps-' + [DateTime]::Now.ToString('HHmmss')
    Write-Host "Zlecam (requestId $requestId)..." -ForegroundColor DarkGray
    $r = Invoke-Api POST '/api/v1/calls' @{ number = $n; requestId = $requestId } -TimeoutSec 10
    if ($r.Status -eq 200) {
        Write-Host ("Telefon wybiera numer: callId {0} (odpowiedź w {1} ms)" -f $r.Json.callId, $r.Ms) -ForegroundColor Green
    } else {
        Write-ApiError $r
    }
}

function Show-Log {
    $r = Invoke-Api GET '/api/v1/calls/log?limit=10'
    if ($r.Status -ne 200) { Write-ApiError $r; return }
    $rows = @($r.Json.calls)
    if ($rows.Count -eq 0) { Write-Host 'Rejestr połączeń jest pusty.'; return }
    $rows | ForEach-Object {
        [pscustomobject]@{
            'czas'      = Format-Time $_.time
            'kierunek'  = $_.direction
            'wynik'     = $_.result
            'numer'     = Format-Number $_
            'sek.'      = $_.durationSec
            'logId'     = $_.logId
        }
    } | Format-Table -AutoSize | Out-Host
}

# --- start --------------------------------------------------------------------------------------------------------

Write-Host 'PL-Med Telefon - test (T1)' -ForegroundColor Cyan
$script:Base = Read-Address
while ($true) {
    $script:Auth = Read-Password
    $r = Invoke-Api GET '/api/v1/status'
    if ($r.Status -eq 200) { break }
    Write-ApiError $r
    if ($r.Status -eq 0) { $script:Base = Read-Address }
}
Write-Host "Połączono: $($script:Base)" -ForegroundColor Green

while ($true) {
    Write-Host ''
    Write-Host '1 - stan   2 - zdarzenia na żywo   3 - zadzwoń   4 - ostatnie 10 z rejestru   0 - koniec'
    $c = (Read-Host 'Wybór').Trim()
    switch ($c) {
        '1' { Show-Status }
        '2' { Watch-Events }
        '3' { Invoke-Call }
        '4' { Show-Log }
        '0' { return }
        default { }
    }
}
