# 抓取现有新闻源,生成 App 内置的离线种子数据 assets/seed_news.json
$ErrorActionPreference = 'SilentlyContinue'
$ProgressPreference = 'SilentlyContinue'
$ua = 'Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122 Mobile Safari/537.36'

# t: 1=RSS, 2=新浪JSON; p: 抓取页数
$feeds = @(
  @{ n='人民网·时政'; u='https://www.people.com.cn/rss/politics.xml'; t=1; p=1 },
  @{ n='人民网·财经'; u='https://www.people.com.cn/rss/finance.xml'; t=1; p=1 },
  @{ n='人民网·国际'; u='https://www.people.com.cn/rss/world.xml'; t=1; p=1 },
  @{ n='中新网·财经'; u='https://www.chinanews.com.cn/rss/finance.xml'; t=1; p=1 },
  @{ n='中新网·国际'; u='https://www.chinanews.com.cn/rss/world.xml'; t=1; p=1 },
  @{ n='新浪财经';   u='https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2516&num=50'; t=2; p=3 },
  @{ n='新浪证券';   u='https://feed.mix.sina.com.cn/api/roll/get?pageid=153&lid=2517&num=50'; t=2; p=3 }
)

function Clean([string]$s) {
  if (-not $s) { return '' }
  $x = $s -replace '<[^>]+>', ' '
  $x = $x -replace '&nbsp;', ' ' -replace '&amp;', '&' -replace '&quot;', '"' -replace '&lt;', '<' -replace '&gt;', '>' -replace '&#39;', "'"
  $x = $x -replace '\s+', ' '
  if ($x.Length -gt 300) { $x = $x.Substring(0, 300) + '…' }
  return $x.Trim()
}

$items = New-Object System.Collections.ArrayList

foreach ($f in $feeds) {
  $cnt = 0
  for ($page = 1; $page -le $f.p; $page++) {
    $u = $f.u
    if ($f.p -gt 1 -and $page -gt 1) { $u = "$u&page=$page" }
    try {
      $raw = (Invoke-WebRequest -Uri $u -TimeoutSec 20 -UserAgent $ua).Content
      if ($f.t -eq 1) {
        $xml = [xml]$raw
        foreach ($i in $xml.rss.channel.item) {
          $d = 0L
          try { $d = ([datetime]::Parse($i.pubDate)).ToUniversalTime().Subtract([datetime]'1970-01-01').TotalMilliseconds } catch { $d = 0 }
          [void]$items.Add([pscustomobject]@{ t = (Clean $i.title); u = "$($i.link)".Trim(); s = $f.n; m = (Clean $i.description); d = [long]$d })
          $cnt++
        }
      } else {
        $j = $raw | ConvertFrom-Json
        foreach ($i in $j.result.data) {
          $s = ''
          if ($i.media_name) { $s = $i.media_name } else { $s = $f.n }
          $d = 0L
          try { $d = [long]$i.ctime * 1000 } catch { $d = 0 }
          [void]$items.Add([pscustomobject]@{ t = (Clean $i.title); u = "$($i.url)"; s = $s; m = (Clean $i.intro); d = [long]$d })
          $cnt++
        }
      }
    } catch { }
  }
  Write-Host ("{0}: {1} 条" -f $f.n, $cnt)
}

# 去重(按标题)、按时间倒序、只留最近 45 天、最多 400 条
$now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$seen = @{}
$clean = New-Object System.Collections.ArrayList
foreach ($it in ($items | Sort-Object -Property d -Descending)) {
  if (-not $it.t -or $it.t.Length -lt 6) { continue }
  if ($it.d -lt ($now - 45 * 86400000)) { continue }
  $k = ($it.t -replace '[^\p{L}\p{Nd}]', '').ToLower()
  if ($seen.ContainsKey($k)) { continue }
  $seen[$k] = 1
  [void]$clean.Add($it)
  if ($clean.Count -ge 400) { break }
}

$json = ConvertTo-Json -InputObject @($clean) -Depth 4 -Compress
$dir = 'C:\Android\project\NewsRadar\app\src\main\assets'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$enc = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText("$dir\seed_news.json", $json, $enc)
Write-Host ("写入 {0} 条, 文件 {1} KB" -f $clean.Count, [math]::Round((Get-Item "$dir\seed_news.json").Length/1KB, 1))
$oldest = ($clean | Measure-Object d -Minimum).Minimum
Write-Host ('时间范围: ' + ([datetime]'1970-01-01').AddMilliseconds($oldest).ToLocalTime() + ' ~ 现在')
