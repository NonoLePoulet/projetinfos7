# P2PChat — explication du programme

Ce document explique :
- `P2PChat.java`, un chat en pair à pair (P2P) écrit en Java, sans bibliothèque externe (parties 1 à 8) ;
- `DiffieHellman.java` et `DiffieHellmanJCA.java`, l'échange de clés qui servira plus tard
  à chiffrer le chat (partie 9).

---

## 1. Lancer le programme

```bash
javac -encoding UTF-8 P2PChat.java

# Terminal 1
java P2PChat Alice 5000

# Terminal 2 : Bob écoute sur 5001 et se connecte à Alice
java P2PChat Bob 5001 localhost:5000

# Terminal 3 : Carol se connecte aux deux
java P2PChat Carol 5002 localhost:5000 localhost:5001
```

Arguments : `<pseudo> <port> [hote:port ...]`

| Commande                 | Effet                                   |
|--------------------------|-----------------------------------------|
| `/connect <hote> <port>` | se connecter à un pair en cours de route |
| `/peers`                 | lister les pairs connectés              |
| `/quit`                  | quitter proprement                      |
| tout autre texte         | envoyé à tous les pairs connectés       |

---

## 2. Qu'est-ce que le « pair à pair » ici ?

Dans un chat classique (client/serveur), tout le monde se connecte à **un serveur central**
qui redistribue les messages. En P2P, **il n'y a pas de serveur central** : chaque programme
joue les deux rôles à la fois.

- **Serveur** : il écoute sur un port (`ServerSocket`) et accepte les pairs qui viennent à lui.
- **Client** : il peut ouvrir lui-même une connexion (`Socket`) vers un autre pair.

Une fois établie, une connexion TCP est **bidirectionnelle** : peu importe qui l'a ouverte,
les deux côtés peuvent s'envoyer des messages. C'est pourquoi le programme traite de la même façon
les connexions entrantes et sortantes (toutes deviennent des objets `Peer`).

```
   Alice:5000  ◄──────────►  Bob:5001
        ▲                       ▲
        │                       │
        └──────► Carol:5002 ◄───┘
```

---

## 3. Structure du code

Le fichier contient trois parties :

| Élément                | Rôle                                                           |
|------------------------|----------------------------------------------------------------|
| `class P2PChat`        | logique du chat : serveur, connexions, envoi, lecture clavier  |
| `class Peer` (interne) | une connexion vers **un** autre pair + son thread de lecture   |
| `class Ecran` (statique) | affichage dans le terminal avec les séquences ANSI          |

### 3.1 Attributs principaux

```java
private final String pseudo;   // nom affiché devant nos messages
private final int port;        // port sur lequel on écoute
private final CopyOnWriteArrayList<Peer> peers;  // pairs actuellement connectés
private final Ecran ecran;     // gestion de l'affichage
```

`CopyOnWriteArrayList` est une liste **thread-safe** : plusieurs threads la modifient en même temps
(le serveur ajoute des pairs, les threads de lecture en retirent quand un pair se déconnecte,
le thread principal la parcourt pour envoyer). Avec une `ArrayList` normale, on risquerait une
`ConcurrentModificationException`.

---

## 4. Les threads

Le programme fait plusieurs choses **en même temps**, chacune dans son propre thread :

| Thread                     | Ce qu'il fait                                        | Où dans le code     |
|----------------------------|------------------------------------------------------|---------------------|
| principal (`main`)         | lit le clavier, traite les commandes, envoie         | `run()`             |
| serveur                    | attend les connexions entrantes (`accept()`)         | `startServer()`     |
| un par pair connecté       | lit les messages reçus de ce pair et les affiche     | `Peer.run()`        |

Pourquoi ? Parce que `accept()`, `readLine()` sur une socket et `readLine()` sur le clavier sont
des appels **bloquants** : ils attendent qu'il se passe quelque chose. Sans threads, le programme
serait bloqué sur l'un et ne pourrait pas réagir aux autres.

Les threads secondaires sont marqués `setDaemon(true)` : ils s'arrêtent automatiquement quand le
thread principal se termine (après `/quit`).

