# SMP : le protocole du millionnaire socialiste

Alice a un secret `x`, Bob un secret `y`. Le SMP leur permet de savoir si `x = y` **sans envoyer ni `x` ni `y`**.
Dans notre messagerie, il sert à vérifier l'identité de l'interlocuteur et à détecter un homme du milieu.

Implémentation : `SMP.java`, qui s'appuie sur la classe `SM` de la bibliothèque `otr4j` 0.23.

## Bibliothèque utilisée

Le protocole SMP s'appuie sur la bibliothèque **otr4j 0.23**, fournie dans le sous-dossier `lib/`. Elle effectue les calculs et vérifie les preuves ZKP. Il n'y a rien d'autre à télécharger, mais le `.jar` doit être indiqué à la compilation et au lancement (voir la fin de ce document).

## 1. Notations

| Notation | Signification |
|---|---|
| `p`, `q` | grand nombre premier (1536 bits), et `q = (p-1)/2` |
| `G1` | générateur public (égal à 2), d'ordre `q` |
| `x`, `y` | secrets d'Alice et de Bob, hachés avec les clés publiques de la session |
| `a2`, `a3` | nombres aléatoires d'Alice |
| `b2`, `b3` | nombres aléatoires de Bob |
| `r`, `s` | nombres aléatoires d'Alice et de Bob, pour cacher `x` et `y` |

Les puissances sont calculées modulo `p`, les exposants modulo `q`. « Diviser » signifie multiplier par l'inverse modulo `p`.

## 2. Les calculs

### 2.1 Construire g2 et g3 (deux échanges Diffie-Hellman)

```
Alice envoie  G1^a2  et  G1^a3
Bob envoie    G1^b2  et  G1^b3

g2 = (G1^a2)^b2 = (G1^b2)^a2 = G1^(a2·b2)
g3 = (G1^a3)^b3 = (G1^b3)^a3 = G1^(a3·b3)
```

### 2.2 Cacher les secrets

```
Alice :  Pa = g3^r      Qa = G1^r · g2^x
Bob   :  Pb = g3^s      Qb = G1^s · g2^y
```

### 2.3 Diviser

```
Pa/Pb = g3^r / g3^s = g3^(r-s)
Qa/Qb = (G1^r · g2^x) / (G1^s · g2^y) = G1^(r-s) · g2^(x-y)
```

### 2.4 Obtenir Rab

```
Ra  = (Qa/Qb)^a3            calculé par Alice
Rb  = (Qa/Qb)^b3            calculé par Bob
Rab = Ra^b3 = Rb^a3 = (Qa/Qb)^(a3·b3)
```

### 2.5 La vérification

On remplace `Qa/Qb` par son expression :

```
Rab = [ G1^(r-s) · g2^(x-y) ]^(a3·b3)
    = [ G1^(a3·b3) ]^(r-s) · g2^(a3·b3·(x-y))
    = g3^(r-s) · g2^(a3·b3·(x-y))
    = (Pa/Pb) · g2^(a3·b3·(x-y))
```

Donc `Rab = Pa/Pb` **si et seulement si** `g2^(a3·b3·(x-y)) = 1`.
Comme `q` est premier et que `a2`, `b2`, `a3`, `b3` sont non nuls modulo `q`, cela arrive exactement quand `x = y` (modulo `q`).

Si `x ≠ y`, aucun des deux n'apprend la valeur du secret de l'autre.

### 2.6 Exemple avec de petits nombres

Pour comprendre seulement : ces tailles n'offrent aucune sécurité.

`p = 23`, `q = 11`, `G1 = 2`, `a2 = 3`, `a3 = 4`, `b2 = 5`, `b3 = 6`, `r = 7`, `s = 2`, d'où `g2 = 16` et `g3 = 4`.

Secrets identiques (`x = 5`, `y = 5`) :

```
Pa =  8    Qa =  9
Pb = 16    Qb =  1
Qa/Qb = 9
Ra = 6    Rb = 3
Rab = Ra^b3 = Rb^a3 = 12
Pa/Pb = 12
Rab == Pa/Pb  ->  secrets identiques
```

Secrets différents (`x = 5`, `y = 7`) :

```
Pa =  8    Qa =  9
Pb = 16    Qb =  3
Qa/Qb = 3
Ra = 12    Rb = 16
Rab = Ra^b3 = Rb^a3 = 9
Pa/Pb = 12
Rab != Pa/Pb  ->  secrets différents
```

## 3. Les preuves à divulgation nulle de connaissance (ZKP)

