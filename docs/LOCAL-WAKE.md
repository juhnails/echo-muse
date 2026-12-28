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
