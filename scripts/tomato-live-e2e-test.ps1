[CmdletBinding()]
param(
    [string]$BaseUrl = "https://tomato-live-1-pk1q.onrender.com",
    [switch]$AllowDispatch,
    # Operator assertion only; the script cannot verify PostgreSQL/Redis isolation.
    [switch]$ConfirmIsolatedDispatchEnvironment
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
Add-Type -AssemblyName System.Net.Http

$script:Results = New-Object System.Collections.Generic.List[object]
$script:Actors = New-Object System.Collections.Generic.List[object]
$script:Http = New-Object System.Net.Http.HttpClient
$script:Http.Timeout = [TimeSpan]::FromSeconds(30)
$script:StopReason = $null
$script:WebhookSecret = $null
$script:CriticalFailure = $false
$script:CurrentOperation = $null

function Add-Result {
    param(
        [string]$Name,
        [string]$Endpoint,
        [string]$Expected,
        [string]$Actual,
        [string]$HttpStatus,
        [ValidateSet("PASS", "FAIL", "BLOCKED")][string]$Result
    )

    $script:Results.Add([pscustomobject]@{
        Test       = $Name
        Endpoint   = $Endpoint
        Expected   = $Expected
        Actual     = $Actual
        HTTP       = $HttpStatus
        Result     = $Result
    })
    if ($Result -eq "FAIL") {
        $script:CriticalFailure = $true
    }
}

function Stop-Safely {
    param([string]$Reason)
    $script:StopReason = $Reason
    throw "Stopped safely."
}

function Read-WebhookSecret {
    $envPath = Join-Path (Split-Path -Parent $PSScriptRoot) ".env"
    if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
        throw "The project .env file is missing."
    }

    $line = Get-Content -LiteralPath $envPath |
        Where-Object { $_ -match '^\s*WEBHOOK_SECRET\s*=' } |
        Select-Object -First 1
    if (-not $line) {
        throw "WEBHOOK_SECRET is missing from the project .env file."
    }

    $value = ($line -split "=", 2)[1].Trim()
    if ([string]::IsNullOrWhiteSpace($value)) {
        throw "WEBHOOK_SECRET is empty in the project .env file."
    }
    return $value
}

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        [string]$Token,
        [AllowNull()][object]$Body,
        [hashtable]$Headers = @{},
        [switch]$IncludeBodyText
    )

    $script:CurrentOperation = "$Method $Path"
    $request = $null
    $response = $null
    try {
        $request = New-Object System.Net.Http.HttpRequestMessage(
            [System.Net.Http.HttpMethod]::new($Method),
            ($BaseUrl.TrimEnd("/") + $Path)
        )
        if (-not [string]::IsNullOrEmpty($Token)) {
            $request.Headers.Authorization =
                [System.Net.Http.Headers.AuthenticationHeaderValue]::new("Bearer", $Token)
        }
        foreach ($header in $Headers.GetEnumerator()) {
            [void]$request.Headers.TryAddWithoutValidation($header.Key, [string]$header.Value)
        }
        if ($null -ne $Body) {
            $bytes = [System.Text.Encoding]::UTF8.GetBytes([string]$Body)
            $request.Content = New-Object System.Net.Http.ByteArrayContent(,$bytes)
            $request.Content.Headers.ContentType =
                [System.Net.Http.Headers.MediaTypeHeaderValue]::new("application/json")
        }

        $response = $script:Http.SendAsync($request).GetAwaiter().GetResult()
        $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $bodyText = $null
        if ($IncludeBodyText) {
            $bodyText = $text
        }
        $json = $null
        if (-not [string]::IsNullOrWhiteSpace($text)) {
            try {
                $json = ConvertFrom-Json -InputObject $text -ErrorAction Stop
            } catch {
                $json = $null
            }
        }
        return [pscustomobject]@{
            Status = [int]$response.StatusCode
            Json   = $json
            Text   = $bodyText
            Error  = $null
        }
    } catch {
        return [pscustomobject]@{
            Status = 0
            Json   = $null
            Text   = $null
            Error  = $_.Exception.GetType().Name
        }
    } finally {
        if ($null -ne $response) { $response.Dispose() }
        if ($null -ne $request) { $request.Dispose() }
    }
}

function Assert-Test {
    param(
        [bool]$Passed,
        [string]$Name,
        [string]$Endpoint,
        [string]$Expected,
        [string]$Actual,
        [int]$HttpStatus
    )

    $script:CurrentOperation = $Name
    $result = if ($Passed) { "PASS" } else { "FAIL" }
    Add-Result $Name $Endpoint $Expected $Actual ([string]$HttpStatus) $result
    if (-not $Passed) {
        Stop-Safely ("Failed prerequisite: " + $Name)
    }
}

