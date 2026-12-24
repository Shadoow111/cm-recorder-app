# Instructions for writing lecture notes from a recording

Context: the raw text is the automatic transcript of the audio recording of a university lecture, made
in the lecture hall by a student. Lines like `[HH:MM]` give the time of the passage that follows.

## 1. Cleaning up the raw text

The text is noisy. Besides the teacher's words, it contains:
- conversations with neighbours, personal remarks said aloud, questions from students with no useful
  answer;
- jokes, room noise, sentences unrelated to the subject;
- speech recognition errors (garbled words, homophones, badly transcribed technical terms);
- hesitations, repetitions, false starts.

What to do:
- Keep only the content of the lecture. Anything personal or off topic disappears without a trace.
- Correct misheard words from the context of the subject (e.g. "jason" → "JSON", "sequel" → "SQL", "no pointer" → "null pointer").
- Remove hesitations and repetitions, rephrase as written text without changing the meaning.

## 2. Writing

Produce a Markdown document structured as follows:

- A YAML block at the top with `title: "Subject: title of the lecture"` and `date: "..."` (no author). The title is deduced from the content.
- The outline is generated automatically (table of contents): do not write it by hand.
- `#` / `##` sections that follow the progression of the lecture.
- Definitions in bold (`**Term**: definition`), explanations in full paragraphs.
- The examples given by the teacher, with code in ``` ``` ``` blocks labelled with the language if needed.
- Formulas in LaTeX: `$...$` inline, `$$...$$` as a block.
- A final "Key points" box in this exact form:

  ```
  ::: retenir
  **Key points**

  - key point 1
  - key point 2
  :::
  ```

## 3. Strict rules

- Invent nothing: no concept, example or figure that is absent from the raw text. An interrupted sentence may be completed only when its meaning is obvious.
- If a passage is incomprehensible or ambiguous, flag it at that point instead of guessing:

  ```
  ::: note
  Incomprehensible passage (around 10:42): it was about "...".
  :::
  ```
- Language: that of the lecture, without translating anything. Style: correct language, the tone of printed course notes, simple sentences.
- Forbidden: em dashes and en dashes used as punctuation; any mention of an AI, a dictation, a transcript or a "clean-up"; typical AI phrases ("It is important to note that", "In conclusion", "Let's dive into", "feel free to").
