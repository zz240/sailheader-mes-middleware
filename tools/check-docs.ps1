# 文档检查：死链、孤儿、ADR 编号与索引。
#
# 用法（仓库根）：pwsh -File tools/check-docs.ps1
# 退出码 1 表示有问题；CI 里跑同一个命令。
#
# 只查四件能机器判的事，不查文风：
#   1. 相对链接必须指向存在的文件（指向目录也算错——目录没有内容，读者落不到东西上）
#   2. docs/ 下每一份 .md 都必须能从 README / docs/README / AGENTS 走到
#   3. ADR 引用必须写 ADR-00NN，不许写 adr/00NN 或 docs/adr/00NN
#   4. docs/adr/ 下每一份都要出现在 docs/adr/README.md 的索引里

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$problems = New-Object System.Collections.Generic.List[string]

function Add-Problem([string]$file, [int]$line, [string]$msg) {
    $where = if ($line -gt 0) { "$file`:$line" } else { $file }
    $problems.Add("$where  $msg")
}

$mdFiles = @(git ls-files --cached --others --exclude-standard '*.md' | Where-Object { $_ -notmatch 'node_modules' })
if ($mdFiles.Count -eq 0) { Write-Host '没有找到 .md 文件，检查是否在仓库根运行。'; exit 1 }

$set = @{}
foreach ($f in $mdFiles) { $set[$f] = $true }

# ---------- 1. 相对链接 ----------
$linkRe = [regex]'\[[^\]]*\]\(([^)\s]+)\)'
$edges = @{}   # 文件 -> 它链到的文件
foreach ($f in $mdFiles) {
    $dir = Split-Path -Parent $f
    if ([string]::IsNullOrEmpty($dir)) { $dir = '.' }
    $lines = [IO.File]::ReadAllText((Join-Path $root $f)) -split "`n"
    for ($i = 0; $i -lt $lines.Count; $i++) {
        foreach ($m in $linkRe.Matches($lines[$i])) {
            $t = $m.Groups[1].Value.Trim()
            if ($t -match '^(https?:|mailto:|tel:|#)') { continue }
            $t = ($t -split '#')[0]
            if (-not $t) { continue }
            $candidate = if ($t.StartsWith('/')) { $t.TrimStart('/') } else { Join-Path $dir $t }
            $full = [IO.Path]::GetFullPath((Join-Path $root $candidate))
            if (Test-Path -LiteralPath $full -PathType Leaf) {
                $rel = [IO.Path]::GetFullPath((Join-Path $root $candidate)).Substring($root.Length).TrimStart('\', '/').Replace('\', '/')
                if (-not $edges.ContainsKey($f)) { $edges[$f] = New-Object System.Collections.Generic.List[string] }
                $edges[$f].Add($rel)
            } elseif (Test-Path -LiteralPath $full -PathType Container) {
                Add-Problem $f ($i + 1) "链接指向目录，改指向目录里的 README：$t"
            } else {
                Add-Problem $f ($i + 1) "链接指向不存在的文件：$t"
            }
        }
    }
}

# ---------- 2. 孤儿 ----------
# 规则：docs/ 下每一份都要有入链；根目录与工程目录的 README 是入口，不参与。
$roots = @('README.md', 'docs/README.md', 'AGENTS.md')
$reach = New-Object System.Collections.Generic.HashSet[string]
$queue = New-Object System.Collections.Generic.Queue[string]
foreach ($r in $roots) { if ($set.ContainsKey($r)) { [void]$reach.Add($r); $queue.Enqueue($r) } }
while ($queue.Count -gt 0) {
    $cur = $queue.Dequeue()
    if (-not $edges.ContainsKey($cur)) { continue }
    foreach ($next in $edges[$cur]) {
        if ($set.ContainsKey($next) -and $reach.Add($next)) { $queue.Enqueue($next) }
    }
}
foreach ($f in $mdFiles) {
    if (-not $f.StartsWith('docs/')) { continue }
    if (-not $reach.Contains($f)) { Add-Problem $f 0 '没有任何文档链接到它（孤儿）' }
}

# ---------- 3. ADR 编号写法 ----------
# 链接目标（0001-xxx.md）不算；只查处文字里出现的 adr/0001 / docs/adr/0001。
$badAdrRe = [regex]'(docs/)?adr/\d{4}(?!-)'
foreach ($f in $mdFiles) {
    if ($f -match '^docs/adr/\d{4}-') { continue }
    $lines = [IO.File]::ReadAllText((Join-Path $root $f)) -split "`n"
    for ($i = 0; $i -lt $lines.Count; $i++) {
        foreach ($m in $badAdrRe.Matches($lines[$i])) {
            Add-Problem $f ($i + 1) "ADR 引用写成 $($m.Value)，应写 ADR-00NN"
        }
    }
}

# ---------- 4. ADR 索引完整性 ----------
$adrDir = Join-Path $root 'docs/adr'
$indexPath = Join-Path $adrDir 'README.md'
if (Test-Path -LiteralPath $indexPath -PathType Leaf) {
    $index = [IO.File]::ReadAllText($indexPath)
    foreach ($adr in (Get-ChildItem -LiteralPath $adrDir -Filter '*.md' | Where-Object { $_.Name -match '^\d{4}-' })) {
        if ($index -notmatch [regex]::Escape($adr.Name)) {
            Add-Problem 'docs/adr/README.md' 0 "索引里缺 $($adr.Name)"
        }
    }
} else {
    Add-Problem 'docs/adr/README.md' 0 '索引文件不存在'
}

# ---------- 汇总 ----------
if ($problems.Count -eq 0) {
    Write-Host "文档检查通过：$($mdFiles.Count) 份，无死链、无孤儿、ADR 编号与索引一致。" -ForegroundColor Green
    exit 0
}
Write-Host "文档检查发现 $($problems.Count) 个问题：" -ForegroundColor Red
$problems | ForEach-Object { Write-Host "  $_" }
exit 1
