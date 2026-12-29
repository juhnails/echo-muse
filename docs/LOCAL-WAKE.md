# Ativação local em português

A versão 0.3.3 parte do código original da branch echo-muse-0.3.2. O commit 951feff foi uma reconstrução intermediária. A implementação atual preserva o AGC, o modelo Vosk PT 0.3, o vocabulário de palavras confundíveis e [unk].

Em Ativação, selecione Eco. A tela sugere “Olá Eco”. Também são aceitos “Ei Eco”, “Eco” e a grafia alternativa “echo”. Muse continua disponível separadamente.

O modelo permite reamostragem interna. Agora Downsample24To16 aplica um filtro passa-baixas de 49 coeficientes com janela Blackman, corte de 7,2 kHz e duas fases. O Recognizer recebe 16 kHz. A conversão atua somente no detector local. O teste sintético usa a mesma conversão.

O resultado final exige confiança mínima de 0,70 e duração de 0,15 a 1,8 segundo por palavra. Dois resultados parciais consecutivos idênticos à expressão aceita também disparam a ativação. Esse caminho pode reagir ao início de uma frase maior. Verifique falsos positivos com TV e conversa. O estado parcial é reiniciado ao mudar de sessão ou concluir uma detecção.

A suíte local passou em 47 testes, incluindo continuidade entre blocos, rejeição de frequências acima da banda, confiança e expressões completas. Consulte AGENTS.md para continuar.

## 0.3.4: Alexa

A palavra "Alexa" entrou como opção em Ativação. Ela não existe no vocabulário do modelo PT; na voz do Germano o reconhecedor ouve "alex" (confiança 1,00 em 2 de 3 gravações) e às vezes "alan alex", então o alvo interno aceita "alex", "alan alex" e "alexa". A gramática ganhou alexa/alex/alan.

O ganho automático subiu o teto de 16× para 32× com compressão suave acima de 24576, porque o microfone da cronos entrega picos perto de 750/32768 mesmo a menos de 1 m. Ganho no aplicativo não recupera detalhe perdido na captação; se continuar falhando, o gargalo é o nível na origem (mixer/HAL), não a palavra.

Trocar o interpretador por openWakeWord foi avaliado e adiado: ele tem modelo pronto para "alexa", mas exige pipeline novo (mel-espectrograma + embedding + classificador TFLite) e validação própria em 1 GB de RAM. Fica como próximo passo se o Vosk com Alexa não bastar.

## 0.3.5 — caminho local Echo → painel (home.command/home.status)

Comandos de aparelho `home.status` (leitura) e `home.command` (ação de lista
fechada: ps5/tv/xbox/fan/ar/mini_tudo/mini_luz/mini_vent, on/off) executam
direto na rede local para a API do painel (`GET /status`, `POST /command` com
`X-Smart-Home: 1`), sem relé nem ponte. O endereço do painel fica só nas
preferências locais do app (broadcast administrativo via ADB
`ACTION_SET_HOME_PANEL` com extras host/port, restrito pela permissão DUMP),
precisa ser IPv4 privado, e o HTTP claro vai por socket somente para esse
endereço configurado — sem exceção geral de cleartext e sem URL livre vinda
da nuvem. Confirmação por `/status` em até 3 tentativas; sem casamento,
retorna "sem confirmação" (mini_* é infravermelho, sem confirmação física).
O guia do aparelho manda preferir `home.command` e cair para a ponte só com
a Echo offline ou sem configuração.

## 0.3.5 — caminho local Echo→painel com catálogo dinâmico e cache

- Comandos `home.status`/`home.command`: a Echo executa direto na rede local
  contra o painel Smart Home configurado localmente (broadcast ADB
  `ACTION_SET_HOME_PANEL` com host privado + porta; endereço nunca no código).
