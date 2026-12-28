# GhbamDesk - parte que roda EM CADA COMPUTADOR, como SYSTEM (tarefa agendada criada por Provisionar-GhbamDesk.ps1).
# Nao rode a mao. Arquivo so com ASCII de proposito (o PowerShell 5.1 le .ps1 sem BOM como ANSI).
#
# Modo "aplicar":   define a senha permanente (recebida em senha.txt, apagado na hora), esconde o painel
#                   "Conectado" (approve-mode=password + verification-method=use-permanent-password +
#                   allow-hide-cm=Y no RustDesk2.toml do servico), reinicia o servico e devolve o ID.
# Modo "verificar": so le (RustDesk de servico presente? opcoes aplicadas? ID) e nao muda nada.
# Resultado em resultado.txt (chave=valor), sem a senha.
param(
    [ValidateSet('aplicar', 'verificar')] [string] $Modo = 'verificar',
    [string] $Cfg = 'C:\Windows\ServiceProfiles\LocalService\AppData\Roaming\RustDesk\config',
    [string] $Exe = (Join-Path $env:ProgramFiles 'RustDesk\rustdesk.exe')
)
$ErrorActionPreference = 'Stop'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$pwFile = Join-Path $dir 'senha.txt'
$toml1 = Join-Path $Cfg 'RustDesk.toml'
$toml2 = Join-Path $Cfg 'RustDesk2.toml'
$r = [ordered]@{ ok = 'nao'; modo = $Modo; id = ''; opcoes = ''; passos = ''; erro = '' }
$opcoes = [ordered]@{
    'approve-mode'        = "'password'"
    'verification-method' = "'use-permanent-password'"
    'allow-hide-cm'       = "'Y'"
}

function Passo([string] $t) { $script:r.passos += $t + ' ' }

function Ler-Linhas([string] $f) {
    if (Test-Path -LiteralPath $f) { return @([IO.File]::ReadAllLines($f)) }
    return @()
}

# Linha do hash da senha (nunca sai daqui): serve so para provar que o RustDesk gravou a senha nova.
function Linha-Senha {
    return ((Ler-Linhas $toml1) | Where-Object { $_ -match '^\s*password\s*=' }) -join ''
}

function Opcoes-Aplicadas {
    $l = Ler-Linhas $toml2
    foreach ($k in $opcoes.Keys) {
        $alvo = "$k = $($opcoes[$k])"
        if (-not ($l | Where-Object { $_.Trim() -eq $alvo })) { return $false }
    }
    return $true
}

function Ajustar-Opcoes {
    $linhas = Ler-Linhas $toml2
    if ($linhas.Count -gt 0 -and -not (Test-Path -LiteralPath "$toml2.antes-ghbam")) {
        Copy-Item -LiteralPath $toml2 -Destination "$toml2.antes-ghbam"
    }
    $limpas = $linhas | Where-Object { $_ -notmatch '^\s*(approve-mode|verification-method|allow-hide-cm)\s*=' }
    $novas = foreach ($k in $opcoes.Keys) { "$k = $($opcoes[$k])" }
    $out = New-Object System.Collections.Generic.List[string]
    $feito = $false
    foreach ($x in $limpas) {
        $out.Add($x)
        if (-not $feito -and $x.Trim() -eq '[options]') { foreach ($n in $novas) { $out.Add($n) }; $feito = $true }
    }
    if (-not $feito) { $out.Add('[options]'); foreach ($n in $novas) { $out.Add($n) } }
    # UTF-8 SEM BOM: o BOM quebra a leitura do TOML pelo RustDesk.
    [IO.File]::WriteAllLines($toml2, $out, (New-Object System.Text.UTF8Encoding $false))
}

function Rodar-RustDesk([string[]] $argumentos, [int] $ms) {
    $out = Join-Path $dir ('saida-' + [guid]::NewGuid().ToString('N') + '.txt')
    $p = Start-Process -FilePath $Exe -ArgumentList $argumentos -RedirectStandardOutput $out -NoNewWindow -PassThru
    if (-not $p.WaitForExit($ms)) { try { $p.Kill() } catch {} }
    $txt = ''
    if (Test-Path -LiteralPath $out) { $txt = [IO.File]::ReadAllText($out); Remove-Item -LiteralPath $out -Force }
    return $txt
}

function Ler-Id {
    $v = (Rodar-RustDesk @('--get-id') 20000) -replace '\s', ''
    if ($v -match '^[0-9A-Za-z]{6,16}$') { return $v }
    return ''
}

