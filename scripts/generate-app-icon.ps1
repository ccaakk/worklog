param(
  [string]$Out = (Join-Path $PSScriptRoot '..\packaging\installer\worklog.ico'),
  [string]$PreviewPath = ''
)

# Generates the Worklog (记工) app icon as a multi-resolution .ico:
# a moss-green rounded tile with a cream ledger page and a terracotta check badge.
Add-Type -AssemblyName System.Drawing

$sizes = @(16, 20, 24, 32, 40, 48, 64, 128, 256)

function New-RoundedPath([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
  $path = New-Object System.Drawing.Drawing2D.GraphicsPath
  $d = $r * 2
  $path.AddArc($x, $y, $d, $d, 180, 90)
  $path.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
  $path.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
  $path.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
  $path.CloseFigure()
  return $path
}

function New-IconBitmap([int]$size) {
  $scale = $size / 256.0
  $bmp = New-Object System.Drawing.Bitmap($size, $size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
  $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
  $g.Clear([System.Drawing.Color]::Transparent)
  $g.ScaleTransform([float]$scale, [float]$scale)

  # Bold strokes so the mark still reads at 16px.
  $k = if ($size -le 24) { 1.7 } elseif ($size -le 40) { 1.25 } else { 1.0 }

  # Rounded moss-green tile
  $tilePath = New-RoundedPath 6 6 244 244 58
  $tileRect = New-Object System.Drawing.RectangleF(6, 6, 244, 244)
  $tileBrush = New-Object System.Drawing.Drawing2D.LinearGradientBrush(
    $tileRect,
    [System.Drawing.Color]::FromArgb(255, 52, 92, 71),
    [System.Drawing.Color]::FromArgb(255, 20, 33, 27),
    50.0
  )
  $g.FillPath($tileBrush, $tilePath)
  $rimPen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(46, 255, 255, 255), 3)
  $g.DrawPath($rimPen, $tilePath)

  # Ledger page with soft shadow
  $shadowPath = New-RoundedPath 63 51 140 168 17
  $shadowBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(70, 0, 0, 0))
  $g.FillPath($shadowBrush, $shadowPath)
  $pagePath = New-RoundedPath 59 45 140 168 17
  $pageBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 243, 238, 226))
  $g.FillPath($pageBrush, $pagePath)

  # Header tab on the page
  $tabBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 66, 107, 82))
  $g.FillRectangle($tabBrush, 82, 68, 42, 12)

  # Ruled lines
  $linePen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(255, 66, 107, 82), [float](11 * $k))
  $linePen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
  $linePen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
  $g.DrawLine($linePen, 82, 108, 176, 108)
  $softPen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(255, 154, 166, 148), [float](11 * $k))
  $softPen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
  $softPen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
  $g.DrawLine($softPen, 82, 136, 158, 136)
  $g.DrawLine($softPen, 82, 164, 140, 164)

  # Terracotta check badge
  $haloBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 23, 38, 31))
  $g.FillEllipse($haloBrush, 136, 134, 112, 112)
  $badgeBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 192, 78, 49))
  $g.FillEllipse($badgeBrush, 144, 142, 96, 96)

  $checkPen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(255, 253, 248, 236), [float](15 * $k))
  $checkPen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
  $checkPen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
  $checkPen.LineJoin = [System.Drawing.Drawing2D.LineJoin]::Round
  $points = @(
    (New-Object System.Drawing.PointF(166, 190)),
    (New-Object System.Drawing.PointF(183, 207)),
    (New-Object System.Drawing.PointF(216, 170))
  )
  $g.DrawLines($checkPen, $points)

  $g.Dispose()
  return $bmp
}

function Get-PngBytes([System.Drawing.Bitmap]$bmp) {
  $ms = New-Object System.IO.MemoryStream
  $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
  $bytes = [byte[]]$ms.ToArray()
  $ms.Dispose()
  return , $bytes
}

$frames = New-Object System.Collections.ArrayList
foreach ($size in $sizes) {
  $bmp = New-IconBitmap $size
  if ($PreviewPath -and $size -eq 256) {
    $bmp.Save($PreviewPath, [System.Drawing.Imaging.ImageFormat]::Png)
  }
  [void]$frames.Add(@{ Size = $size; Bytes = [byte[]](Get-PngBytes $bmp) })
  $bmp.Dispose()
}

$outPath = [System.IO.Path]::GetFullPath($Out)
$dir = [System.IO.Path]::GetDirectoryName($outPath)
if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }

$fs = [System.IO.File]::Create($outPath)
$bw = New-Object System.IO.BinaryWriter($fs)
$bw.Write([uint16]0)                    # reserved
$bw.Write([uint16]1)                    # type: icon
$bw.Write([uint16]$frames.Count)
$offset = 6 + 16 * $frames.Count
foreach ($frame in $frames) {
  $dim = if ($frame.Size -ge 256) { 0 } else { $frame.Size }
  $bw.Write([byte]$dim)                 # width
  $bw.Write([byte]$dim)                 # height
  $bw.Write([byte]0)                    # color count
  $bw.Write([byte]0)                    # reserved
  $bw.Write([uint16]1)                  # planes
  $bw.Write([uint16]32)                 # bit depth
  $bw.Write([uint32]$frame.Bytes.Length)
  $bw.Write([uint32]$offset)
  $offset += $frame.Bytes.Length
}
foreach ($frame in $frames) {
  $data = [byte[]]$frame.Bytes
  $bw.Write($data, 0, $data.Length)
}
$bw.Flush()
$bw.Dispose()
$fs.Dispose()

Write-Output "icon written: $outPath ($($frames.Count) sizes)"
