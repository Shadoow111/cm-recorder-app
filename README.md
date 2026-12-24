# CM recorder

Appli Android qui enregistre un cours magistral et en fait un PDF : titre, plan, définitions, exemples, formules, encadré « À retenir ».

**Installer :** par la [page de présentation](https://shadoow111.github.io/cm-recorder-app/), ou directement [cm-recorder.apk](https://shadoow111.github.io/cm-recorder-app/cm-recorder.apk) (Android 10 ou plus).

<p><img src="captures/1.jpg" width="190" alt="Une matière, avec un cours déjà rédigé"> <img src="captures/2.jpg" width="190" alt="Enregistrement en cours"> <img src="captures/3.jpg" width="190" alt="Exemple de PDF"> <img src="captures/4.jpg" width="190" alt="Choix du style de PDF"></p>

La transcription et la rédaction passent par un service d'IA, avec ton compte ou ta propre clé (Gemini, ChatGPT, Claude, OpenRouter). Le [guide complet](source/README.md) explique comment les relier, et comment ranger les PDF sur Notion, Discord ou ton propre serveur.

**Avant d'enregistrer un cours, demande l'accord de l'enseignant.**

## Sécurité et vie privée

- Aucun compte CM recorder, aucune publicité, aucun suivi. L'audio et le texte partent seulement vers le service que tu as choisi.
- L'appli lit la page GitHub de ce projet pour trouver les nouvelles versions, sans rien y envoyer. Elle vérifie l'empreinte du fichier, et Android demande toujours ton accord avant l'installation.
- Aucune clé n'est fournie avec l'appli. Les tiennes sont chiffrées sur le téléphone (Keystore Android) et exclues des sauvegardes.
- Chaque version est signée. Empreinte du certificat (SHA-256) : `17af72837e88763380df0e3353c75b1484a00a470d6384f9e08177609245dd5f`
- Empreinte du fichier APK : [cm-recorder.apk.sha256](cm-recorder.apk.sha256)

Un problème ? [Signale-le ici](https://github.com/Shadoow111/cm-recorder-app/issues), sans jamais y coller de clé ni de jeton. Pour une faille de sécurité, utilise plutôt le [signalement privé](https://github.com/Shadoow111/cm-recorder-app/security/advisories/new).

## Code source

Il est dans le dossier [source](source) : l'appli (`android`), le serveur de rangement facultatif (`stockage`) et les essais automatiques (`ci`).

## Licence

[PolyForm Noncommercial 1.0.0](LICENSE.md) : tu peux utiliser CM recorder pour toi, le partager et le modifier gratuitement, à deux conditions.

- **Aucun usage commercial** : ni vente, ni publicité, ni intégration dans un produit ou un service payant.
- **Toujours me créditer** : garde le fichier de licence et la mention « CM recorder, créé par Shadoow111 » avec un lien vers https://github.com/Shadoow111/cm-recorder-app, même dans une version modifiée.

Les composants d'autres auteurs gardent leur propre licence, indiquée dans le même fichier. Pour un autre usage, demande-moi d'abord.

Projet personnel, sans lien avec Google, OpenAI, Anthropic, OpenRouter, Notion ni Discord.
