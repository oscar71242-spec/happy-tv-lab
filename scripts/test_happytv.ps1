# 用拋棄式金鑰在雲端 Windows 完整演練 happytv.ps1，包括故意弄錯的情況。每個反例都要因為預期的理由被拒絕，才算通過。
param([string]$Tested, [string]$Next)
$ErrorActionPreference = "Stop"
$tool = "$PSScriptRoot\happytv.ps1"
$root = Join-Path $PWD "lab"; $out = Join-Path $PWD "signed"
New-Item -ItemType Directory $root, $out | Out-Null
$good = Join-Path $PWD "good.txt"; $bad = Join-Path $PWD "bad.txt"
Set-Content $good "rehearsal-only-123" -Encoding Ascii
Set-Content $bad "wrong-password-000" -Encoding Ascii
$script:count = 0

function Rejects([string]$label, [string]$reason, [scriptblock]$action) {
    $failed = $false; $why = ""
    try { & $action | Out-Host } catch { $failed = $true; $why = $_.Exception.Message; Write-Host "   -> $($_.Exception.Message)" }
    if (-not $failed) { throw "NOT REJECTED: $label" }
    if ($why -notlike "*$reason*") { throw "WRONG REASON for ${label}: $why" }
    $left = @(Get-ChildItem $out -Force | ForEach-Object Name | Where-Object { $_ -notin "update-1", "update-2" })
    if ($left.Count) { throw "LEFTOVER after ${label}: $left" }
    $script:count++
    Write-Host "PASS rejected: $label"
}
function Need([string]$label, $ok) { if (-not $ok) { throw "FAIL $label" }; $script:count++; Write-Host "PASS $label" }
function Code([string]$dir) {
    $r = Get-Content "$dir\report.txt" -Encoding UTF8
    $v = foreach ($k in "commit", "run", "attempt", "apk-sha256") { ($r | Where-Object { $_ -clike "${k}: *" }).Substring($k.Length + 2) }
    $v -join "/"
}
function Pack([string]$dir, [string]$zip) { Compress-Archive -Path "$dir\*" -DestinationPath $zip; $zip }
function Sign([string]$zip, [string]$code, [string]$name, [string]$pass = $good) {
    & $tool sign -File $zip -Approved $code -OutDir "$out\$name" -RehearsalRoot $root -RehearsalInput $pass
}

# tools
Rejects "wrong download" "與核對過的官方版本不同" { & $tool tools -RehearsalRoot $root -RehearsalUrl "https://github.com/adoptium/temurin17-binaries/raw/main/README.md" }
Need "nothing kept after wrong download" (-not @(Get-ChildItem "$root\HappyTV-Tools" -Force).Count)
Rejects "sign without key" "HappyTV-Key" { Sign "x.zip" "x" "none" }
& $tool tools -RehearsalRoot $root
& $tool tools -RehearsalRoot $root
Need "two verified tools" (@(Get-ChildItem "$root\HappyTV-Tools").Count -eq 2)

# key
$env:OneDrive = $root
Rejects "synced folder" "會同步到雲端" { & $tool key -RehearsalRoot $root -RehearsalInput $good }
$env:OneDrive = ""
$short = Join-Path $PWD "short.txt"; Set-Content $short "short" -Encoding Ascii
Rejects "short password" "至少 12 個字" { & $tool key -RehearsalRoot $root -RehearsalInput $short }
& $tool key -RehearsalRoot $root -RehearsalInput $good
Need "key not left in certificate store" (-not @(Get-ChildItem Cert:\CurrentUser\My | Where-Object Subject -eq "CN=Happy TV").Count)
$before = (Get-FileHash "$root\HappyTV-Key\happytv.pfx").Hash
Rejects "second key" "已經有檔案" { & $tool key -RehearsalRoot $root -RehearsalInput $good }
Need "key unchanged" ((Get-FileHash "$root\HappyTV-Key\happytv.pfx").Hash -eq $before)

# backup
Copy-Item "$root\HappyTV-Key\happytv.pfx" backup.pfx
& $tool check-backup -File backup.pfx -RehearsalRoot $root -RehearsalInput $good
Rejects "backup with wrong password" "打不開" { & $tool check-backup -File backup.pfx -RehearsalRoot $root -RehearsalInput $bad }
Rejects "original is not a backup" "不是備份" { & $tool check-backup -File "$root\HappyTV-Key\happytv.pfx" -RehearsalRoot $root -RehearsalInput $good }
$b = [IO.File]::ReadAllBytes("$PWD\backup.pfx"); $b[500] = $b[500] -bxor 1; [IO.File]::WriteAllBytes("$PWD\broken.pfx", $b)
Rejects "damaged backup" "內容和金鑰不同" { & $tool check-backup -File broken.pfx -RehearsalRoot $root -RehearsalInput $good }

