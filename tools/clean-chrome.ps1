$procs = Get-CimInstance Win32_Process -Filter "Name='chrome.exe'"
$mine = $procs | Where-Object { $_.CommandLine -like '*chrome-profile*' }
Write-Output ("匹配 chrome-profile 的进程: " + $mine.Count)
foreach ($p in $mine) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