# GhbamDesk do computador todo (GhbamDesk-maquina.msi, copiado junto pelo agente do administrador).
# Roda como SYSTEM: e a TI instalando, permitido pela politica que barra o usuario comum.
function Instalar-GhbamDesk {
    $msi = Join-Path $dir 'GhbamDesk-maquina.msi'
    if (-not (Test-Path -LiteralPath $msi)) { return }
    $log = Join-Path $dir 'msi.log'
    $p = Start-Process -FilePath msiexec.exe -ArgumentList @('/i', ('"' + $msi + '"'), '/qn', '/norestart', '/l*', ('"' + $log + '"')) -Wait -PassThru
    # Politica do dominio pode barrar .msi ate como SYSTEM: segue so com a senha (o principal), sem travar.
    if ($p.ExitCode -ne 0 -and $p.ExitCode -ne 3010) { Passo ('ghbamdesk-recusado-' + $p.ExitCode); return }
    Passo 'ghbamdesk'
    $pasta = Join-Path $env:ProgramFiles 'GhbamDesk'

    # Sem RustDesk de servico: instala o que vem no pacote (como SYSTEM ele vira servico).
    if (-not (Test-Path -LiteralPath $Exe) -or -not (Get-Service -Name RustDesk -ErrorAction SilentlyContinue)) {
        $inst = Get-ChildItem -LiteralPath $pasta -Filter 'rustdesk-host=*.exe' | Select-Object -First 1
        if ($inst) {
            Start-Process -FilePath $inst.FullName -ArgumentList '--silent-install' -Wait
            $limite = (Get-Date).AddSeconds(90)
            while (-not ((Test-Path -LiteralPath $Exe) -and (Get-Service -Name RustDesk -ErrorAction SilentlyContinue)) -and (Get-Date) -lt $limite) { Start-Sleep -Seconds 2 }
            Start-Sleep -Seconds 5
            Passo 'rustdesk'
        }
    }
    # O RustDesk cria atalho na area de trabalho publica ao instalar; o GHBAM abre ele sozinho, entao o atalho sai.
    try {
        $area = [Environment]::GetFolderPath('CommonDesktopDirectory')
        if ($area) { Get-ChildItem -LiteralPath $area -Filter 'RustDesk*.lnk' -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue }
    } catch { }

    # Agente ja na sessao de quem esta logado (senao so no proximo login): tarefa do grupo Usuarios.
    try {
        $usuarios = (New-Object Security.Principal.SecurityIdentifier 'S-1-5-32-545').Translate([Security.Principal.NTAccount]).Value
        $acao = New-ScheduledTaskAction -Execute (Join-Path $pasta 'jre\bin\javaw.exe') -Argument ('-jar "' + (Join-Path $pasta 'agente.jar') + '"')
        $quem = New-ScheduledTaskPrincipal -GroupId $usuarios -RunLevel Limited
        $cfg = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
        Register-ScheduledTask -TaskName 'GhbamDeskAgente' -Action $acao -Principal $quem -Settings $cfg -Force | Out-Null
        # Fica registrada (sem gatilho): apagar a tarefa poderia encerrar o agente que ela acabou de abrir.
        Start-ScheduledTask -TaskName 'GhbamDeskAgente'
        Passo 'agente'
    } catch {
        Passo 'agente-no-proximo-login'
    }
}

try {
    if ($Modo -eq 'aplicar') { Instalar-GhbamDesk }
    $pw = ''
    if (Test-Path -LiteralPath $pwFile) {
        $pw = ([IO.File]::ReadAllText($pwFile)).Trim()
        Remove-Item -LiteralPath $pwFile -Force
    }
    if (-not (Test-Path -LiteralPath $Exe)) { throw 'RustDesk de servico nao instalado neste computador (so instalacao de usuario ou nenhuma).' }
    if (-not (Get-Service -Name RustDesk -ErrorAction SilentlyContinue)) { throw 'O servico RustDesk nao existe neste computador.' }

    if ($Modo -eq 'aplicar') {
        if ($pw -notmatch '^[0-9A-Za-z]{12,64}$') { throw 'A senha nao chegou ou e invalida.' }
        $antes = Linha-Senha
        [void](Rodar-RustDesk @('--password', $pw) 30000)
        $pw = $null
        Start-Sleep -Seconds 2
        $depois = Linha-Senha
        if (-not $depois -or $depois -eq $antes) { throw 'O RustDesk nao gravou a senha permanente.' }
        Passo 'senha'

        Stop-Service -Name RustDesk -Force
        Start-Sleep -Seconds 3
        Ajustar-Opcoes
        Passo 'opcoes'
        Start-Service -Name RustDesk
        Start-Sleep -Seconds 5
        if (-not (Opcoes-Aplicadas)) { throw 'O servico RustDesk desfez as opcoes ao religar.' }
        Passo 'servico'
    }

    $r.opcoes = if (Opcoes-Aplicadas) { 'sim' } else { 'nao' }
    $r.id = Ler-Id
    if (-not $r.id) { throw 'Nao consegui ler o ID do RustDesk.' }
    $r.ok = 'sim'
}
catch {
    $r.erro = ($_.Exception.Message -replace '[\r\n]+', ' ')
}
finally {
    if (Test-Path -LiteralPath $pwFile) { Remove-Item -LiteralPath $pwFile -Force -ErrorAction SilentlyContinue }
    $tmp = Join-Path $dir 'resultado.tmp'
    $linhas = foreach ($k in $r.Keys) { "$k=$($r[$k])" }
    [IO.File]::WriteAllLines($tmp, [string[]]$linhas)
    Move-Item -LiteralPath $tmp -Destination (Join-Path $dir 'resultado.txt') -Force
}
