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

## M2 — interface Android (implementação, validação pendente)

Interface nativa em Java Views, sem WebView ou dependências de UI adicionais. Início com histórico recente e playlists, pesquisa por tipo, biblioteca de faixas/álbuns/playlists, detalhes, imagens fornecidas pela API, miniplayer e player expandido com transporte. A tela de conta mantém PKCE separado para catálogo e reprodução; é necessário Client ID autorizado e Premium para streaming. Permissões adicionais exigem nova autorização. A disponibilidade de endpoints depende do modo da aplicação Spotify, incluindo acesso a itens de playlists. As listas são limitadas à primeira página. Não há dados fictícios. Reprodução local e letras importadas permanecem nas preferências. As integrações Rust/JNI foram mantidas. A compilação e os testes devem ser confirmados pelo workflow Android ARM64; login e streaming em dispositivo físico permanecem sem validação. A aparência usa a marca verde/escura do original em uma navegação mobile própria.
