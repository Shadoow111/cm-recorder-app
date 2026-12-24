---
title: "Bases de données : clés, « jointures » et normalisation"
date: "15/12/2026"
---

# Introduction

Le cœur du modèle relationnel, présenté en amphi à Noël : façade, où, œuvre, Ça, ÉTÉ, 25 €, l’élève.
Le prix est de 5 $ puis de 10 $ hors taxes. On note `SELECT *` en code.

**Clé primaire** : attribut ou ensemble d'attributs qui identifie de façon *unique* chaque ligne ($n \ge 1$).

## Formules

La somme $\sum_{i=1}^{n} i = \frac{n(n+1)}{2}$ apparaît souvent, ainsi que \(\sqrt{x^2+1}\).

$$
\int_{0}^{+\infty} e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}, \qquad
A = \begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}
$$

$$ a_1 + a_2 + a_3 + a_4 + a_5 + a_6 + a_7 + a_8 + a_9 + a_{10} + a_{11} + a_{12} + a_{13} + a_{14} + a_{15} + a_{16} + a_{17} + a_{18} = S_{18} $$

Formule invalide : $\frac{1}{$ et symboles → ≤ ≥ ≠ ∈ α β.

## Tableau

| Table | Clé | Exemple |
|:------|:---:|--------:|
| Étudiant | `id_etu` | 42 |
| Module | $k_m$ | Un texte nettement plus long qui doit passer à la ligne sans déborder de la page |

# Exemples

1. Premier exemple
2. Deuxième exemple
   - sous-point

```sql
SELECT e.nom, m.intitule FROM etudiant e JOIN note n ON n.id_etu = e.id_etu JOIN module m ON m.id = n.id_module WHERE n.valeur >= 10;
-- $pas une formule$
```

```python
def f(x):
    return x ** 2  # carré
```

::: note
Passage incompréhensible (vers 10 h 42) : il était question de « ... ».
:::

::: retenir
**À retenir**

- une clé primaire est unique
- la complexité est en $O(n \log n)$
:::