Sans preuve, un tricheur pourrait envoyer des valeurs fabriquées. Une preuve ZKP montre qu'une valeur a été **bien calculée**, sans révéler les nombres secrets utilisés.

Le principe est le même pour les trois types :

1. le prouveur tire un nombre au hasard et calcule un **engagement** ;
2. il calcule un **défi** `c = SHA-256(n, engagement)`, où `n` est le numéro de la preuve ;
3. il envoie `c` et une **réponse** `d` ;
4. le vérificateur reconstruit l'engagement avec `c` et `d`, puis vérifie qu'il redonne `c`.

### 3.1 Connaissance d'un exposant (preuve de Schnorr)

« Je connais `e` tel que `h = G1^e`. » Utilisée pour `a2`, `a3`, `b2`, `b3`.

```
Preuve       : k aléatoire,  t = G1^k,  c = H(n, t),  d = k - e·c
Vérification : t' = G1^d · h^c,   accepter si H(n, t') = c
```

### 3.2 Bonne construction du couple (P, Q)

« `P` et `Q` utilisent le même aléa. » Ici pour Alice (Bob fait de même avec `s` et `y`).

```
Preuve       : k1, k2 aléatoires
               t1 = g3^k1,   t2 = G1^k1 · g2^k2
               c  = H(n, t1, t2),   d1 = k1 - r·c,   d2 = k2 - x·c
Vérification : t1' = g3^d1 · Pa^c
               t2' = G1^d1 · g2^d2 · Qa^c
               accepter si H(n, t1', t2') = c
```

### 3.3 Égalité de deux exposants

« L'exposant de `Ra` est le même que celui de `G1^a3`. » Ici pour Alice (Bob fait de même avec `b3`).

```
Preuve       : k aléatoire,  t1 = G1^k,  t2 = (Qa/Qb)^k
               c = H(n, t1, t2),   d = k - a3·c
Vérification : t1' = G1^d · (G1^a3)^c
               t2' = (Qa/Qb)^d · Ra^c
               accepter si H(n, t1', t2') = c
```

## 4. Déroulé d'un échange

Le secret a été convenu à l'avance, en dehors du chat. Toutes les trames passent à l'intérieur du Double Ratchet.

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: SMP1 : G1^a2, G1^a3 + preuves 3.1
    Note over B: vérifie, calcule g2 et g3
    B->>A: SMP2 : G1^b2, G1^b3, Pb, Qb + preuves 3.1 et 3.2
    Note over A: vérifie, calcule g2 et g3
    A->>B: SMP3 : Pa, Qa, Ra + preuves 3.2 et 3.3
    Note over B: vérifie, compare Ra^b3 et Pa/Pb
    B->>A: SMP4 : Rb + preuve 3.3
    Note over A: vérifie, compare Rb^a3 et Pa/Pb
```

Une preuve invalide arrête immédiatement le protocole.

## 5. Protection contre l'homme du milieu

`SMP.java` calcule `x` et `y` avec `SHA-256(clés publiques de la session + secret)`.
Si Mallory fait un échange de clés avec Alice et un autre avec Bob, ils n'ont pas les mêmes clés : `x ≠ y`, et l'authentification échoue même si Mallory recopie toutes les trames. Elle peut en revanche tenter de deviner le secret, à raison d'un essai par échange.

## Référence

[Socialist millionaire problem (Wikipédia)](https://en.wikipedia.org/wiki/Socialist_millionaire_problem)

## Lancer et tester

Depuis le dossier du projet, compiler :

```
javac -encoding UTF-8 -cp "lib/*" -d bin *.java
```

Dans un premier terminal, lancer Bob :

```
java -cp "bin;lib/*" P2PChat bob 5000
```

Dans un second terminal, lancer Alice :

```
java -cp "bin;lib/*" P2PChat alice 5001 localhost:5000
```

Alice tape `/auth tournesol`, puis Bob tape la même commande quand la demande s'affiche.

Sous Linux ou macOS, remplacer `;` par `:`.

(En cas d'erreur `UnsupportedClassVersionError` : les fichiers ont été compilés avec une version de Java plus récente que celle du terminal, par exemple Java 21 dans Eclipse et Java 8 dans `cmd`. Vérifier avec `java -version`. La solution est d'installer un JDK 21 et de le placer en premier dans la variable `Path`, ou d'écrire le chemin complet, entre guillemets, du `java.exe` de Java 21 à la place de `java`. Dans Eclipse, ce chemin se trouve dans *Window > Preferences > Java > Installed JREs*.)
