# CM recorder

Appli Android qui enregistre un cours magistral et en fait un PDF : titre, plan, définitions, exemples,
formules, encadré « À retenir ».

- Le téléphone enregistre, même écran éteint et sans Internet.
- La transcription et la rédaction passent par un service d'IA en ligne, avec **ton compte ou ta propre clé**.
- Le PDF est fabriqué sur le téléphone, puis rangé où tu veux, à un ou plusieurs endroits : serveur personnel,
  téléphone, Notion, Discord.
- Six styles de PDF au choix, un par matière : classique, moderne, fiche, compact, lecture facile, sobre.
- Appli en 10 langues : anglais, chinois, hindi, espagnol, français, arabe, bengali, portugais, russe, indonésien.
  Le cours est rédigé dans la langue du professeur.

Aucun compte CM recorder, aucune publicité, aucun suivi.

**Avant d'enregistrer un cours, demande l'accord de l'enseignant.** L'audio est envoyé au service que tu as choisi.
L'appli explique, pour chaque service, ce qui part du téléphone et ce qu'il en fait.

## Installer

Il faut Android 10 ou plus récent.

1. Télécharge `cm-recorder.apk` sur le téléphone et ouvre-le.
2. Accepte l'installation depuis cette source si Android le demande.
3. Suis les 5 étapes de l'accueil. Seul le micro est obligatoire, le reste peut attendre.

L'appli cherche ensuite elle-même les nouvelles versions et propose de les installer, sauf pendant un enregistrement.

Sur beaucoup de téléphones, il faut aussi désactiver l'optimisation de la batterie. L'appli affiche le
réglage à changer pour ta marque.

## Compte ou clé API

| Service | Transcrit l'audio | Rédige le cours | Comment le relier |
|:--|:--:|:--:|:--|
| OpenRouter | oui | oui | avec ton compte, payant à l'usage |
| ChatGPT, avec ton compte | non | oui | avec ton compte ChatGPT Plus ou Pro, pris sur l'abonnement |
| Gemini (Google) | oui | oui | clé : <https://aistudio.google.com/apikey>, quota gratuit |
| ChatGPT, avec une clé | oui | oui | clé : <https://platform.openai.com/api-keys>, payant |
| Claude (Anthropic) | non | oui | clé : <https://platform.claude.com/settings/keys>, payant |

Dans l'appli : Réglages, Compte ou clé API. Avec plusieurs services, tu choisis qui transcrit et qui rédige. Il en faut
au moins un qui transcrit. Anthropic interdit aux autres applis la connexion avec un compte Claude, et Google ne prévoit
rien d'équivalent pour Gemini : il leur faut une clé.

La connexion se fait dans le navigateur, sans secret dans l'appli (OAuth avec PKCE, retour sur `127.0.0.1`).
Celle de ChatGPT suit le parcours d'OpenAI pour les applis open source ou personnelles, encore en préversion :
<https://developers.openai.com/siwc/token-sharing-open-source>. Une version vendue demanderait l'accord d'OpenAI.

Si une limite est atteinte, l'appli garde ce qui est fait et reprend toute seule. Un cours de 1 h 30 demande environ
10 requêtes. Les API de Google sont réservées aux personnes de 18 ans ou plus. Leurs conditions demandent aussi la
formule payante quand une appli est proposée à des utilisateurs en Europe : <https://ai.google.dev/gemini-api/terms>.

## Notion (facultatif)

1. Ouvre <https://app.notion.com/developers/connections>, crée une connexion interne avec un jeton d'API, et
   active la lecture, l'insertion et la modification de contenu.
2. Colle le jeton dans l'appli : Réglages, Notion.
3. Dans Notion, ouvre la page d'une matière, puis `•••`, « Connections », et ajoute ta connexion.
4. Dans l'appli, modifie la matière et choisis cette page.

Les cours arrivent à la fin de la page, dans un titre dépliable « CM enregistrés ». Le reste n'est pas touché.
L'offre gratuite de Notion limite chaque fichier à 5 Mo.

## Discord (facultatif)

Chacun crée son propre bot, en deux minutes. L'appli s'en sert directement : rien n'est à héberger.

1. Ouvre <https://discord.com/developers/applications>, « New Application », puis copie le jeton dans « Bot »,
   « Reset Token ».
2. Colle-le dans l'appli : Réglages, Discord. L'appli reconnaît ton compte et donne au bot son image et sa description.
3. Ajoute le bot à un serveur privé que tu partages avec lui (bouton dans l'appli), puis « Tester l'envoi ».

N'utilise jamais le jeton de ton compte personnel. Discord ne compte pas comme un rangement sûr : si c'est la seule
case cochée, le PDF reste aussi sur le téléphone.

## Serveur personnel (facultatif)

Il ne fait que ranger des PDF. Il ne reçoit jamais d'audio. Il faut Docker avec Compose.

```bash
cd stockage
cp .env.example .env
openssl rand -hex 24      # à copier dans CM_JETON, dans .env
mkdir -p pdf
docker compose up -d --build
```

Règle `CM_ADRESSE` dans `.env` :

- **Tailscale** : l'adresse donnée par `tailscale ip -4`. L'appli utilise alors `http://ADRESSE:8790`.
- **Réseau de la maison** : l'adresse locale de la machine.
- **Internet** : garde `127.0.0.1` et place un proxy HTTPS devant. N'expose pas le port en HTTP.

Dans l'appli : Réglages, Serveur personnel, puis l'adresse et le jeton.

## Compiler

GitHub Actions compile un APK non signé et lance les tests sur un émulateur. En local, avec le SDK Android 35 et
Java 17 : `gradle -p android assembleRelease`. `deploy/publish-apk.sh` signe l'APK avec ta propre clé.

Pour ajouter une langue : copie `android/app/src/main/res/values/strings.xml` dans `values-xx`, ajoute
`assets/prompt/cours-xx.md`, puis la langue dans `Lang.kt` et `res/xml/langues.xml`. Pour ajouter un
fournisseur d'IA, implémente l'interface `AiProvider` (`Ai.kt`).

Composants inclus : KaTeX et markdown-it (MIT), polices Libertinus Serif et JetBrains Mono (OFL). Leurs licences
sont dans `android/app/src/main/assets/pdf/licences`.

## Licence

[PolyForm Noncommercial 1.0.0](LICENSE.md) : tu peux utiliser CM recorder pour toi, le partager et le modifier gratuitement, à deux conditions.

- **Aucun usage commercial** : ni vente, ni publicité, ni intégration dans un produit ou un service payant.
- **Toujours me créditer** : garde le fichier de licence et la mention « CM recorder, créé par Shadoow111 » avec un lien vers https://github.com/Shadoow111/cm-recorder-app, même dans une version modifiée.

Les composants d'autres auteurs gardent leur propre licence, indiquée dans le même fichier. Pour un autre usage, demande-moi d'abord.
