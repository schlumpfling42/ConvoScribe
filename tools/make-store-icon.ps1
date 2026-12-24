# Draws the 512x512 PNG icon Google Play asks for in the store listing.
# It matches the app's launcher icon. Usage: .\tools\make-store-icon.ps1
param([string]$Out = (Join-Path $PSScriptRoot "..\store\icon-512.png"))

Add-Type -AssemblyName System.Drawing
$size = 512
$s = $size / 108.0   # the launcher icon is drawn on a 108-unit grid

$bmp = New-Object System.Drawing.Bitmap $size, $size
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.Clear([System.Drawing.ColorTranslator]::FromHtml("#1E5AA8"))

function P([double]$v) { [float]($v * $s) }
$white = [System.Drawing.Color]::White
$light = [System.Drawing.ColorTranslator]::FromHtml("#9EC5FF")

# mic capsule: rounded rectangle x 46..62, y 24..60, radius 8
$path = New-Object System.Drawing.Drawing2D.GraphicsPath
$path.AddArc((P 46), (P 24), (P 16), (P 16), 180, 180)
$path.AddArc((P 46), (P 44), (P 16), (P 16), 0, 180)
$path.CloseFigure()
$g.FillPath((New-Object System.Drawing.SolidBrush $white), $path)

$pen = New-Object System.Drawing.Pen $white, (P 4)
$pen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
$pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$g.DrawArc($pen, (P 38), (P 34), (P 32), (P 32), 0, 180)   # holder arc
$g.DrawLine($pen, (P 54), (P 66), (P 54), (P 74))          # stand
$g.DrawLine($pen, (P 46), (P 76), (P 62), (P 76))          # base

$pen2 = New-Object System.Drawing.Pen $light, (P 3)
$pen2.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
$pen2.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$g.DrawLine($pen2, (P 74), (P 38), (P 82), (P 38))
$g.DrawLine($pen2, (P 74), (P 46), (P 80), (P 46))
$g.DrawLine($pen2, (P 26), (P 38), (P 34), (P 38))
$g.DrawLine($pen2, (P 28), (P 46), (P 34), (P 46))

New-Item -ItemType Directory -Force (Split-Path $Out) | Out-Null
$bmp.Save((Resolve-Path -LiteralPath (Split-Path $Out)).Path + "\" + (Split-Path $Out -Leaf), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Write-Host "Wrote $Out"
