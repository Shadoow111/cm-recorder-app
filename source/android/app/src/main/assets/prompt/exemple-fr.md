---
title: "Bases de données : clés et jointures"
lang: "fr"
---

# Le modèle relationnel

Une base relationnelle range les données dans des tables. Chaque ligne décrit un objet, chaque colonne une propriété.

**Clé primaire** : attribut, ou ensemble d'attributs, qui identifie chaque ligne de façon unique.

**Clé étrangère** : attribut qui renvoie à la clé primaire d'une autre table.

## Exemple

| Table | Clé primaire | Lignes |
|:------|:------------:|-------:|
| Étudiant | `id_etu` | 120 |
| Note | `id_note` | 840 |

## Combien de lignes ?

Le produit de deux tables de $n$ et $m$ lignes en compte $n \times m$. La moyenne des notes vaut :

$$
\bar{x} = \frac{1}{n} \sum_{i=1}^{n} x_i
$$

# Les jointures

Une jointure rapproche les lignes de deux tables qui partagent une même valeur.

1. Choisir les tables à relier.
2. Écrire la condition de jointure.
3. Garder seulement les colonnes utiles.

```sql
SELECT e.nom, n.valeur
FROM etudiant e JOIN note n ON n.id_etu = e.id_etu;
```

::: note
Sans condition de jointure, on obtient toutes les combinaisons possibles.
:::

::: retenir
**À retenir**

- Une clé primaire est unique et jamais vide.
- Une clé étrangère relie deux tables.
- Une jointure a toujours besoin d'une condition.
:::
