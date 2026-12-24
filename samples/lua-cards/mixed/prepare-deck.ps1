param(
    [Parameter(Mandatory)][string]$CsvJar,
    [Parameter(Mandatory)][string]$CircleAar,
    [Parameter(Mandatory)][string]$Destination
)
$ErrorActionPreference = 'Stop'
if ((Get-FileHash -LiteralPath $CsvJar).Hash -ne '2D06E6A07A636BAF777AD8E659256F2119109DDE23551C9B80C5422D424B808C') { throw 'Expected Commons CSV 1.10.0' }
if ((Get-FileHash -LiteralPath $CircleAar).Hash -ne '8E9965B54072EE159074A55DF216E17D5A622C94CE915EF311B1A1F32660C7FB') { throw 'Expected CircleImageView 3.1.0' }
$root = (New-Item -ItemType Directory -Path $Destination).FullName
foreach ($dir in 'java/cards','libs','res/raw') { New-Item -ItemType Directory -Path "$root/$dir" | Out-Null }
Copy-Item -LiteralPath "$PSScriptRoot/phone/nelua.json", "$PSScriptRoot/deck/main.lua" -Destination $root
Copy-Item -LiteralPath "$PSScriptRoot/phone/java/cards/Card.java", "$PSScriptRoot/variants/reference/Flip.java", "$PSScriptRoot/deck/java/cards/Deck.java" -Destination "$root/java/cards"
Copy-Item -LiteralPath "$PSScriptRoot/../src/main/data/cards.tsv" -Destination "$root/res/raw/cards.txt"
Copy-Item -LiteralPath $CsvJar -Destination "$root/libs/commons-csv-1.10.0.jar"
Copy-Item -LiteralPath $CircleAar -Destination "$root/libs/circleimageview-3.1.0.aar"