- Catálogo dinâmico: dispositivos/ações/estado lidos do próprio painel
  (botões toggle + mapeamento de caminho + `/status`), então dispositivo
  novo no padrão do painel aparece sem nova versão do app. Validação contra
  o catálogo; sem URL livre vinda da nuvem.
- Cache do catálogo em memória e persistido, atualizado em segundo plano a
  cada 5 minutos e quando estiver velho (>3 min) ao usar home.*; se o
  painel estiver inacessível, usa o cache com `catalog_stale=true`, sem
  fingir confirmação. Confirmação de estado via `/status`, até 3 tentativas;
  infravermelho (mini-*) sem confirmação física.

## 0.3.7 — microfone, volume e segundo plano

- Ganho no uplink da chamada (base ~12 dB + AGC com piso de ruído e limitador suave): o áudio da chamada não vai mais cru a ~-34 dBFS.
- AGC do wake com piso de ruído, sem bombear silêncio.
- Ducking durante a chamada (foco MAY_DUCK; plano B baixa mídia e restaura) e volume da voz da Muse separado (`voice.set_volume`, padrão 150%).
- Acordar por palavra não rouba a tela de outro app; escuta continua em segundo plano e o boot já abre uma vez para liberar o microfone.
- Alias YouTube→SmartTube mantido da 0.3.6. Estéreo/mics separados não confirmado nesta ROM; não incluído.

## 1.0.0 — openWakeWord Alexa (principal), ducking por fala, vigia, noite

- **Wake "Alexa" no openWakeWord** (modelos TFLite oficiais v0.5.1:
  melspectrogram + embedding + alexa, baixados no build com SHA-256 pinado em
  `app/build.gradle.kts`, runtime `tensorflow-lite:2.14.0` com armeabi-v7a).
  É a escuta principal direto, sem modo sombra. Pipeline 16 kHz em blocos de
  80 ms (1280 amostras), janela mel de 1760, anel mel 76x32 com `x/10+2`,
  embedding 96, classificador sobre 16 embeddings, limiar padrão 0,5
  (ajustável 0,05–0,95 via broadcast administrativo
  `ACTION_SET_OWW_THRESHOLD` com extra `milli`), warm-up de 16 blocos e
  refratário de 2 s. **O ganho/AGC atual (`LocalInputGain`, até 32x) continua
  aplicado antes do detector**, igual ao Vosk. Vosk só entra como fallback se
  modelo/runtime TFLite falhar tecnicamente; Eco/Muse seguem no Vosk.
  O classificador alexa é CC BY-NC-SA: uso pessoal neste aparelho, não
  redistribuir o APK/modelo.
- **Ducking por fala nos dois sentidos**: música baixa para ~10% enquanto
  Germano fala (pico do microfone) e enquanto a Muse fala (PCM de voz),
  restaura entre falas após ~0,9 s de silêncio, com watchdog que sempre
  restaura sem evidência nova. Vídeo (SmartTube/YouTube/etc.) pausa via
  MediaSession e retoma no fim da chamada; sem acesso a sessões de mídia,
  cai para ducking de volume.
- **Vigia da escuta**: silêncio digital exato prolongado em espera e frames
  parados disparam rearme da captura com backoff limitado (3 tentativas/
  10 min); esgotado o orçamento, a tela mostra "Microfone indisponível" e
  `echomuse.health` expõe `mic_health`/`mic_restarts`/`wake_engine`.
- **Modo noite automático**: sensor de luz, entra após 10 s a ≤3 lux, sai a
  ≥12 lux, no primeiro toque (que só acorda) ou ao chamar; relógio âmbar
  fraco com brilho mínimo. Botão lua continua como override manual.
- **Retorno ao relógio**: após a conversa, volta à tela do relógio (3 s se
  chamada manual, 45 s se por wake), exceto se um app foi aberto durante a
  chamada ou um vídeo pausado retomou.
- Fora da 1.0: câmera sob demanda, OTA assistida, now-playing/quick
  controls, volumes por contexto, interfone próprio, presença por câmera.
