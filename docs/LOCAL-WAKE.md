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
