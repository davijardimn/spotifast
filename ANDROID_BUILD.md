# Compilação e instalação

No celular, baixe Spotifast-arm64.apk da branch android-builds do fork. O arquivo exige Android 8 ou posterior e ABI arm64-v8a. É uma prévia com assinatura de desenvolvimento. Na aba Conta, o Client ID pessoal usa a URI registrada http://127.0.0.1:8989/login. O botão de reprodução abre uma segunda autorização no navegador. Senhas são digitadas na página do Spotify.

O workflow Android ARM64 executa a cada push em android-port, gera o artefato Spotifast-arm64-debug e declara workflow_dispatch. O GitHub exige o workflow na branch padrão para oferecer o disparo manual via interface. A branch padrão continua reservada ao desktop. A chave de debug gerada em runners efêmeros pode mudar entre execuções. Instalações assinadas com chaves diferentes não podem atualizar uma à outra mantendo os dados.

Para reproduzir em um executor Linux x86_64, use o JDK 21, Gradle 8.11.1, plataforma Android 35, Build Tools 35.0.0, NDK 27.3.13750724 e Rust definido em rust-toolchain.toml. No ambiente preparado:

```bash
cd /workspace/spotifast
source /workspace/work/spotifast-android/android-env.sh
rustup target add aarch64-linux-android
cargo test --locked --manifest-path android/native/Cargo.toml
gradle -p android :app:assembleDebug :app:lintDebug
```

O Gradle chama android/build-native.sh antes de empacotar e inclui a biblioteca sob lib/arm64-v8a. O APK é gerado em android/app/build/outputs/apk/debug/. O CI instala o Gradle fixado. O APK publicado pelo executor local foi montado com javac, D8, aapt2, zipalign e apksigner do SDK. A chave local de teste fica fora do repositório.
