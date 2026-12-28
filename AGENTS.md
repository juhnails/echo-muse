# Echo Muse | Guia para continuar o projeto

## Versões e objetivo

Este fork adapta o Echo Muse de nuitsjp para a Echo Show 5 de segunda geração (C76N8S, cronos), com LineageOS 18.1 v0.6, Android 11, ARMv7 e 1 GB de RAM. O objetivo é iniciar a conversa do Muse em português por voz e preservar o pareamento, o avatar e o botão Tap to talk.

- [echo-muse-0.3.2](https://github.com/juhnails/echo-muse/tree/echo-muse-0.3.2) contém o código original do Nitro, commit ff13a78, com o modelo e os testes. É a referência da versão instalada em 28/12/2026, versionCode 5.
- A main contém a 0.3.3, versionCode 6, baseada no original com as melhorias propostas pelo Muse. Leia [docs/LOCAL-WAKE.md](docs/LOCAL-WAKE.md). O teste físico deve comparar Olá Eco, Ei Eco e Eco a 1, 2 e 3 metros.
- Para comparar as duas implementações, use `git fetch origin echo-muse-0.3.2` e `git diff origin/echo-muse-0.3.2 HEAD -- app/src/main/java app/src/test/java`. Preserve as duas linhas de trabalho. A branch de referência inclui o ZIP do modelo. A main inclui o mesmo modelo em app/src/main/assets.

## Como o áudio funciona

O pacote é jp.nuits.echomuse. Em app/src/main/java/jp/nuits/echomuse, consulte estes arquivos.

- ui/MainActivity.kt contém Ativação, os seletores Hey Muse, Eco e Muse e o teste de 10 segundos. O botão Salvar registra a escolha. Voltar descarta o rascunho.
- service/AudioCaptureLoop.kt recebe PCM mono a 24 kHz. O ganho do detector atua sobre uma cópia dos dados. A chamada usa o áudio original. A ativação depende de espera, pareamento, microfone disponível e ausência de chamada ou bloqueio.
- service/LocalWake.kt usa Vosk Android 0.3.75, JNA 5.18.1 e o modelo português small-pt-0.3. A 0.3.2 usa reconhecimento a 24 kHz e resultado final com confiança mínima de 0,90. A 0.3.3 converte para 16 kHz e também aceita resultados parciais estáveis.
- service/EchoMuseService.kt controla chamadas e preferências. O detector original Hey Muse vem de muse-gadget-android v0.4.0. Mantenha o caminho comum de início da conversa e a proteção contra eventos atrasados.

## Evidência e próximos testes

O Samsung A22 e a Echo reconheceram a fala pelo botão, mas tiveram dificuldade com Hey Muse. Na Echo, o teste local da 0.3.2 com ganho automático até 16× reconheceu Eco em duas de três tentativas. A amostra sintética passou. Em uso posterior, os contadores registraram início de chamada e 189 blocos descartados em 18.449 oferecidos. A 0.3.2 passou em 44 testes unitários.

1. Compare as versões com a mesma distância e o mesmo modo de microfone. Na tela Ativação, faça dois segundos de silêncio e diga a palavra uma vez a cada aviso. O teste local não inicia chamadas.
2. Teste palavras parecidas, fala contínua e ruído ambiente. Registre acertos e falsas ativações. Na 0.3.3, verifique especialmente se os resultados parciais iniciam chamadas involuntárias.
3. Com autorização para uma chamada real, salve a escolha, volte ao relógio e diga Olá Eco com uma pausa. Confirme o início da conversa, a resposta e o retorno à espera. Teste o botão de privacidade e a liberação do microfone com a ativação desligada.
4. Use `adb devices -l` e selecione a Echo pelo identificador. Para ler os contadores, use `adb -s SERIAL shell 'dumpsys activity service jp.nuits.echomuse/.service.EchoMuseService | grep WakeStats'`. Evite registrar áudio, conteúdo de conversas ou credenciais.

## Compilação e publicação

Use JDK 17 ou 21, Android SDK 35 e o Gradle Wrapper. No Windows, use gradlew.bat. Em Linux, execute `bash ./gradlew :app:testDebugUnitTest :app:assembleDebug`.

Para obter um APK atualizável, execute **Build Echo Muse APK** em Actions na main. O workflow também roda quando seu próprio arquivo muda. A compilação e a assinatura são jobs separados. Baixe **Echo-Muse-signed-APK** em até três dias. O artefato intermediário usa uma chave de teste. Preserve os secrets de assinatura existentes e nunca inclua a chave ou a senha no repositório.

Confira o pacote, o versionCode e o certificado antes de instalar. Use `apksigner verify --print-certs EchoMuse.apk`. O SHA-256 esperado do certificado é `2d2a3ba01172765d93018f25cffbb677785badd32a0ab1990b6ea1ecd633ef4d`. Em uma atualização autorizada, use `adb -s SERIAL install -r EchoMuse.apk` para preservar dados e pareamento. Evite desinstalar ou apagar dados. Incremente o versionCode em novas versões.
