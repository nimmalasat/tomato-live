# Drives one order from PLACED to DELIVERED while a second window shows the SSE stream.
# Needs the app running with EVAL_ENDPOINTS_ENABLED=true.
param([string]$Base = "http://localhost:8080")
$ErrorActionPreference = "Stop"

$line = Get-Content (Join-Path $PSScriptRoot "..\.env") | Where-Object { $_ -match '^\s*WEBHOOK_SECRET\s*=' } | Select-Object -First 1
if (-not $line) { throw "WEBHOOK_SECRET is not in .env" }
$secret = ($line -split '=', 2)[1].Trim()

function Post($path, $token, $body, $headers = @{}) {
    if ($token) { $headers["Authorization"] = "Bearer $token" }
    Invoke-RestMethod -Method Post -Uri "$Base$path" -Headers $headers -ContentType "application/json" -Body $body
}

$actors = Post "/api/eval/actors" $null '{"riders":1,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":1}'
$rider = $actors.riders[0]
$restaurant = $actors.restaurants[0]
$customer = $actors.customers[0]
$lat = 12.9600
$lng = 77.5850

function Ping-Rider {
    $script:lat += 0.0012
    $script:lng += 0.0009
    Post "/api/riders/$($rider.id)/location" $rider.token (@{lat = $script:lat; lng = $script:lng} | ConvertTo-Json) | Out-Null
}
function Set-Status($token, $status) {
    Post "/api/orders/$($order.id)/status" $token (@{status = $status} | ConvertTo-Json) | Out-Null
    Write-Host "Status -> $status"
}

Ping-Rider
$body = @{restaurant_id = $restaurant.id; items = @(@{name = "Meal"; quantity = 1; price = 100.00})} | ConvertTo-Json -Depth 4
$order = Post "/api/orders" $customer.token $body @{"Idempotency-Key" = [guid]::NewGuid().ToString()}
Write-Host "Order $($order.id) created"

Start-Process cmd.exe -ArgumentList "/k curl.exe -N -H `"Authorization: Bearer $($customer.token)`" $Base/api/orders/$($order.id)/track"
Start-Sleep 3

$event = '{"id":"evt_' + [guid]::NewGuid() + '","type":"payment.succeeded","data":{"order_id":"' + $order.id + '","amount":100.00}}'
$time = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$hmac = New-Object System.Security.Cryptography.HMACSHA256
$hmac.Key = [Text.Encoding]::UTF8.GetBytes($secret)
$hex = ([BitConverter]::ToString($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("$time.$event"))) -replace '-', '').ToLower()
Post "/api/payments/webhook" $null $event @{"X-Signature" = "t=$time,v1=$hex"} | Out-Null
Write-Host "Paid"

Set-Status $restaurant.token "ACCEPTED"
Start-Sleep 2
Ping-Rider
Set-Status $restaurant.token "READY"

$offer = $null
for ($i = 0; $i -lt 40 -and -not $offer; $i++) {
    Start-Sleep 1
    Ping-Rider
    $open = Invoke-RestMethod -Uri "$Base/api/riders/$($rider.id)/offers" -Headers @{Authorization = "Bearer $($rider.token)"}
    $offer = $open.offers | Where-Object { $_.order_id -eq $order.id } | Select-Object -First 1
}
if (-not $offer) { throw "No offer in 40 attempts. Were other riders still online? Wait 70 s and retry." }
Post "/api/riders/$($rider.id)/offers/$($offer.offer_id)/accept" $rider.token '{}' | Out-Null
Write-Host "Offer accepted"

1..4 | ForEach-Object { Start-Sleep 2; Ping-Rider }
Set-Status $rider.token "PICKED_UP"
1..4 | ForEach-Object { Start-Sleep 2; Ping-Rider }
Set-Status $rider.token "DELIVERED"
Write-Host "Done. Check the other window."
