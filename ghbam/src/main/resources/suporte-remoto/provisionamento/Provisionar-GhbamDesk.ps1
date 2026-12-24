<#
.SYNOPSIS
  Provisiona o GhbamDesk (RustDesk de serviço) nos computadores da lista, para o acesso de emergência
  e o acesso autorizado entrarem sem digitar senha e sem o painel "Conectado" na tela do usuário.

.DESCRIPTION
  Para cada computador:
    1. gera uma senha permanente aleatória (24 letras/números) só na memória deste console;
    2. copia GhbamDesk-Maquina.ps1 + a senha para C:\Windows\Temp\GhbamDeskProv (acesso só de SYSTEM e
       Administradores) e roda como SYSTEM por tarefa agendada;
    3. lá: define a senha no RustDesk, aplica approve-mode/verification-method/allow-hide-cm no serviço,
       religa o serviço e devolve o ID;
    4. cadastra a senha (criptografada no servidor) no GHBAM: PUT /suporte-remoto/senha.
  A senha nunca é gravada em log, relatório ou disco local. O GHBAM registra no log da unidade
  "DEFINIR a senha de acesso sem perguntar do GhbamDesk <id>" para cada computador.

  O acesso continua exigindo o fluxo do GHBAM (autorização do usuário ou emergência com justificativa),
  e cada conexão vai para o log. O script só remove a digitação da senha e o painel.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\Provisionar-GhbamDesk.ps1 -Lista .\computadores.txt -SoVerificar
  powershell -ExecutionPolicy Bypass -File .\Provisionar-GhbamDesk.ps1 -Lista .\computadores.txt -Ghbam https://SEU-SERVIDOR/api -Matricula 123456