function Get-ResponseActual {
    param($Response, [string]$Fallback)
    if ($Response.Status -eq 0) {
        return "request failed (" + $Response.Error + ")"
    }
    if ($Response.Json -and $Response.Json.status) {
        return [string]$Response.Json.status
    }
    return $Fallback
}

function Select-Text {
    param([bool]$Condition, [string]$WhenTrue, [string]$WhenFalse)
    if ($Condition) { return $WhenTrue }
    return $WhenFalse
}

function New-TestActor {
    param(
        [string]$Role,
        [string]$RunId,
        [hashtable]$Profile
    )

    $email = "tomato-e2e-$RunId-$($Role.ToLowerInvariant())@tomato.invalid"
    $password = ([guid]::NewGuid().ToString("N") + "A1!")
    $registration = @{
        email    = $email
        password = $password
        role     = $Role
        name     = "Tomato E2E $Role"
    }
    foreach ($key in $Profile.Keys) {
        $registration[$key] = $Profile[$key]
    }

    $body = ConvertTo-Json -InputObject $registration -Compress -Depth 5
    $response = Invoke-Api "POST" "/api/auth/register" $null $body
    $registerPass = $response.Status -eq 201 -and $response.Json -and
        $response.Json.id -and $response.Json.role -eq $Role -and $response.Json.token
    Assert-Test $registerPass "Register $Role test actor" "POST /api/auth/register" `
        "201 and role $Role" (Get-ResponseActual $response "registration response received") $response.Status

    $loginBody = ConvertTo-Json -InputObject @{ email = $email; password = $password } -Compress
    $login = Invoke-Api "POST" "/api/auth/login" $null $loginBody
    $loginPass = $login.Status -eq 200 -and $login.Json -and
        $login.Json.id -eq $response.Json.id -and $login.Json.role -eq $Role -and $login.Json.token
    Assert-Test $loginPass "Authenticate $Role test actor" "POST /api/auth/login" `
        "200 with matching actor and role" (Get-ResponseActual $login "login response received") $login.Status

    $actor = [pscustomobject]@{
        Id       = [string]$response.Json.id
        Role     = $Role
        Token    = [string]$login.Json.token
        Email    = $email
        Password = $password
    }
    $script:Actors.Add($actor)
    if ($response.Json) { $response.Json.token = $null }
    if ($login.Json) { $login.Json.token = $null }
    $response = $null
    $login = $null
    $body = $null
    $loginBody = $null
    $password = $null
    return $actor
}

function Get-SseSnapshot {
    param([string]$Path, [string]$Token)

    $script:CurrentOperation = "GET $Path (SSE)"
    $request = $null
    $response = $null
    $stream = $null
    $cts = New-Object System.Threading.CancellationTokenSource
    $cts.CancelAfter(10000)
    $buffer = New-Object byte[] 2048
    $builder = New-Object System.Text.StringBuilder
    $status = 0
    $contentType = ""
    $streamText = ""
    $readError = $null

    try {
        $request = New-Object System.Net.Http.HttpRequestMessage(
            [System.Net.Http.HttpMethod]::Get,
            ($BaseUrl.TrimEnd("/") + $Path)
        )
        $request.Headers.Authorization =
            [System.Net.Http.Headers.AuthenticationHeaderValue]::new("Bearer", $Token)
        $response = $script:Http.SendAsync(
            $request,
            [System.Net.Http.HttpCompletionOption]::ResponseHeadersRead
        ).GetAwaiter().GetResult()
        $status = [int]$response.StatusCode
        if ($response.Content.Headers.ContentType) {
            $contentType = [string]$response.Content.Headers.ContentType.MediaType
        }
        if ($status -eq 200 -and $contentType -eq "text/event-stream") {
            $stream = $response.Content.ReadAsStreamAsync().GetAwaiter().GetResult()
            while (-not $cts.IsCancellationRequested) {
                $count = $stream.ReadAsync($buffer, 0, $buffer.Length, $cts.Token).GetAwaiter().GetResult()
                if ($count -le 0) { break }
                [void]$builder.Append([System.Text.Encoding]::UTF8.GetString($buffer, 0, $count))
                $candidate = $builder.ToString()
                if ($candidate -match 'event:\s*snapshot' -and $candidate -match 'data:') {
                    $streamText = $candidate
                    break
                }
            }
        }
    } catch {
        $readError = $_.Exception.GetType().Name
        $streamText = $builder.ToString()
    } finally {
        if ($null -ne $stream) { $stream.Dispose() }
        if ($null -ne $response) { $response.Dispose() }
        if ($null -ne $request) { $request.Dispose() }
        $cts.Dispose()
    }

    return [pscustomobject]@{
        Status      = $status
        ContentType = $contentType
        Text        = $streamText
        Error       = $readError
    }
}

