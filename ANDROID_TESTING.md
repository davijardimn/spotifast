# Validação Android

| Verificação | Evidência |
| --- | --- |
| Testes unitários de host | 16 testes aprovados em android/native. Cobrem normalização de links Spotify, sincronização e timestamps LRC e comportamento do limitador |
| Formatação e Clippy | cargo fmt do desktop e do crate Android e cargo clippy do crate Android no host passaram |
| Compilação | Biblioteca Rust vinculada para aarch64-linux-android, Activity e serviço compilados com javac e convertidos para DEX |
| APK | apksigner verify confirmou v2/v3. zipalign -c -P 16 4 passou. As quatro seções LOAD da biblioteca tinham alinhamento 0x4000. Dependências ELF do sistema incluem libaaudio, libdl, libm e libc |
| Gradle e Lint | A execução [46559485749](https://github.com/davijardimn/spotifast/actions/runs/46559485749) passou em Gradle, Android Lint, verificação do APK e publicação do artefato para o commit d6fe8eb |
| Emulador | Na mesma execução, o APK ARM64 e o APK de testes foram instalados no emulador Android 35. Um teste instrumentado passou, incluindo a abertura da Activity, chamadas JNI, avanço da posição de áudio local com a Activity fechada e pausa |
| Dispositivo físico e Spotify | Pendentes. Sem evidência de login concedido, áudio audível, funcionamento de headset ou letras reproduzidas em aparelho |
| Regressão desktop | A execução de cargo test do desktop foi interrompida por pressão de disco. O host também carece de alsa.pc e libpipewire-0.3. A suíte desktop completa continua pendente |

Para qualificar a distribuição, testar o consentimento e cancelamento de cada grant, reinício do processo e renovação, reprodução de uma faixa completa com o Spotify oficial ausente, permissão SAF revogada, troca de fones e rede, pausa por chamada, retorno da tela bloqueada e instalação em aparelho de páginas de 16 KiB. Nunca registrar tokens, códigos de autorização ou senhas nos relatórios.

## M2

A execução [46562233532](https://github.com/davijardimn/spotifast/actions/runs/46562233532) aprovou a compilação ARM64, Android Lint, 16 testes Rust e dois testes instrumentados no Android 35. Os testes instrumentados cobrem navegação sem conta, localização dos recursos locais nas configurações, JNI e reprodução local em segundo plano. Login, catálogo autenticado e streaming do Spotify ainda aguardam validação em aparelho com conta autorizada.

O APK direto 0.2.0-dev usa a assinatura da M1 e preserva os dados ao instalar como atualização. O APK do GitHub Actions usa a assinatura de teste do runner.
