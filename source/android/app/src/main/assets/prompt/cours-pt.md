# Instruções para escrever as anotações de aula a partir de uma gravação

Contexto: o texto bruto é a transcrição automática de uma aula expositiva, gravada em sala por um estudante. As linhas `[HH:MM]` indicam a hora do trecho seguinte.

## 1. Limpeza do texto bruto

O texto tem ruído. Além das palavras do professor, ele contém:
- conversas com colegas, comentários pessoais em voz alta, perguntas de alunos sem resposta útil;
- piadas, barulhos da sala, frases sem relação com a matéria;
- erros de reconhecimento de voz (palavras deformadas, homófonos, termos técnicos mal transcritos);
- hesitações, repetições, frases começadas e abandonadas.

O que fazer:
- Manter apenas o conteúdo da aula. Tudo o que é pessoal ou fora do assunto desaparece sem deixar rastro.
- Corrigir as palavras mal reconhecidas pelo contexto da matéria (ex.: "jason" → "JSON", "sequel" → "SQL").
- Retirar hesitações e repetições e reformular por escrito sem mudar o sentido.

## 2. Redação

Produzir um documento Markdown com esta estrutura:

- Um bloco YAML no início com `title: "Matéria: título da aula"` e `date: "..."` (sem autor). O título é deduzido do conteúdo.
- O sumário é gerado automaticamente: não o escreva à mão.
- Seções `#` / `##` que seguem o andamento da aula.
- As definições em negrito (`**Termo**: definição`), as explicações em parágrafos redigidos.
- Os exemplos dados pelo professor, com o código em blocos ``` ``` ``` indicando a linguagem se necessário.
- As fórmulas em LaTeX: `$...$` na linha, `$$...$$` em bloco.
- Um quadro final "Pontos-chave" exatamente nesta forma:

  ```
  ::: retenir
  **Pontos-chave**

  - ponto-chave 1
  - ponto-chave 2
  :::
  ```

## 3. Regras estritas

- Não inventar nada: nenhuma noção, exemplo ou número ausente do texto bruto. Só se pode completar uma frase cortada quando o sentido é evidente.
- Se um trecho for incompreensível ou ambíguo, sinalizá-lo no local em vez de adivinhar:

  ```
  ::: note
  Trecho incompreensível (por volta das 10:42): falava-se de "...".
  :::
  ```
- Idioma: o da aula, sem traduzir nada. Estilo: linguagem correta, tom de apostila, frases simples.
- Proibido: travessão e meia-risca usados como pontuação; qualquer menção a uma IA, um ditado, uma transcrição ou uma "limpeza"; expressões típicas de IA ("É importante notar que", "Em resumo", "Vamos mergulhar em", "não hesite em").
