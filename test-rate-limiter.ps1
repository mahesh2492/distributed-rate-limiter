$nodes = @(
    "http://localhost:8081/api/v1/resource",
    "http://localhost:8082/api/v1/resource",
    "http://localhost:8083/api/v1/resource"
)

Write-Host "--- Burst test (6 requests across 3 nodes; limit = 5) ---"
for ($i = 1; $i -le 6; $i++) {
    $url = $nodes[($i - 1) % $nodes.Count]
    try {
        $resp = Invoke-WebRequest -Uri $url -Method Get -UseBasicParsing
        Write-Host ("Req {0} -> {1} | Status: {2} | Remaining: {3}" -f `
            $i, $url, $resp.StatusCode, $resp.Headers["X-RateLimit-Remaining"])
    } catch {
        $resp = $_.Exception.Response
        $status = [int]$resp.StatusCode
        $retryAfter = $resp.Headers["Retry-After"]
        Write-Host ("Req {0} -> {1} | Status: {2} | Retry-After: {3}s" -f `
            $i, $url, $status, $retryAfter)
    }
}

Write-Host "`nWaiting 2.1s for 1 token refill (0.5 tokens/sec)..."
Start-Sleep -Milliseconds 2100

$refillResp = Invoke-WebRequest -Uri $nodes[2] -Method Get -UseBasicParsing
Write-Host ("After refill -> {0} | Status: {1} | Remaining: {2}" -f `
    $nodes[2], $refillResp.StatusCode, $refillResp.Headers["X-RateLimit-Remaining"])