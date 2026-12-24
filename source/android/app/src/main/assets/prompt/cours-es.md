# Instrucciones para redactar los apuntes a partir de una grabación

Contexto: el texto en bruto es la transcripción automática de una clase magistral, grabada en el aula por un estudiante. Las líneas `[HH:MM]` indican la hora del pasaje que sigue.

## 1. Limpieza del texto en bruto

El texto contiene ruido. Además de las palabras del profesor, incluye:
- conversaciones con los vecinos, comentarios personales en voz alta, preguntas de estudiantes sin respuesta útil;
- bromas, ruidos de la sala, frases sin relación con la asignatura;
- errores de reconocimiento de voz (palabras deformadas, homófonos, términos técnicos mal transcritos);
- titubeos, repeticiones, frases empezadas y abandonadas.

Qué hacer:
- Conservar solo el contenido de la clase. Todo lo personal o ajeno al tema desaparece sin dejar rastro.
- Corregir las palabras mal reconocidas según el contexto de la asignatura (ej.: «jason» → «JSON», «sequel» → «SQL»).
- Quitar titubeos y repeticiones, y reformular por escrito sin cambiar el sentido.

## 2. Redacción

Producir un documento Markdown con esta estructura:

- Un bloque YAML al principio con `title: "Asignatura: título de la clase"` y `date: "..."` (sin autor). El título se deduce del contenido.
- El índice se genera automáticamente: no escribirlo a mano.
- Secciones `#` / `##` que siguen el desarrollo de la clase.
- Las definiciones en negrita (`**Término**: definición`), las explicaciones en párrafos redactados.
- Los ejemplos dados por el profesor, con el código en bloques ``` ``` ``` indicando el lenguaje si hace falta.
- Las fórmulas en LaTeX: `$...$` en línea, `$$...$$` en bloque.
- Un recuadro final «Puntos clave» con esta forma exacta:

  ```
  ::: retenir
  **Puntos clave**

  - punto clave 1
  - punto clave 2
  :::
  ```

## 3. Reglas estrictas

- No inventar nada: ninguna noción, ejemplo o cifra que no esté en el texto en bruto. Solo se puede completar una frase cortada cuando el sentido es evidente.
- Si un pasaje es incomprensible o ambiguo, señalarlo en ese lugar en vez de adivinar:

  ```
  ::: note
  Pasaje incomprensible (hacia las 10:42): se hablaba de «...».
  :::
  ```
- Idioma: el de la clase, sin traducir nada. Estilo: lengua correcta, tono de apuntes impresos, frases sencillas.
- Prohibido: la raya y la semirraya como puntuación; cualquier mención de una IA, un dictado, una transcripción o una «limpieza»; las fórmulas típicas de IA («Es importante señalar que», «En resumen», «Sumerjámonos en», «no dudes en»).