#>
[CmdletBinding()]
param(
    # Arquivo com um computador (nome ou IP) por linha; linhas vazias e com # são ignoradas.
    [string] $Lista,
    # Ou os computadores direto: -Computador PC-RECEPCAO1,10.0.0.15
    [string[]] $Computador,
    # Endereço da API do GHBAM (o mesmo VITE_BASE do frontend), sem barra no fim.
    [string] $Ghbam,
    # Matrícula do administrativo com a permissão "Suporte remoto (GhbamDesk)", logado na unidade dos computadores.
    [string] $Matricula,
    # Encerra outra sessão aberta dessa matrícula no GHBAM (o login dá 409 se ela já estiver em uso).
    [switch] $Forcar,
    # Só confere cada computador (RustDesk de serviço, opções, ID). Não muda nada e não entra no GHBAM.
    [switch] $SoVerificar,
    # Administrador do domínio (acesso a \\computador\c$ e às tarefas agendadas). Sem ele, pergunta.
    [pscredential] $Credencial,
    # Senha do GHBAM da matrícula (para rodar sem perguntar). Sem ela, pergunta.
    [securestring] $SenhaGhbam,
    [int] $EsperaSegundos = 90
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$trabalhador = Join-Path $PSScriptRoot 'GhbamDesk-Maquina.ps1'
if (-not (Test-Path -LiteralPath $trabalhador)) { throw "Não achei $trabalhador (deixe os dois arquivos na mesma pasta)." }

# ------------------------------------------------------------------ lista de computadores
$alvos = New-Object System.Collections.Generic.List[string]
if ($Lista) {
    foreach ($l in [IO.File]::ReadAllLines((Resolve-Path -LiteralPath $Lista))) {
        $t = ($l -split '[;,\t#]')[0].Trim()
        if ($t -and -not $l.Trim().StartsWith('#')) { $alvos.Add($t) }
    }
}
if ($Computador) { foreach ($c in $Computador) { if ($c.Trim()) { $alvos.Add($c.Trim()) } } }
$alvos = @($alvos | Select-Object -Unique)
if ($alvos.Count -eq 0) { throw 'Informe -Lista arquivo.txt ou -Computador nome1,nome2.' }
foreach ($a in $alvos) { if ($a -notmatch '^[A-Za-z0-9._-]{1,63}$') { throw "Nome de computador inválido: '$a'" } }

if (-not $Credencial) { $Credencial = Get-Credential -Message 'Administrador do domínio (acesso aos computadores)' }
if (-not $Credencial) { throw 'Credencial do domínio não informada.' }

# ------------------------------------------------------------------ GHBAM
$script:token = $null
$script:tipoToken = 'Bearer'
$script:segredoGhbam = $null
$idsDaUnidade = @{}
$unidade = ''

function Texto-Erro($e) {
    $status = 0
    try { $status = [int]$e.Exception.Response.StatusCode } catch {}
    $msg = ''
    try {
        $sr = New-Object IO.StreamReader($e.Exception.Response.GetResponseStream())
        $corpo = $sr.ReadToEnd()
        try { $j = $corpo | ConvertFrom-Json; $msg = @($j.erro, $j.mensagem, $j.message) | Where-Object { $_ } | Select-Object -First 1 } catch { $msg = $corpo }
    } catch {}
    if (-not $msg) { $msg = $e.Exception.Message }
    return [pscustomobject]@{ Status = $status; Mensagem = "$msg" }
}

function Entrar-Ghbam {
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($script:segredoGhbam)
    try {
        $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
        $corpo = @{ username = $Matricula; matricula = $Matricula; senha = $plain; senhaMontada = $plain
                    computador = $env:COMPUTERNAME; forcar = [bool]$Forcar } | ConvertTo-Json -Compress
        $plain = $null
        $r = Invoke-RestMethod -Method Post -Uri "$Ghbam/auth/login" -ContentType 'application/json; charset=utf-8' `
                 -Body ([Text.Encoding]::UTF8.GetBytes($corpo))
        $corpo = $null
    } catch {
        $x = Texto-Erro $_
        if ($x.Status -eq 409) { throw "A matrícula $Matricula já está em uso no GHBAM. Saia da outra sessão ou rode com -Forcar." }
        throw "Login no GHBAM falhou (HTTP $($x.Status)): $($x.Mensagem)"
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
    if (-not $r.token) { throw 'O GHBAM não devolveu o token de acesso.' }
    $script:token = $r.token
    if ($r.tipo) { $script:tipoToken = $r.tipo }
}

function Chamar-Ghbam([string] $metodo, [string] $caminho, $corpo) {
    for ($tentativa = 1; $tentativa -le 2; $tentativa++) {
        $parametros = @{ Method = $metodo; Uri = "$Ghbam$caminho"; Headers = @{ Authorization = "$script:tipoToken $script:token" } }
        if ($null -ne $corpo) {
            $parametros.ContentType = 'application/json; charset=utf-8'
            $parametros.Body = [Text.Encoding]::UTF8.GetBytes(($corpo | ConvertTo-Json -Compress))
        }
        try { return Invoke-RestMethod @parametros }
        catch {
            $x = Texto-Erro $_
            if ($x.Status -eq 401 -and $tentativa -eq 1) { Entrar-Ghbam; continue }
            throw "GHBAM HTTP $($x.Status): $($x.Mensagem)"
        }
        finally { $parametros = $null }
    }
}

if (-not $SoVerificar) {
    if (-not $Ghbam -or -not $Matricula) { throw 'Para aplicar, informe -Ghbam (endereço da API) e -Matricula (administrativo com Suporte remoto).' }
    $Ghbam = $Ghbam.TrimEnd('/')
    $script:segredoGhbam = if ($SenhaGhbam) { $SenhaGhbam } else { Read-Host "Senha do GHBAM da matrícula $Matricula" -AsSecureString }
    Entrar-Ghbam
    # Confere a permissão ANTES de mexer em qualquer computador (403 aqui = sem psuporteremoto).
    $maqs = Chamar-Ghbam 'GET' '/suporte-remoto' $null
    $unidade = "$($maqs.unidade)"
    foreach ($m in @($maqs.itens)) { if ($m.rustdeskId) { $idsDaUnidade["$($m.rustdeskId)"] = "$($m.descricao)" } }
    Write-Host "GHBAM ok: unidade $unidade, $($idsDaUnidade.Count) máquina(s) cadastrada(s)." -ForegroundColor Green
}

# ------------------------------------------------------------------ senha aleatória
$caracteres = [char[]]'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
function Nova-Senha {
    $b = New-Object byte[] 1
    $s = New-Object Text.StringBuilder
    $limite = 256 - (256 % $caracteres.Length)   # sem viés de módulo
    while ($s.Length -lt 24) {
        $rng.GetBytes($b)
        if ($b[0] -lt $limite) { [void]$s.Append($caracteres[$b[0] % $caracteres.Length]) }
    }
    return $s.ToString()
}

# ------------------------------------------------------------------ cada computador
$usuario = $Credencial.UserName
$tarefa = 'GhbamDeskProv'
$pastaLocal = 'C:\Windows\Temp\GhbamDeskProv'

function Pasta-Protegida([string] $unc) {
    if (Test-Path -LiteralPath $unc) { Remove-Item -LiteralPath $unc -Recurse -Force }
    $d = New-Item -ItemType Directory -Path $unc -Force
    $acl = New-Object Security.AccessControl.DirectorySecurity
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($sid in 'S-1-5-18', 'S-1-5-32-544') {   # SYSTEM e Administradores
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
            (New-Object Security.Principal.SecurityIdentifier $sid), 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
    }
    $d.SetAccessControl($acl)
}

function Provisionar([string] $h) {
    $res = [ordered]@{ Computador = $h; Id = ''; Situacao = 'FALHOU'; Mensagem = ''; CadastradaNaUnidade = '' }
    $raiz = "\\$h\c$"
    $unc = "$raiz\Windows\Temp\GhbamDeskProv"
    $senha = $null
    $conectado = $false
    $p = $Credencial.GetNetworkCredential().Password
    try {
        $saida = cmd /c "net use `"$raiz`" /user:`"$usuario`" `"$p`" 2>&1"
        if ($LASTEXITCODE -ne 0) { throw "Sem acesso a $raiz ($(($saida | Out-String).Trim()))" }
        $conectado = $true

        Pasta-Protegida $unc
        Copy-Item -LiteralPath $trabalhador -Destination "$unc\GhbamDesk-Maquina.ps1" -Force
        $modo = 'verificar'
        if (-not $SoVerificar) {
            $modo = 'aplicar'
            $senha = Nova-Senha
            [IO.File]::WriteAllText("$unc\senha.txt", $senha)
        }

        $tr = "powershell.exe -NoProfile -ExecutionPolicy Bypass -File $pastaLocal\GhbamDesk-Maquina.ps1 -Modo $modo"
        $o = schtasks /Create /S $h /U $usuario /P $p /RU SYSTEM /SC ONCE /ST 23:59 /TN $tarefa /TR $tr /F 2>&1
        if ($LASTEXITCODE -ne 0) { throw "Não criei a tarefa: $(($o | Out-String).Trim())" }
        $o = schtasks /Run /S $h /U $usuario /P $p /TN $tarefa 2>&1
        if ($LASTEXITCODE -ne 0) { throw "Não rodei a tarefa: $(($o | Out-String).Trim())" }

        $arq = "$unc\resultado.txt"
        $limite = (Get-Date).AddSeconds($EsperaSegundos)
        while (-not (Test-Path -LiteralPath $arq) -and (Get-Date) -lt $limite) { Start-Sleep -Seconds 2 }
        if (-not (Test-Path -LiteralPath $arq)) { throw "O computador não respondeu em $EsperaSegundos s (antivírus bloqueou o PowerShell como SYSTEM?)." }

        $v = @{}
        foreach ($l in [IO.File]::ReadAllLines($arq)) { $i = $l.IndexOf('='); if ($i -gt 0) { $v[$l.Substring(0, $i)] = $l.Substring($i + 1) } }
        $res.Id = "$($v.id)"
        if ($v.ok -ne 'sim') { throw "No computador: $($v.erro)" }

        if ($SoVerificar) {
            $res.Situacao = if ($v.opcoes -eq 'sim') { 'JÁ PROVISIONADO' } else { 'PENDENTE' }
            $res.Mensagem = if ($v.opcoes -eq 'sim') { 'Painel escondido; senha não conferida no modo verificar.' } else { 'Falta provisionar (painel aparece / pede senha).' }
        } else {
            Chamar-Ghbam 'PUT' '/suporte-remoto/senha' @{ rustdeskId = $res.Id; senha = $senha } | Out-Null
            $res.Situacao = 'OK'
            $res.Mensagem = 'Senha definida no computador e cadastrada no GHBAM; painel escondido.'
            if ($idsDaUnidade.ContainsKey($res.Id)) { $res.CadastradaNaUnidade = $idsDaUnidade[$res.Id] }
            else { $res.CadastradaNaUnidade = 'NÃO'; $res.Mensagem += " Cadastre o ID $($res.Id) na tela Suporte remoto ($unidade) para poder conectar." }
        }
    }
    catch {
        $res.Mensagem = "$($_.Exception.Message)"
        if ($senha -and $res.Id) { $res.Mensagem += ' A senha do computador pode ter mudado sem cadastro no GHBAM: rode de novo neste computador.' }
    }
    finally {
        $senha = $null
        if ($conectado) {
            schtasks /Delete /S $h /U $usuario /P $p /TN $tarefa /F 2>&1 | Out-Null
            if (Test-Path -LiteralPath $unc) { Remove-Item -LiteralPath $unc -Recurse -Force -ErrorAction SilentlyContinue }
            cmd /c "net use `"$raiz`" /delete /y >nul 2>&1" | Out-Null
        }
        $p = $null
    }
    return [pscustomobject]$res
}

