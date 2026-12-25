# Draws the 1024x500 feature graphic Google Play asks for in the store listing.
# Same colours and microphone as the app icon. Usage: .\tools\make-feature-graphic.ps1
param([string]$Out = (Join-Path $PSScriptRoot "..\store\feature-1024x500.png"))

Add-Type -AssemblyName System.Drawing
$bmp = New-Object System.Drawing.Bitmap 1024, 500
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::AntiAliasGridFit
$g.Clear([System.Drawing.ColorTranslator]::FromHtml("#1E5AA8"))

$white = [System.Drawing.Color]::White
$light = [System.Drawing.ColorTranslator]::FromHtml("#9EC5FF")

# Microphone on the left, drawn on the icon's 108-unit grid, scaled and offset.
$s = 4.2; $ox = 30; $oy = 23
function X([double]$v) { [float]($ox + $v * $s) }
function Y([double]$v) { [float]($oy + $v * $s) }
function L([double]$v) { [float]($v * $s) }
$path = New-Object System.Drawing.Drawing2D.GraphicsPath
$path.AddArc((X 46), (Y 24), (L 16), (L 16), 180, 180)
$path.AddArc((X 46), (Y 44), (L 16), (L 16), 0, 180)
$path.CloseFigure()
$g.FillPath((New-Object System.Drawing.SolidBrush $white), $path)
$pen = New-Object System.Drawing.Pen $white, (L 4)
$pen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round; $pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$g.DrawArc($pen, (X 38), (Y 34), (L 32), (L 32), 0, 180)
$g.DrawLine($pen, (X 54), (Y 66), (X 54), (Y 74))
$g.DrawLine($pen, (X 46), (Y 76), (X 62), (Y 76))
$pen2 = New-Object System.Drawing.Pen $light, (L 3)
$pen2.StartCap = [System.Drawing.Drawing2D.LineCap]::Round; $pen2.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$g.DrawLine($pen2, (X 74), (Y 38), (X 82), (Y 38)); $g.DrawLine($pen2, (X 74), (Y 46), (X 80), (Y 46))
$g.DrawLine($pen2, (X 26), (Y 38), (X 34), (Y 38)); $g.DrawLine($pen2, (X 28), (Y 46), (X 34), (Y 46))

# Name and tagline on the right.
$title = New-Object System.Drawing.Font "Segoe UI Semibold", 72, ([System.Drawing.FontStyle]::Bold), ([System.Drawing.GraphicsUnit]::Pixel)
$tag = New-Object System.Drawing.Font "Segoe UI", 32, ([System.Drawing.FontStyle]::Regular), ([System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString("ConvoScribe", $title, (New-Object System.Drawing.SolidBrush $white), 470, 160)
$g.DrawString("Conversations to text,", $tag, (New-Object System.Drawing.SolidBrush $light), 476, 262)
$g.DrawString("right on your phone", $tag, (New-Object System.Drawing.SolidBrush $light), 476, 304)

New-Item -ItemType Directory -Force (Split-Path $Out) | Out-Null
$bmp.Save((Resolve-Path -LiteralPath (Split-Path $Out)).Path + "\" + (Split-Path $Out -Leaf), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Write-Host "Wrote $Out"
