# Spotifast para Android

Prévia ARM64 baseada em b6e923d8456a. O fork de desenvolvimento usa a branch android-port. O APK de teste para download pelo celular fica em android-builds/Spotifast-arm64.apk. O histórico de cada publicação nessa branch identifica o commit de origem.

## Estado por etapa

| Etapa | Entrega no código | Trabalho em aberto |
| --- | --- | --- |
| M1 | Activity Android, Gradle, biblioteca Rust JNI, seleção de arquivos com SAF e APK ARM64 | Validação em modelos físicos |
| M2 | Abas Player, Explorar e Conta, dois fluxos PKCE em navegador externo, Android Keystore, renovação e saída | Validar consentimento, negação, retorno e expiração com conta autorizada. Melhorar recuperação após morte do processo |
| M3 | librespot da mesma revisão do desktop, decodificação Rust, saída AAudio, reprodução de URI de faixa, pesquisa de faixas e primeira página de curtidas | Validar streaming autenticado; implementar navegação de artistas, álbuns e playlists, mutações, fila, histórico e Connect |
| M4 | Serviço de primeiro plano, MediaSession, notificação, foco de áudio, desconexão de fones e comandos de transporte | Testar chamadas, Bluetooth, tela bloqueada e troca de saída em aparelho |
| M5 | Letras LRC ou texto via SAF, posição do player, presets do EQ original, limitador e cache de áudio limitado a 128 MiB | Letras online, capas, temas e skins, visualização projectM, personalização das bandas |
| M6 | Pipeline Rust e Android, APK debug, verificação de arquitetura e alinhamento | Regressão desktop completa, testes de rede instável, desempenho, bateria e assinatura de distribuição |

## Auditoria de paridade

O desktop também inclui episódios e programas, rádios, recomendações, lançamentos e pré-lançamentos, dispositivos Connect, Sonos, Cast, integração Soloist, importação de skins Winamp/WMP, presets MilkDrop e acesso a arquivos locais. A presença desses módulos no repositório não verifica sua operação no Android. A bandeja, o controle de instância única, a atualização do executável e as integrações com gerenciadores de janelas têm ciclo de vida específico de desktop.

## Continuação

A prioridade de validação é autorizar reprodução na aba Conta e abrir uma faixa disponível na aba Explorar. Registrar apenas o resultado e o estágio de falha. Em seguida, evoluir a sessão por faixa para uma sessão persistente de librespot com Spirc, reconexão e fila segundo docs/_reference/queue.md. As verificações executadas constam em ANDROID_TESTING.md.
