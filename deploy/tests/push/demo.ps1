param([ValidateSet('Alert','Status','Stop')][string]$Action='Status')
$ErrorActionPreference='Stop'
$repo=(Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$stateFile=Join-Path $repo 'target/web-push/demo-location.json'
if (-not (Test-Path -LiteralPath $stateFile)) { throw 'This checkout has no prepared Web Push demo.' }
$demo=Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
$root=[IO.Path]::GetFullPath($demo.root)
$temporaryRoot=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')+'\'
if ($demo.project -ne 'sc07b-demo' -or -not $root.StartsWith($temporaryRoot,[StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($root) -notlike 'smartcare07b-demo-*') { throw 'Unexpected demo state; refusing Docker operations.' }
$values=@{}
foreach ($line in [IO.File]::ReadAllLines((Join-Path $root 'smartcare.env'))) {
  if ($line -match '^([A-Z_]+)=(.*)$') { $values[$matches[1]]=$matches[2] }
}
if ($Action -eq 'Stop') {
  & docker compose -p sc07b-demo --env-file (Join-Path $repo 'deploy/versions.env') --env-file (Join-Path $root 'smartcare.env') -f (Join-Path $repo 'deploy/docker-compose.yml') -f (Join-Path $root 'local.yml') down --remove-orphans
  if ($LASTEXITCODE -ne 0) { throw 'Demo stop failed' }
  return
}
function Read-DemoMongo([string]$Script) {
  $output=& docker exec sc07b-demo-mongodb mongosh --quiet -u $values.MONGO_ROOT_USERNAME -p $values.MONGO_ROOT_PASSWORD --authenticationDatabase admin smartcare --eval $Script
  if ($LASTEXITCODE -ne 0) { throw 'Disposable demo database query failed' }
  return ($output -join "`n")
}
if ($Action -eq 'Status') {
  & docker compose -p sc07b-demo --env-file (Join-Path $repo 'deploy/versions.env') --env-file (Join-Path $root 'smartcare.env') -f (Join-Path $repo 'deploy/docker-compose.yml') -f (Join-Path $root 'local.yml') ps
  Read-DemoMongo "print(JSON.stringify({alerts:db.alerts.countDocuments(),subscriptions:db.push_subscriptions.countDocuments(),successfulSubscriptions:db.push_subscriptions.countDocuments({lastSuccessAt:{`$ne:null}})}))"
  return
}
# Every invocation is a new episode: a new boot UUID, never a replayed event.
Invoke-RestMethod -Uri ($demo.origin+'/smartcare/api/health/database') -TimeoutSec 10 | Out-Null
$boot=[guid]::NewGuid().ToString()
$start=[DateTimeOffset]::UtcNow.AddSeconds(-60)
$alert=$null
for ($sequence=1; $sequence -le 40; $sequence++) {
  $payload=[ordered]@{schemaVersion=1;deviceId='sc-push-demo-001';bootId=$boot;sequence=$sequence;acquiredAtUtc=$start.AddSeconds($sequence).ToString('o');heartRate=75;spo2=93;quality='good';reason=$null;clockStatus='synced';source='simulated'} | ConvertTo-Json -Compress
  $payload | & docker exec -i -e ('DEVICE_PASSWORD='+$values.DEMO_DEVICE_PASSWORD) sc07b-demo-mosquitto sh -c 'exec mosquitto_pub -h 127.0.0.1 -u sc-push-demo-001 -P "$DEVICE_PASSWORD" -t smartcare/v1/raw/sc-push-demo-001 -q 1 -s'
  if ($LASTEXITCODE -ne 0) { throw 'Demo raw MQTT publication failed' }
  $result=Read-DemoMongo "const a=db.alerts.find({deviceId:'sc-push-demo-001',bootId:'$boot',source:'rule-detector'}).toArray();if(a.length>1)quit(1);print(JSON.stringify(a.length?{alertId:a[0]._id}:null));"
  $alert=$result | ConvertFrom-Json
  if ($alert) { break }
  Start-Sleep -Milliseconds 500
}
if (-not $alert) { throw 'The real detector did not create a fresh confirmed alert.' }
Write-Output ('Created ONE fresh detector alert: '+$alert.alertId)
Write-Output 'Enabled eligible browsers should receive the generic notification. UI delivery requires your observation.'