# sign: the good case comes first, otherwise the rejected cases prove nothing
$zip1 = Pack $Tested "$PWD\one.zip"; $zip2 = Pack $Next "$PWD\two.zip"
$code1 = Code $Tested; $code2 = Code $Next
Sign $zip1 $code1 "update-1"
Sign $zip2 $code2 "update-2"
Rejects "wrong password" "簽章失敗" { Sign $zip1 $code1 "a" $bad }
Rejects "malformed code" "格式不對" { Sign $zip1 "abc" "a" }
Rejects "other apk" "不是同一個檔案" { Sign $zip1 $code2 "a" }
$p = $code1.Split("/")
Rejects "other commit" "（commit）" { Sign $zip1 (("0" * 40), $p[1], $p[2], $p[3] -join "/") "a" }
Rejects "other run" "（run）" { Sign $zip1 ($p[0], "1", $p[2], $p[3] -join "/") "a" }
Rejects "other attempt" "（attempt）" { Sign $zip1 ($p[0], $p[1], "99", $p[3] -join "/") "a" }
Copy-Item $Tested extra -Recurse; Set-Content extra\more.txt x
Rejects "extra file" "檔案內容不對" { Sign (Pack "$PWD\extra" "$PWD\extra.zip") $code1 "a" }
Copy-Item $Tested changed -Recurse
$b = [IO.File]::ReadAllBytes("$PWD\changed\tv.apk"); $i = [int]($b.Length / 2); $b[$i] = $b[$i] -bxor 1; [IO.File]::WriteAllBytes("$PWD\changed\tv.apk", $b)
Rejects "changed apk" "不是同一個檔案" { Sign (Pack "$PWD\changed" "$PWD\changed.zip") $code1 "a" }
$sha = (Get-FileHash changed\tv.apk).Hash.ToLower()
(Get-Content changed\report.txt -Encoding UTF8) -replace "^apk-sha256: .*", "apk-sha256: $sha" | Set-Content changed\report.txt -Encoding UTF8
Rejects "changed apk with matching report" "簽章驗證沒有通過" { Sign (Pack "$PWD\changed" "$PWD\changed2.zip") ($p[0], $p[1], $p[2], $sha -join "/") "a" }
$jre = "$root\HappyTV-Tools\jre.zip"
$b = [IO.File]::ReadAllBytes($jre); $b[1000] = $b[1000] -bxor 1; Move-Item $jre jre-ok.zip; [IO.File]::WriteAllBytes($jre, $b)
Rejects "changed tool" "與核對過的官方版本不同" { Sign $zip1 $code1 "a" }
Rejects "changed tool is not accepted by tools" "與核對過的官方版本不同" { & $tool tools -RehearsalRoot $root }
Remove-Item $jre; Move-Item jre-ok.zip $jre
$pf = "$root\HappyTV-Key\fingerprint.txt"; $print = [IO.File]::ReadAllText($pf)
[IO.File]::WriteAllText($pf, "0" * 64)
Rejects "other fingerprint" "不是預期的固定金鑰" { Sign $zip1 $code1 "a" }
[IO.File]::WriteAllText($pf, $print)
icacls "$root\HappyTV-Key" /grant "*S-1-5-32-545:(OI)(CI)R" | Out-Null
Rejects "key folder readable by others" "權限不是只有" { Sign $zip1 $code1 "a" }
icacls "$root\HappyTV-Key" /remove "*S-1-5-32-545" | Out-Null

# existing output
$h = (Get-FileHash "$out\update-1\tv.apk").Hash
Rejects "existing output" "已經存在" { Sign $zip1 $code1 "update-1" }
Need "existing output unchanged" ((Get-FileHash "$out\update-1\tv.apk").Hash -eq $h -and @(Get-ChildItem "$out\update-1").Count -eq 2)
Rejects "already signed with the fixed key" "不應該使用固定金鑰" {
    Copy-Item "$out\update-1" again -Recurse; Copy-Item "$Tested\manifest.txt" again
    (Get-Content again\report.txt -Encoding UTF8) | Where-Object { $_ -notlike "tested-*" } | Set-Content again\report.txt -Encoding UTF8
    Sign (Pack "$PWD\again" "$PWD\again.zip") (Code "$PWD\again") "a"
}
Rejects "rehearsal switch on the real location" "不能用在正式位置" { & $tool key -RehearsalInput $good }
Rejects "rehearsal root equal to the real location" "不能使用正式位置" { & $tool key -RehearsalRoot $env:LOCALAPPDATA -RehearsalInput $good }
Copy-Item "$root\HappyTV-Key\fingerprint.txt" "$out\fingerprint.txt"
$mb = [math]::Round(((Get-ChildItem "$root\HappyTV-Tools" | Measure-Object Length -Sum).Sum) / 1MB)
Write-Host "PASS total $script:count checks; downloaded tools use $mb MB"