---

## 5. Le réseau étape par étape

### 5.1 Démarrer le serveur — `startServer()`

```java
try (ServerSocket server = new ServerSocket(port)) {
    while (true) {
        addPeer(server.accept());   // bloque jusqu'à ce qu'un pair se connecte
    }
}
```

Si le port est déjà utilisé, une `IOException` est levée et le programme s'arrête avec un message d'erreur.

### 5.2 Se connecter à un pair — `connect(host, port)`

```java
addPeer(new Socket(host, peerPort));
```

### 5.3 Enregistrer une connexion — `addPeer(socket)`

Que la socket vienne de `accept()` ou de `new Socket(...)`, on fait la même chose :
1. on crée un `Peer` qui enveloppe la socket ;
2. on l'ajoute à la liste `peers` ;
3. on lance un thread qui exécute `Peer.run()` pour lire ses messages.

### 5.4 La classe `Peer`

```java
out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), UTF_8), true);
in  = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
```

- Les messages sont du **texte, une ligne = un message** (`println` / `readLine`).
- L'encodage UTF-8 est imposé des deux côtés pour que les accents passent correctement.
- Le `true` du `PrintWriter` active l'*auto-flush* : chaque `println` part immédiatement sur le réseau.

`run()` boucle sur `in.readLine()` :
- tant qu'une ligne arrive, elle est affichée ;
- `readLine()` renvoie `null` (ou lève une exception) quand le pair se déconnecte : on ferme alors
  la socket, on retire le pair de la liste et on affiche `[info] Pair déconnecté`.

### 5.5 Envoyer un message — `broadcast(msg)`

```java
for (Peer p : peers) p.send(msg);
```

Le message, préfixé par `[pseudo]`, est envoyé à **chaque pair directement connecté**.
On l'affiche aussi localement pour voir son propre message.

---

## 6. La boucle principale — `run()`

1. initialise l'écran (`ecran.ouvrir()`) ;
2. démarre le serveur ;
3. se connecte aux pairs donnés en argument (`hote:port`) ;
4. lit le clavier ligne par ligne :
   - `/quit` → sort de la boucle,
   - `/connect h p` → nouvelle connexion,
   - `/peers` → affiche la liste,
   - sinon → `broadcast`.
5. à la sortie : ferme toutes les connexions et restaure le terminal.

Le clavier est lu via `System.console().reader()` quand c'est possible, car il utilise
l'encodage réel du terminal (sinon les accents tapés peuvent être mal lus sous Windows).

---

## 7. L'affichage : la classe `Ecran`

### 7.1 Le but

Avoir une interface de « vrai chat » dans le terminal :

```
[info] En écoute sur le port 5000      ┐
[Bob] salut !                           │ zone qui défile (messages)
[Alice] coucou                          ┘
────────────────────────────────────────  séparateur
> en train d'écrire…                      ligne de saisie
                                          ligne vide (voir 7.4)
```

Le problème à résoudre : un message peut arriver **pendant** qu'on tape. S'il était simplement
affiché avec `println`, il s'écrirait au milieu de la saisie en cours.

### 7.2 Les séquences ANSI

Les terminaux modernes interprètent des séquences spéciales commençant par le caractère
`ESC` (`\u001b`). Celles utilisées ici :

| Séquence        | Effet                                                        |
|-----------------|--------------------------------------------------------------|
| `ESC[2J`        | efface l'écran                                               |
| `ESC[H`         | met le curseur en haut à gauche                              |
| `ESC[l;cH`      | place le curseur ligne `l`, colonne `c`                      |
| `ESC[2K`        | efface la ligne courante                                     |
| `ESC[a;br`      | définit la **zone de défilement** : seules les lignes `a` à `b` défilent |
| `ESC[r`         | annule la zone de défilement                                 |
| `ESC7` / `ESC8` | sauvegarde / restaure la position du curseur                 |

### 7.3 Les méthodes

- **`ouvrir()`** : mesure le terminal, efface l'écran, définit la zone de défilement
  (lignes 1 à `hauteur-3`), dessine le séparateur et l'invite `> `.
