# Spotifast para Android

Prévia ARM64 baseada em b6e923d8456a. O fork de desenvolvimento usa a branch android-port. O APK de teste para download pelo celular fica em android-builds/Spotifast-arm64.apk. O histórico de cada publicação nessa branch identifica o commit de origem.

## Estado por etapa

| Etapa | Entrega no código | Trabalho em aberto |
| --- | --- | --- |
| M1 | Activity Android, Gradle, biblioteca Rust JNI, seleção de arquivos com SAF e APK ARM64 | Validação em modelos físicos |
| M2 | Abas Player, Explorar e Conta, dois fluxos PKCE em navegador externo, Android Keystore, renovação e saída | Validar consentimento, negação, retorno e expiração com conta autorizada. Melhorar recuperação após morte do processo |
| M3 | librespot da mesma revisão do desktop, decodificação Rust, saída AAudio, sessão Spirc, pesquisa por tipo, primeira página de curtidas, envio à fila e histórico local | Validar streaming, Connect e fila com conta. Implementar visualização e edição da fila, paginação e gerenciamento de playlists |
| M4 | Serviço de primeiro plano, MediaSession, notificação, foco de áudio, desconexão de fones e comandos de transporte | Testar chamadas, Bluetooth, tela bloqueada e troca de saída em aparelho |
| M5 | Letras LRC ou texto via SAF, posição do player, presets do EQ original, limitador e cache de áudio limitado a 128 MiB | Letras online, capas, temas e skins, visualização projectM, personalização das bandas |
| M6 | Pipeline Rust e Android, APK debug, verificação de arquitetura e alinhamento | Regressão desktop completa, testes de rede instável, desempenho, bateria e assinatura de distribuição |

## Auditoria de paridade

O desktop também inclui episódios e programas, rádios, recomendações, lançamentos e pré-lançamentos, dispositivos Connect, Sonos, Cast, integração Soloist, importação de skins Winamp/WMP, presets MilkDrop e acesso a arquivos locais. A presença desses módulos no repositório não verifica sua operação no Android. A bandeja, o controle de instância única, a atualização do executável e as integrações com gerenciadores de janelas têm ciclo de vida específico de desktop.

## Continuação

A prioridade de validação é autorizar reprodução na aba Conta e abrir uma faixa disponível na aba Explorar. Registrar apenas o resultado e o estágio de falha. Em seguida, verificar os eventos de Spirc ao carregar outra faixa, adicionar à fila e perder conexão. Implementar reconexão e a visualização da fila segundo docs/_reference/queue.md. As verificações executadas constam em ANDROID_TESTING.md.

## M2 — experiência mobile

A Activity usa Views nativas, tema escuro, acento verde e navegação inferior. Início consulta faixas recentes e playlists da conta. Busca abrange faixas, artistas, álbuns e playlists. Biblioteca oferece curtidas, álbuns e playlists com paginação. As capas e fotos vêm do catálogo ou do evento de reprodução do librespot. O miniplayer acompanha a navegação, e a tela expandida usa a sessão de mídia real. Reprodução local, importação de letras e equalizador ficam nas configurações.

A tela de boas-vindas abre o consentimento PKCE no navegador. O catálogo exige Client ID pessoal com o redirect registrado. A autorização de reprodução ocorre no primeiro uso e usa o grant separado do desktop. Quem instalou M1 pode reconectar o catálogo para conceder os novos escopos. O Spotify restringe alguns endpoints em modo de desenvolvimento, inclusive itens de playlists, e o app mostra erros de disponibilidade. A reprodução do catálogo exige Premium. Login e streaming autenticados aguardam uma conta autorizada em aparelho físico.
