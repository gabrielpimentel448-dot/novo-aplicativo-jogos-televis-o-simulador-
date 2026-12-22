# Execute como Administrador no PowerShell do Windows (PC Host)
New-NetFirewallRule -DisplayName "Sunshine-TCP" -Direction Inbound -Protocol TCP -LocalPort 47984,47989,48010 -Action Allow
New-NetFirewallRule -DisplayName "Sunshine-UDP" -Direction Inbound -Protocol UDP -LocalPort 47998,47999,48000,48002 -Action Allow
New-NetFirewallRule -DisplayName "PS5-LiveDB-Sync-HTTP" -Direction Inbound -Protocol TCP -LocalPort 8765,8766 -Action Allow
New-NetFirewallRule -DisplayName "PS5-Gamepad-V8Pro-UDP" -Direction Inbound -Protocol UDP -LocalPort 5000 -Action Allow
Write-Host "Regras de Firewall aplicadas com sucesso!" -ForegroundColor Green