- **`afficher(msg)`** : c'est l'astuce principale.
  1. sauvegarde la position du curseur (là où l'utilisateur tape) ;
  2. va sur la dernière ligne de la zone de messages ;
  3. écrit `\n` + le message : le `\n` fait défiler **uniquement la zone**, d'une ligne ;
  4. restaure le curseur : l'utilisateur continue à taper là où il en était.
- **`viderSaisie()`** : après Entrée, efface la ligne de saisie et réaffiche `> `.
- **`fermer()`** : annule la zone de défilement et efface l'écran, pour rendre un terminal normal.

Ces méthodes sont `synchronized` : plusieurs threads (un par pair) peuvent afficher en même temps,
et sans verrou leurs séquences ANSI s'entremêleraient (curseur envoyé au mauvais endroit).

### 7.4 Pourquoi une ligne vide tout en bas ?

Quand on appuie sur Entrée, c'est **la console** (pas notre programme) qui affiche le retour à la ligne.
Si la ligne de saisie était la toute dernière ligne de l'écran, ce retour à la ligne ferait défiler
**tout l'écran**, en ignorant la zone de défilement : l'ancienne ligne `> ` remonterait et
apparaîtrait en double. Avec une ligne vide en dessous, le curseur y descend simplement, sans
défilement, puis `viderSaisie()` le remet en place.

### 7.5 Mesurer la taille du terminal — `detecterTaille()`

Java n'a pas de fonction standard pour connaître la taille du terminal. Le programme :
1. regarde les variables d'environnement `LINES` et `COLUMNS` si elles existent ;
2. sinon lance une commande système :
   - Windows : `powershell [Console]::WindowHeight / WindowWidth`
   - Linux / macOS : `stty size < /dev/tty`

   Le résultat est écrit dans un **fichier temporaire** plutôt que lu directement : la commande
   garde ainsi le vrai terminal comme sortie, ce dont elle a besoin pour le mesurer ;
3. en cas d'échec, utilise 24 lignes × 80 colonnes.

---

## 8. Limites connues

- **Pas de relais** : un message n'atteint que les pairs **directement** connectés.
  Si Carol n'est reliée qu'à Bob, Alice ne voit pas ses messages. Pour corriger, il faudrait
  retransmettre les messages reçus, avec un identifiant unique pour éviter les boucles et les doublons.
- **Redimensionnement** : la taille du terminal est lue au démarrage seulement.
- **Messages longs** : une saisie plus longue que la largeur de la fenêtre passe à la ligne et peut
  décaler l'affichage. Une vraie solution demande de lire le clavier touche par touche
  (bibliothèque JLine, ou une interface graphique Swing).
- **Terminal** : il faut un terminal compatible ANSI (Windows Terminal, terminal de VS Code,
  terminaux Linux/macOS). L'ancienne console `cmd.exe` peut afficher des caractères étranges.
- **Pas de sécurité** : les messages circulent en clair et n'importe qui peut se connecter au port.
  C'est le but de la partie 9.

---

## 9. L'échange de clés Diffie-Hellman

### 9.1 Le problème à résoudre

Pour chiffrer le chat (par exemple avec AES), Alice et Bob doivent avoir **la même clé secrète**.
Mais ils ne peuvent pas se l'envoyer : quelqu'un qui écoute le réseau la lirait.

Diffie-Hellman permet à deux personnes de **fabriquer une clé commune en ne s'échangeant que des
valeurs publiques**. Quelqu'un qui voit passer tous les messages ne peut pas en déduire la clé.

### 9.2 Le principe mathématique

Tout le monde connaît deux nombres publics :
- `p`, un très grand nombre premier (2048 bits) ;
- `g`, un « générateur » (ici `g = 2`).

| Étape | Alice                                | Réseau (visible par tous) | Bob                                  |
|-------|--------------------------------------|---------------------------|--------------------------------------|
| 1     | tire un secret `a` au hasard         |                           | tire un secret `b` au hasard         |
| 2     | calcule `A = gᵃ mod p`               | `A` ──────────►           | calcule `B = gᵇ mod p`               |
|       |                                      | ◄────────── `B`           |                                      |
| 3     | calcule `Bᵃ mod p`                   |                           | calcule `Aᵇ mod p`                   |

Les deux obtiennent le même nombre, car :

```
Bᵃ = (gᵇ)ᵃ = gᵃᵇ = (gᵃ)ᵇ = Aᵇ   (mod p)
```

Un espion connaît `p`, `g`, `A` et `B`. Pour trouver `gᵃᵇ`, il lui faudrait retrouver `a` à partir de
`A = gᵃ mod p`. C'est le **problème du logarithme discret**, qu'on ne sait pas résoudre en un temps
raisonnable quand `p` fait 2048 bits.

**Petit exemple avec de petits nombres** (`p = 23`, `g = 5`) :
- Alice choisit `a = 6` → `A = 5⁶ mod 23 = 8`
- Bob choisit `b = 15` → `B = 5¹⁵ mod 23 = 19`
- Alice calcule `19⁶ mod 23 = 2`, Bob calcule `8¹⁵ mod 23 = 2` → **secret commun : 2**

### 9.3 `DiffieHellman.java` : la version codée à la main

Cette version applique directement les formules ci-dessus avec `BigInteger`, la classe Java des
nombres entiers de taille illimitée.

| Élément                      | Rôle                                                              |
|------------------------------|-------------------------------------------------------------------|
| `P`, `G`                     | paramètres publics : le groupe standard de 2048 bits de la **RFC 3526** (groupe 14) |
| `new DiffieHellman()`        | tire la clé privée `a` avec `SecureRandom` et calcule `A = G.modPow(a, P)` |
| `getClePubliqueBase64()`     | encode `A` en texte Base64, pour l'envoyer en une ligne comme un message du chat |
| `clePubliqueDepuisBase64()`  | relit une clé publique reçue                                      |
| `calculerSecret(B)`          | vérifie `B`, puis calcule `B.modPow(a, P)`                        |
| `deriverCleAES(B)`           | passe le secret dans SHA-256 et renvoie une clé AES de 256 bits   |

Quelques points importants :

- **`SecureRandom` et pas `Random`** : `Random` est prévisible, un attaquant pourrait deviner `a`.
- **Pourquoi `p` est « sûr »** : `p` est choisi pour que `(p-1)/2` soit aussi premier. Cela évite
  certaines attaques. La démo vérifie les deux avec `isProbablePrime`.
- **Vérifier la clé reçue** (`verifierClePublique`) : si un attaquant envoie `B = 1`, alors
  `Bᵃ = 1` quel que soit `a`, et il connaît le « secret ». De même avec `p-1`. On refuse donc
  toute clé hors de `[2, p-2]`, ainsi que celles qui ne sont pas dans le bon sous-groupe.
- **Pourquoi SHA-256 à la fin** : le secret `gᵃᵇ mod p` est un nombre de 2048 bits dont les bits
  ne sont pas parfaitement aléatoires. Le hachage le transforme en 256 bits bien répartis,
  exactement la taille d'une clé AES-256.
- **`versOctets`** : `BigInteger.toByteArray()` ne donne pas toujours le même nombre d'octets
  (octet de signe en plus, zéros de tête en moins). On complète toujours sur 256 octets pour que
  les deux pairs hachent exactement les mêmes données.

### 9.4 `DiffieHellmanJCA.java` : la version avec la bibliothèque Java

**Oui, on peut (et en pratique on doit) utiliser une bibliothèque.** Java fournit tout ce qu'il faut
en standard, sans rien installer : c'est la **JCA** (*Java Cryptography Architecture*), dans les
paquets `java.security` et `javax.crypto`.

Les classes utilisées :

| Classe               | Rôle                                                        |
|----------------------|-------------------------------------------------------------|
| `KeyPairGenerator`   | génère la paire clé privée / clé publique                   |
| `KeyAgreement`       | calcule le secret commun (c'est le Diffie-Hellman)          |
| `KeyFactory` + `X509EncodedKeySpec` | reconstruit une clé publique reçue sous forme d'octets |

```java
KeyPair paire = KeyPairGenerator.getInstance("X25519").generateKeyPair();

KeyAgreement accord = KeyAgreement.getInstance("X25519");
accord.init(paire.getPrivate());
accord.doPhase(clePubliqueDeLAutre, true);
byte[] secret = accord.generateSecret();
```

Cette version utilise **X25519**, c'est-à-dire Diffie-Hellman sur une **courbe elliptique**
(Curve25519) au lieu de puissances modulo `p`. L'idée reste la même : un secret de chaque côté,
des valeurs publiques échangées, un secret commun à l'arrivée. On aurait aussi pu garder le
Diffie-Hellman « classique » avec `getInstance("DH")`.

L'interface de la classe est la même que celle de la version faite main (`getClePubliqueBase64`,
`clePubliqueDepuisBase64`, `deriverCleAES`), on peut donc passer de l'une à l'autre facilement.

### 9.5 Comparaison des deux versions

|                             | `DiffieHellman` (à la main)  | `DiffieHellmanJCA` (bibliothèque) |
|-----------------------------|------------------------------|-----------------------------------|
| Taille de la clé publique   | 256 octets                   | 32 octets (44 octets encodée en X.509) |
| Niveau de sécurité          | ≈ 112 bits                   | ≈ 128 bits                        |
| Vitesse                     | plus lente (`modPow` sur 2048 bits) | très rapide                |
| Vérification des clés reçues | codée par nous              | faite par la bibliothèque         |
| Protection contre les attaques par mesure du temps de calcul | non (`BigInteger.modPow` n'est pas en temps constant) | oui |
| Intérêt                     | **comprendre** le fonctionnement | **utiliser** dans le vrai chat |

**Conclusion :** la version faite main est utile pour comprendre et pour le rapport. Pour le chat,
il vaut mieux utiliser `DiffieHellmanJCA`. En cryptographie, la règle est de ne pas utiliser son
propre code en production : les erreurs sont subtiles et ne se voient pas quand « ça marche ».

### 9.6 Les démonstrations (`main`)

```bash
javac -encoding UTF-8 DiffieHellman.java DiffieHellmanJCA.java
java DiffieHellman
java DiffieHellmanJCA
```

Les deux suivent le même scénario :
1. Alice et Bob génèrent leurs clés et s'envoient leur clé publique en Base64 ;
2. chacun calcule la clé AES : **les deux sont identiques** ;
3. Eve, qui a vu passer les clés publiques, calcule avec sa propre clé privée et obtient une
   **clé différente** ;
4. (version faite main) une clé publique piégée (`1`) est **refusée** ;
5. bonus : Alice chiffre un message en **AES-GCM** avec sa clé, Bob le déchiffre avec la sienne.

AES-GCM chiffre le message **et** détecte s'il a été modifié en route. Il utilise un **IV**
(vecteur d'initialisation) de 12 octets, qui doit être **différent pour chaque message**. Il n'est
pas secret : on l'envoie en clair avec le message chiffré.

### 9.7 Limites et suite pour le chat chiffré

- **Attaque de l'homme du milieu** : Diffie-Hellman seul ne vérifie pas **qui** est en face.
  Mallory, placée entre Alice et Bob, peut faire un échange avec Alice et un autre avec Bob, puis
  déchiffrer et rechiffrer tous les messages au passage sans que personne ne s'en rende compte.
  Solutions possibles :
  - afficher une **empreinte** de la clé publique (par exemple les premiers caractères de son
    SHA-256) que les deux utilisateurs comparent de vive voix ;
  - **signer** les clés publiques avec une clé d'identité à long terme (Ed25519, par exemple).
- **Intégration dans le chat** : à la connexion, chaque pair enverrait sa clé publique en première
  ligne, calculerait la clé AES pour **cette connexion**, puis enverrait chaque message sous la forme
  `Base64(IV) : Base64(message chiffré)`.
- **Dérivation de clé** : SHA-256 suffit ici. L'outil standard est **HKDF**, disponible dans Java
  depuis la version 25 (`javax.crypto.KDF`). Il permet par exemple de dériver une clé différente
  pour chaque sens de communication.