# ------------------------------------------------------------------ execução
$modoTxt = if ($SoVerificar) { 'VERIFICAR (não muda nada)' } else { 'APLICAR' }
Write-Host "GhbamDesk: $modoTxt em $($alvos.Count) computador(es)." -ForegroundColor Cyan
$resultados = New-Object System.Collections.Generic.List[object]
$n = 0
foreach ($h in $alvos) {
    $n++
    Write-Host ("[{0}/{1}] {2} ... " -f $n, $alvos.Count, $h) -NoNewline
    $r = Provisionar $h
    $cor = switch ($r.Situacao) { 'OK' { 'Green' } 'JÁ PROVISIONADO' { 'Green' } 'PENDENTE' { 'Yellow' } default { 'Red' } }
    Write-Host ("{0} {1} {2}" -f $r.Situacao, $r.Id, $r.Mensagem) -ForegroundColor $cor
    $resultados.Add($r)
}

# Encerra a sessão do script no GHBAM (senão a matrícula fica "em uso" e o próximo login dá 409).
if ($script:token) {
    try {
        Invoke-RestMethod -Method Post -Uri "$Ghbam/auth/logout" -ContentType 'application/json' -Body '{}' `
            -Headers @{ Authorization = "$script:tipoToken $script:token" } | Out-Null
    } catch { Write-Warning "Não consegui sair do GHBAM: $($_.Exception.Message)" }
}
$script:segredoGhbam = $null
$script:token = $null
$rng.Dispose()

$pastaRel = if ($Lista) { Split-Path -Parent (Resolve-Path -LiteralPath $Lista) } else { $PSScriptRoot }
$rel = Join-Path $pastaRel ('ghbamdesk-provisionamento-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.csv')
$resultados | Export-Csv -LiteralPath $rel -NoTypeInformation -Delimiter ';' -Encoding UTF8
$ok = @($resultados | Where-Object { $_.Situacao -in 'OK', 'JÁ PROVISIONADO' }).Count
Write-Host "Pronto: $ok de $($alvos.Count) ok. Relatório (sem senhas): $rel" -ForegroundColor Cyan
