# Validação Android

| Verificação | Evidência |
| --- | --- |
| Testes unitários de host | 16 testes aprovados em android/native. Cobrem normalização de links Spotify, sincronização e timestamps LRC e comportamento do limitador |
| Formatação e Clippy | cargo fmt do desktop e do crate Android e cargo clippy do crate Android no host passaram |
| Compilação | Biblioteca Rust vinculada para aarch64-linux-android, Activity e serviço compilados com javac e convertidos para DEX |
| APK | apksigner verify confirmou v2/v3. zipalign -c -P 16 4 passou. As quatro seções LOAD da biblioteca tinham alinhamento 0x4000. Dependências ELF do sistema incluem libaaudio, libdl, libm e libc |
| Gradle e Lint | Pipeline da fundação passou no GitHub. O primeiro pipeline do serviço apontou NotificationPermission ao atualizar a notificação. O serviço agora atualiza a notificação de primeiro plano por startForeground |
| Emulador | O executor local não possui /dev/kvm. No runner do GitHub, a execução 46558388319 confirmou instalação e abertura da Activity no Android 35, mas falhou no seletor de texto da interface. O workflow passou a chamar diretamente o teste instrumentado de JNI, avanço de áudio local e pausa com a Activity fechada. O resultado desse teste está pendente |
| Dispositivo físico e Spotify | Pendentes. Sem evidência de login concedido, áudio audível, funcionamento de headset ou letras reproduzidas em aparelho |
| Regressão desktop | A execução de cargo test do desktop foi interrompida por pressão de disco. O host também carece de alsa.pc e libpipewire-0.3. A suíte desktop completa continua pendente |

Para qualificar a distribuição, testar o consentimento e cancelamento de cada grant, reinício do processo e renovação, reprodução de uma faixa completa com o Spotify oficial ausente, permissão SAF revogada, troca de fones e rede, pausa por chamada, retorno da tela bloqueada e instalação em aparelho de páginas de 16 KiB. Nunca registrar tokens, códigos de autorização ou senhas nos relatórios.