function Get-WebhookSignature {
    param([string]$Timestamp, [string]$RawBody)
    $hmac = [System.Security.Cryptography.HMACSHA256]::new(
        [System.Text.Encoding]::UTF8.GetBytes($script:WebhookSecret)
    )
    try {
        $payload = [System.Text.Encoding]::UTF8.GetBytes($Timestamp + "." + $RawBody)
        $digest = $hmac.ComputeHash($payload)
        return ([System.BitConverter]::ToString($digest) -replace "-", "").ToLowerInvariant()
    } finally {
        $hmac.Dispose()
    }
}

function Add-BlockedDispatchRows {
    Add-Result "Restaurant marks order READY" "POST /api/orders/{id}/status" `
        "200 and dispatch job queued"         "Not sent: READY may offer the order to an existing production rider" "-" "BLOCKED"
    Add-Result "Dispatch offer to test rider" "GET /api/riders/{id}/offers" `
        "Test rider receives nearest eligible offer" "Not attempted; no supported API enumerates all online riders" "-" "BLOCKED"
    Add-Result "Rider offer acceptance / duplicate assignment" `
        "POST /api/riders/{id}/offers/{offerId}/accept" `
        "Test rider assigned once; replay is idempotent" "Not attempted; dispatch isolation is unverified" "-" "BLOCKED"
    Add-Result "Capacity limit" "No capacity-read endpoint" `
        "Capacity=1 prevents a second concurrent assignment" `
        "Not observable safely without another READY order, which could offer to a non-test rider" "-" "BLOCKED"
}

function Add-TrackingTest {
    param([string]$OrderId, [string]$Token, [string]$ExpectedStatus, [string]$ExpectedRiderId)

    $stream = Get-SseSnapshot "/api/orders/$OrderId/track" $Token
    $hasSnapshot = $stream.Text -match 'event:\s*snapshot' -and
        $stream.Text.Contains($OrderId) -and $stream.Text.Contains('"status":"' + $ExpectedStatus + '"')
    if ($ExpectedRiderId) {
        $hasSnapshot = $hasSnapshot -and $stream.Text.Contains($ExpectedRiderId)
    }
    $actual = if ($hasSnapshot) {
        "snapshot received with expected order/status"
    } elseif ($stream.Status -eq 0) {
        "stream read failed (" + $stream.Error + ")"
    } else {
        "no matching snapshot; content-type=" + $stream.ContentType
    }
    Assert-Test ($stream.Status -eq 200 -and $stream.ContentType -eq "text/event-stream" -and $hasSnapshot) `
        "SSE tracking snapshot" "GET /api/orders/{id}/track" `
        ("200 text/event-stream snapshot for " + $ExpectedStatus) $actual $stream.Status
}

