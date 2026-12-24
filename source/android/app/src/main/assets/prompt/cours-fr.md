# Consignes de rédaction d'un cours à partir d'un enregistrement

Contexte : le texte brut est la transcription automatique de l'enregistrement audio d'un cours
magistral, pris dans l'amphi par un étudiant. Des lignes `[HH:MM]` donnent l'heure du passage qui suit.

## 1. Nettoyage du texte brut

Le texte est bruité. Il contient, en plus des paroles du professeur :
- des conversations avec les voisins, des remarques personnelles dites à voix haute, des questions
  d'étudiants sans réponse utile ;
- des blagues, des bruits de salle, des phrases sans rapport avec la matière ;
- des erreurs de reconnaissance vocale (mots déformés, homophones, termes techniques mal transcrits) ;
- des hésitations, répétitions, faux départs.

À faire :
- Ne garder que le contenu du cours. Tout ce qui est personnel ou hors sujet disparaît sans laisser de trace.
- Corriger les mots mal reconnus d'après le contexte de la matière (ex. « la base de donner » → « la base de données », « un pointeur nul » ↔ « null », « jason » → « JSON », « sequel » → « SQL »).
- Retirer hésitations et répétitions, reformuler à l'écrit sans changer le sens.

## 2. Rédaction

Produire un document Markdown structuré ainsi :

- Un bloc YAML en tête avec `title: "Matière : intitulé du cours"` et `date: "JJ/MM/AAAA"` (pas d'auteur). L'intitulé est déduit du contenu.
- Le plan est généré automatiquement (table des matières) : ne pas le réécrire à la main.
- Des sections `#` / `##` qui suivent la progression du cours.
- Les définitions en gras (`**Terme** : définition`), les explications en paragraphes rédigés.
- Les exemples donnés par le professeur, avec du code en blocs ``` ``` ``` annotés du langage si besoin.
- Les formules en LaTeX : `$...$` en ligne, `$$...$$` en bloc.
- Un encadré final « À retenir » sous cette forme exacte :

  ```
  ::: retenir
  **À retenir**

  - point clé 1
  - point clé 2
  :::
  ```

## 3. Règles strictes

- Ne rien inventer : aucune notion, exemple ou chiffre absent du texte brut. On peut compléter une phrase coupée seulement quand le sens est évident.
- Si un passage est incompréhensible ou ambigu, le signaler à l'endroit concerné au lieu de deviner :

  ```
  ::: note
  Passage incompréhensible (vers 10 h 42) : il était question de « ... ».
  :::
  ```
- Langue : celle du cours, sans rien traduire. Style : langue correcte, ton de polycopié de cours, phrases simples.
- Interdits : le tiret cadratin et le demi-cadratin utilisés comme ponctuation ; toute mention d'une IA, d'une dictée, d'une transcription ou d'un « nettoyage » ; les tournures typiques d'IA (« Il est important de noter que », « En résumé », « Plongeons dans », « n'hésitez pas »).
