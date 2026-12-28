# Ativação local em português

A versão 0.3.3 parte do código original da branch echo-muse-0.3.2. O commit 951feff foi uma reconstrução intermediária. A implementação atual preserva o AGC, o modelo Vosk PT 0.3, o vocabulário de palavras confundíveis e [unk].

Em Ativação, selecione Eco. A tela sugere “Olá Eco”. Também são aceitos “Ei Eco”, “Eco” e a grafia alternativa “echo”. Muse continua disponível separadamente.

O modelo permite reamostragem interna. Agora Downsample24To16 aplica um filtro passa-baixas de 49 coeficientes com janela Blackman, corte de 7,2 kHz e duas fases. O Recognizer recebe 16 kHz. A conversão atua somente no detector local. O teste sintético usa a mesma conversão.

O resultado final exige confiança mínima de 0,70 e duração de 0,15 a 1,8 segundo por palavra. Dois resultados parciais consecutivos idênticos à expressão aceita também disparam a ativação. Esse caminho pode reagir ao início de uma frase maior. Verifique falsos positivos com TV e conversa. O estado parcial é reiniciado ao mudar de sessão ou concluir uma detecção.

A suíte local passou em 47 testes, incluindo continuidade entre blocos, rejeição de frequências acima da banda, confiança e expressões completas. Consulte AGENTS.md para continuar.