try {
    if ($AllowDispatch) {
        $targetUri = $null
        try {
            $targetUri = [Uri]::new($BaseUrl)
        } catch {
            Add-Result "Dispatch isolation guard" "Local preflight" `
                "Valid isolated non-production URL" "Invalid target URL; dispatch not started" "-" "BLOCKED"
            Stop-Safely "Dispatch target could not be verified."
        }
        if ($targetUri.Host -ieq "tomato-live-1-pk1q.onrender.com") {
            Add-Result "Dispatch isolation guard" "Local preflight" `
                "Never dispatch to the deployed production host" `
                "Refused before registration or other API calls" "-" "BLOCKED"
            Stop-Safely "Dispatch is disabled for the deployed production host."
        }
        if (-not $ConfirmIsolatedDispatchEnvironment) {
            Add-Result "Dispatch isolation guard" "Local preflight" `
                "Explicit confirmation of separate test PostgreSQL and Redis" `
                "Confirmation missing; dispatch not started" "-" "BLOCKED"
            Stop-Safely "Isolated dispatch environment was not confirmed."
        }
    }

    try {
        $script:WebhookSecret = Read-WebhookSecret
        Add-Result "Local webhook secret available" ".env: WEBHOOK_SECRET" `
            "Non-empty; value remains private" "Available; value not displayed" "-" "PASS"
    } catch {
        Add-Result "Local webhook secret available" ".env: WEBHOOK_SECRET" `
            "Non-empty; value remains private" "Missing or empty" "-" "FAIL"
        Stop-Safely "Webhook secret is unavailable."
    }

    $health = Invoke-Api "GET" "/actuator/health" $null $null
    $healthOk = $health.Status -eq 200 -and $health.Json -and $health.Json.status -eq "UP"
    Assert-Test $healthOk "Application health" "GET /actuator/health" `
        "HTTP 200 and status UP" (Get-ResponseActual $health "health status unavailable") $health.Status

    foreach ($component in @("db", "redis")) {
        $componentStatus = $null
        if ($health.Json.components -and $health.Json.components.$component) {
            $componentStatus = [string]$health.Json.components.$component.status
        }
        $componentOk = $componentStatus -eq "UP"
        $display = if ($componentStatus) { $componentStatus } else { "component status not exposed" }
        Assert-Test $componentOk "$component health" "GET /actuator/health" `
            "component $component is UP" $display $health.Status
    }

    $docs = Invoke-Api "GET" "/docs" $null $null @{} -IncludeBodyText
    $docsOk = $docs.Status -eq 200 -and $docs.Text -match '(?i)swagger|openapi'
    Assert-Test $docsOk "Swagger documentation" "GET /docs" `
        "HTTP 200 with Swagger UI" (Get-ResponseActual $docs "Swagger UI document received") $docs.Status

    $runId = [guid]::NewGuid().ToString("N")
    $restaurant = New-TestActor "RESTAURANT" $runId @{
        lat = 12.9716
        lng = 77.5946
        prep_minutes = 1
    }
    $customer = New-TestActor "CUSTOMER" $runId @{
        lat = 12.9600
        lng = 77.5850
    }
    $rider = New-TestActor "RIDER" $runId @{
        capacity = 1
    }

    $orderBody = @{
        restaurant_id = $restaurant.Id
        items = @(
            @{ name = "Veg Burger"; quantity = 2; price = 120.00 },
            @{ name = "French Fries"; quantity = 1; price = 80.00 }
        )
        drop = @{ lat = 12.9610; lng = 77.5860 }
    } | ConvertTo-Json -Compress -Depth 8
    $idempotencyKey = "tomato-e2e-" + [guid]::NewGuid().ToString("N")
    $order = Invoke-Api "POST" "/api/orders" $customer.Token $orderBody @{
        "Idempotency-Key" = $idempotencyKey
    }
    $orderId = $null
    if ($order.Json) { $orderId = [string]$order.Json.id }
    $orderCreated = $order.Status -eq 201 -and $order.Json -and $orderId -and
        [decimal]$order.Json.total -eq [decimal]320.00 -and
        $order.Json.status -eq "PLACED"
    Assert-Test $orderCreated "Create order and calculate total" "POST /api/orders" `
        "201; total 320.00; status PLACED" `
        (Select-Text $orderCreated "total 320.00; status PLACED" "order response did not match expected values") `
        $order.Status

    $replayedOrder = Invoke-Api "POST" "/api/orders" $customer.Token $orderBody @{
        "Idempotency-Key" = $idempotencyKey
    }
    $sameOrder = $replayedOrder.Status -eq 201 -and $replayedOrder.Json -and
        $replayedOrder.Json.id -eq $orderId -and [decimal]$replayedOrder.Json.total -eq [decimal]320.00
    Assert-Test $sameOrder "Repeat idempotency key" "POST /api/orders" `
        "201 with same order id; no duplicate" `
        (Select-Text $sameOrder "same order returned" "response did not match original order") `
        $replayedOrder.Status

    $initialRead = Invoke-Api "GET" "/api/orders/$orderId" $customer.Token $null
    $initialReadOk = $initialRead.Status -eq 200 -and $initialRead.Json -and
        $initialRead.Json.id -eq $orderId -and $initialRead.Json.status -eq "PLACED" -and
        $initialRead.Json.payment_status -ne "PAID"
    Assert-Test $initialReadOk "Read new order before payment" "GET /api/orders/{id}" `
        "200; PLACED and unpaid" "order state checked" $initialRead.Status

    $timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds().ToString(
        [System.Globalization.CultureInfo]::InvariantCulture
    )
    $eventId = "evt_e2e_" + [guid]::NewGuid().ToString("N")
    $eventBody = '{"id":"' + $eventId +
        '","type":"payment.succeeded","data":{"order_id":"' + $orderId +
        '","amount":320.00}}'
    $signature = Get-WebhookSignature $timestamp $eventBody
    $webhook = Invoke-Api "POST" "/api/payments/webhook" $null $eventBody @{
        "X-Signature" = "t=$timestamp,v1=$signature"
    }
    $paymentOk = $webhook.Status -eq 200 -and $webhook.Json -and $webhook.Json.status -eq "PAID"
    Assert-Test $paymentOk "Process signed payment webhook" "POST /api/payments/webhook" `
        "200 with PAID" (Get-ResponseActual $webhook "payment outcome unavailable") $webhook.Status

    $replay = Invoke-Api "POST" "/api/payments/webhook" $null $eventBody @{
        "X-Signature" = "t=$timestamp,v1=$signature"
    }
    Assert-Test ($replay.Status -eq 409) "Payment event replay protection" `
        "POST /api/payments/webhook" "409 duplicate event" `
        (Select-Text ($replay.Status -eq 409) "duplicate rejected" "duplicate response unexpected") `
        $replay.Status

    $paidRead = Invoke-Api "GET" "/api/orders/$orderId" $customer.Token $null
    $paidOk = $paidRead.Status -eq 200 -and $paidRead.Json -and
        $paidRead.Json.payment_status -eq "PAID"
    Assert-Test $paidOk "Verify payment persisted" "GET /api/orders/{id}" `
        "200 with payment_status PAID" "payment state checked" $paidRead.Status

    $customerAccept = Invoke-Api "POST" "/api/orders/$orderId/status" $customer.Token `
        '{"status":"ACCEPTED"}'
    Assert-Test ($customerAccept.Status -eq 403) "Reject customer state transition" `
        "POST /api/orders/{id}/status" "403; restaurant role required" `
        (Select-Text ($customerAccept.Status -eq 403) "customer forbidden" "unexpected role authorization result") `
        $customerAccept.Status

    $accepted = Invoke-Api "POST" "/api/orders/$orderId/status" $restaurant.Token `
        '{"status":"ACCEPTED"}'
    $acceptedOk = $accepted.Status -eq 200 -and $accepted.Json -and
        $accepted.Json.status -eq "ACCEPTED" -and $accepted.Json.payment_status -eq "PAID"
    Assert-Test $acceptedOk "Restaurant accepts paid order" "POST /api/orders/{id}/status" `
        "200; status ACCEPTED and paid" "restaurant transition checked" $accepted.Status

    $locationBody = '{"lat":12.9716,"lng":77.5946}'
    $location = Invoke-Api "POST" "/api/riders/$($rider.Id)/location" $rider.Token $locationBody
    $locationOk = $location.Status -eq 200 -and $location.Json -and
        $location.Json.online -eq $true
    Assert-Test $locationOk "Update test rider location" "POST /api/riders/{id}/location" `
        "200 and online=true" (Select-Text $locationOk "test rider online" "location update failed") `
        $location.Status

    if (-not $AllowDispatch) {
        Add-BlockedDispatchRows
        Add-TrackingTest $orderId $customer.Token "ACCEPTED" $null
    } else {
        Write-Output "WARNING: dispatch enabled; READY may create an offer for any online eligible rider."
        $ready = Invoke-Api "POST" "/api/orders/$orderId/status" $restaurant.Token '{"status":"READY"}'
        $readyOk = $ready.Status -eq 200 -and $ready.Json -and $ready.Json.status -eq "READY"
        Assert-Test $readyOk "Restaurant marks order READY" "POST /api/orders/{id}/status" `
            "200; status READY" "restaurant transition checked" $ready.Status

        $offer = $null
        $offerListStatus = 0
        $offerListShapeValid = $false
        $offerListActual = "No response received"
        for ($attempt = 0; $attempt -lt 35 -and -not $offer; $attempt++) {
            if ($attempt -gt 0 -and $attempt % 5 -eq 0) {
                [void](Invoke-Api "POST" "/api/riders/$($rider.Id)/location" $rider.Token $locationBody)
            }
            Start-Sleep -Seconds 1
            $offers = Invoke-Api "GET" "/api/riders/$($rider.Id)/offers" $rider.Token $null
            $offerListStatus = $offers.Status
            if ($offers.Status -ne 200 -or -not $offers.Json -or
                $offers.Json.PSObject.Properties.Name -notcontains "offers" -or
                $offers.Json.offers -isnot [array]) {
                $offerListActual = "HTTP response or offers array shape was invalid"
                break
            }

            $offerListShapeValid = $true
            $matchingOffers = @()
            foreach ($candidate in $offers.Json.offers) {
                $properties = @($candidate.PSObject.Properties.Name)
                $validIds = $properties -contains "offer_id" -and
                    $properties -contains "order_id" -and
                    [string]$candidate.offer_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$' -and
                    [string]$candidate.order_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$'
                if (-not $validIds) {
                    $offerListShapeValid = $false
                    $offerListActual = "Offer entry missing valid offer_id/order_id UUIDs"
                    break
                }
                if ([string]$candidate.order_id -ieq $orderId) {
                    $matchingOffers += $candidate
                }
            }
            if (-not $offerListShapeValid) { break }
            if ($matchingOffers.Count -gt 1) {
                $offerListShapeValid = $false
                $offerListActual = "More than one open offer matched the test order"
                break
            }
            if ($matchingOffers.Count -eq 1) {
                $offer = $matchingOffers[0]
            }
            $offerListActual = if ($offer) { "One matching offer with valid UUIDs" } else { "No matching offer yet" }
        }
        Assert-Test ($offerListStatus -eq 200 -and $offerListShapeValid) `
            "Validate dispatch offer-list response" "GET /api/riders/{id}/offers" `
            "200 with offers array and valid UUID identifiers" $offerListActual $offerListStatus

        $offerFound = $null -ne $offer
        Add-Result "Dispatch offers order to test rider" "GET /api/riders/{id}/offers" `
            "Test rider receives this READY order" `
            (Select-Text $offerFound "matching offer received" "no matching offer observed") `
            ([string]$offerListStatus) (Select-Text $offerFound "PASS" "FAIL")
        if (-not $offerFound) { Stop-Safely "Dispatch did not offer to the test rider." }

        $acceptPath = "/api/riders/$($rider.Id)/offers/$($offer.offer_id)/accept"
        $acceptedOffer = Invoke-Api "POST" $acceptPath $rider.Token "{}"
        $acceptShapeValid = $acceptedOffer.Status -eq 200 -and $acceptedOffer.Json -and
            $acceptedOffer.Json.offer_id -ieq [string]$offer.offer_id -and
            $acceptedOffer.Json.order_id -ieq $orderId
        Assert-Test $acceptShapeValid "Accept dispatch offer" `
            "POST /api/riders/{id}/offers/{offerId}/accept" "200" `
            (Select-Text $acceptShapeValid "matching offer/order IDs returned" "HTTP or response IDs did not match") `
            $acceptedOffer.Status

        $acceptReplay = Invoke-Api "POST" $acceptPath $rider.Token "{}"
        $replayShapeValid = $acceptReplay.Status -eq 200 -and $acceptReplay.Json -and
            $acceptReplay.Json.offer_id -ieq [string]$offer.offer_id -and
            $acceptReplay.Json.order_id -ieq $orderId
        Assert-Test $replayShapeValid "Replay offer acceptance" `
            "POST /api/riders/{id}/offers/{offerId}/accept" "200; no second assignment" `
            (Select-Text $replayShapeValid "same offer/order IDs returned" "HTTP or response IDs did not match") `
            $acceptReplay.Status

        $assignedOrder = Invoke-Api "GET" "/api/orders/$orderId" $customer.Token $null
        $assignedOk = $assignedOrder.Status -eq 200 -and $assignedOrder.Json -and
            $assignedOrder.Json.status -eq "READY" -and $assignedOrder.Json.rider_id -eq $rider.Id
        Assert-Test $assignedOk "Verify single rider assignment" "GET /api/orders/{id}" `
            "200; READY and assigned to test rider only" `
            (Select-Text $assignedOk "test rider remains the sole assigned rider" "assigned order did not match test rider") `
            $assignedOrder.Status

        $secondRider = New-TestActor "RIDER" ($runId + "-second") @{
            capacity = 1
        }
        $secondLocationBody = '{"lat":12.9730,"lng":77.5946}'
        $secondLocation = Invoke-Api "POST" "/api/riders/$($secondRider.Id)/location" `
            $secondRider.Token $secondLocationBody
        $secondLocationOk = $secondLocation.Status -eq 200 -and $secondLocation.Json -and
            $secondLocation.Json.online -eq $true
        Assert-Test $secondLocationOk "Update second test rider location" `
            "POST /api/riders/{id}/location" "200 and online=true" `
            (Select-Text $secondLocationOk "second test rider online" "location update failed") `
            $secondLocation.Status

        $secondIdempotencyKey = "tomato-e2e-" + [guid]::NewGuid().ToString("N")
        $secondOrder = Invoke-Api "POST" "/api/orders" $customer.Token $orderBody @{
            "Idempotency-Key" = $secondIdempotencyKey
        }
        $secondOrderId = $null
        if ($secondOrder.Json) { $secondOrderId = [string]$secondOrder.Json.id }
        $secondOrderCreated = $secondOrder.Status -eq 201 -and $secondOrder.Json -and
            $secondOrderId -and [decimal]$secondOrder.Json.total -eq [decimal]320.00 -and
            $secondOrder.Json.status -eq "PLACED"
        Assert-Test $secondOrderCreated "Create capacity-test order" "POST /api/orders" `
            "201; total 320.00; status PLACED" `
            (Select-Text $secondOrderCreated "total 320.00; status PLACED" "order response did not match expected values") `
            $secondOrder.Status

        $secondTimestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds().ToString(
            [System.Globalization.CultureInfo]::InvariantCulture
        )
        $secondEventId = "evt_e2e_" + [guid]::NewGuid().ToString("N")
        $secondEventBody = '{"id":"' + $secondEventId +
            '","type":"payment.succeeded","data":{"order_id":"' + $secondOrderId +
            '","amount":320.00}}'
        $secondSignature = Get-WebhookSignature $secondTimestamp $secondEventBody
        $secondWebhook = Invoke-Api "POST" "/api/payments/webhook" $null $secondEventBody @{
            "X-Signature" = "t=$secondTimestamp,v1=$secondSignature"
        }
        $secondPaymentOk = $secondWebhook.Status -eq 200 -and $secondWebhook.Json -and
            $secondWebhook.Json.status -eq "PAID"
        Assert-Test $secondPaymentOk "Pay capacity-test order" "POST /api/payments/webhook" `
            "200 with PAID" (Get-ResponseActual $secondWebhook "payment outcome unavailable") `
            $secondWebhook.Status

        $secondAccepted = Invoke-Api "POST" "/api/orders/$secondOrderId/status" $restaurant.Token `
            '{"status":"ACCEPTED"}'
        $secondAcceptedOk = $secondAccepted.Status -eq 200 -and $secondAccepted.Json -and
            $secondAccepted.Json.status -eq "ACCEPTED" -and $secondAccepted.Json.payment_status -eq "PAID"
        Assert-Test $secondAcceptedOk "Restaurant accepts capacity-test order" `
            "POST /api/orders/{id}/status" "200; status ACCEPTED and paid" `
            "restaurant transition checked" $secondAccepted.Status

        $secondReady = Invoke-Api "POST" "/api/orders/$secondOrderId/status" $restaurant.Token `
            '{"status":"READY"}'
        $secondReadyOk = $secondReady.Status -eq 200 -and $secondReady.Json -and
            $secondReady.Json.status -eq "READY"
        Assert-Test $secondReadyOk "Mark capacity-test order READY" "POST /api/orders/{id}/status" `
            "200; status READY" "restaurant transition checked" $secondReady.Status

        $capacityOffer = $null
        $firstRiderOfferedSecondOrder = $false
        $capacityOffersStatus = 0
        $capacityOffersShapeValid = $false
        $capacityOffersActual = "No response received"
        for ($attempt = 0; $attempt -lt 40 -and -not $capacityOffer; $attempt++) {
            if ($attempt -gt 0 -and $attempt % 5 -eq 0) {
                [void](Invoke-Api "POST" "/api/riders/$($rider.Id)/location" $rider.Token $locationBody)
                [void](Invoke-Api "POST" "/api/riders/$($secondRider.Id)/location" `
                    $secondRider.Token $secondLocationBody)
            }
            Start-Sleep -Seconds 1
            $firstRiderOffers = Invoke-Api "GET" "/api/riders/$($rider.Id)/offers" $rider.Token $null
            $secondRiderOffers = Invoke-Api "GET" "/api/riders/$($secondRider.Id)/offers" `
                $secondRider.Token $null
            $capacityOffersStatus = $secondRiderOffers.Status
            if ($firstRiderOffers.Status -ne 200 -or -not $firstRiderOffers.Json -or
                $firstRiderOffers.Json.PSObject.Properties.Name -notcontains "offers" -or
                $firstRiderOffers.Json.offers -isnot [array] -or
                $secondRiderOffers.Status -ne 200 -or -not $secondRiderOffers.Json -or
                $secondRiderOffers.Json.PSObject.Properties.Name -notcontains "offers" -or
                $secondRiderOffers.Json.offers -isnot [array]) {
                $capacityOffersActual = "HTTP response or offers array shape was invalid"
                break
            }

            $capacityOffersShapeValid = $true
            $secondMatchingOffers = @()
            foreach ($candidate in $firstRiderOffers.Json.offers) {
                $properties = @($candidate.PSObject.Properties.Name)
                $validIds = $properties -contains "offer_id" -and
                    $properties -contains "order_id" -and
                    [string]$candidate.offer_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$' -and
                    [string]$candidate.order_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$'
                if (-not $validIds) {
                    $capacityOffersShapeValid = $false
                    $capacityOffersActual = "First rider offer entry missing valid offer_id/order_id UUIDs"
                    break
                }
                if ([string]$candidate.order_id -ieq $secondOrderId) {
                    $firstRiderOfferedSecondOrder = $true
                }
            }
            if (-not $capacityOffersShapeValid) { break }
            foreach ($candidate in $secondRiderOffers.Json.offers) {
                $properties = @($candidate.PSObject.Properties.Name)
                $validIds = $properties -contains "offer_id" -and
                    $properties -contains "order_id" -and
                    [string]$candidate.offer_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$' -and
                    [string]$candidate.order_id -match '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$'
                if (-not $validIds) {
                    $capacityOffersShapeValid = $false
                    $capacityOffersActual = "Second rider offer entry missing valid offer_id/order_id UUIDs"
                    break
                }
                if ([string]$candidate.order_id -ieq $secondOrderId) {
                    $secondMatchingOffers += $candidate
                }
            }
            if (-not $capacityOffersShapeValid) { break }
            if ($secondMatchingOffers.Count -gt 1) {
                $capacityOffersShapeValid = $false
                $capacityOffersActual = "More than one open offer matched the capacity-test order"
                break
            }
            if ($secondMatchingOffers.Count -eq 1) {
                $capacityOffer = $secondMatchingOffers[0]
            }
            $capacityOffersActual = if ($capacityOffer) {
                "Second rider received the order offer"
            } elseif ($firstRiderOfferedSecondOrder) {
                "First rider received the order offer; second rider has not"
            } else {
                "No matching offer observed yet"
            }
        }
        $capacityPassed = $capacityOffersStatus -eq 200 -and $capacityOffersShapeValid -and
            $null -ne $capacityOffer -and -not $firstRiderOfferedSecondOrder
        if ($capacityPassed) {
            $capacityOffersActual = "Second rider received the offer; first rider received none"
        } elseif ($firstRiderOfferedSecondOrder) {
            $capacityOffersActual = "First rider received an offer despite capacity being full"
        } elseif (-not $capacityOffer) {
            $capacityOffersActual = "No offer observed for the second rider"
        }
        Add-Result "Capacity limit" "GET /api/riders/{id}/offers" `
            "Second rider receives the order offer; full first rider receives none" `
            $capacityOffersActual ([string]$capacityOffersStatus) `
            (Select-Text $capacityPassed "PASS" "FAIL")
        if (-not $capacityPassed) { Stop-Safely "Rider capacity limit was not respected." }
        Add-TrackingTest $orderId $customer.Token "READY" $rider.Id
    }
} catch {
    if (-not $script:StopReason) {
        $errorType = $_.Exception.GetType().Name
        $operation = if ($script:CurrentOperation) { $script:CurrentOperation } else { "startup" }
        $script:StopReason = "Unexpected $errorType while executing $operation."
        $script:CriticalFailure = $true
    }
} finally {
    foreach ($actor in $script:Actors) {
        $actor.Token = $null
        $actor.Password = $null
    }
    $script:Actors.Clear()
    $restaurant = $null
    $customer = $null
    $rider = $null
    $secondRider = $null
    $script:WebhookSecret = $null
    $signature = $null
    if ($null -ne $script:Http) { $script:Http.Dispose() }
}

if ($script:StopReason) {
    Write-Output ("STOPPED: " + $script:StopReason)
}
Write-Output ""
$script:Results | Format-Table -Wrap -AutoSize | Out-String -Width 240 | Write-Output
$passed = @($script:Results | Where-Object { $_.Result -eq "PASS" }).Count
$failed = @($script:Results | Where-Object { $_.Result -eq "FAIL" }).Count
$blocked = @($script:Results | Where-Object { $_.Result -eq "BLOCKED" }).Count
Write-Output "Summary: $passed PASS, $failed FAIL, $blocked BLOCKED"

if ($script:CriticalFailure -or $failed -gt 0 -or $blocked -gt 0) {
    exit 1
}
exit 0
