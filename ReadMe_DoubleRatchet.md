# Double Ratchet

Les messages du chat sont maintenant chiffrés, avec une clé différente pour chaque message.

## Lancer le chat

```bash
javac -encoding UTF-8 DiffieHellmanJCA.java DoubleRatchet.java P2PChat.java

# Terminal 1
java P2PChat Alice 5000

# Terminal 2
java P2PChat Bob 5001 localhost:5000
```


## Lancer la démo

```bash
javac -encoding UTF-8 DiffieHellmanJCA.java DoubleRatchet.java TestDoubleRatchet.java
java TestDoubleRatchet
```

La démo montre :
1. une conversation normale ;
2. des messages reçus dans le désordre ;
3. un message modifié, puis un message renvoyé : les deux sont refusés ;
4. un vol de clés : la pirate est bloquée après un aller-retour.

## Comment ça marche

1. À la connexion, les deux programmes échangent leurs clés publiques et calculent un secret commun (Diffie-Hellman).
2. **Cliquet n° 1** : la clé change à chaque message. Il protège les anciens messages.
3. **Cliquet n° 2** : quand l'autre a une nouvelle clé publique, on refait un Diffie-Hellman. Il protège les futurs messages.

Chaque message est chiffré avec AES-GCM, qui détecte aussi les modifications.

## Fichiers

- `DoubleRatchet.java` : l'algorithme.
- `TestDoubleRatchet.java` : la démo.
- `P2PChat.java` : modifié pour chiffrer les messages.
- `DiffieHellmanJCA.java` : utilisé.

## Utiliser la classe DoubleRatchet

- `initAlice(secret, clePubliqueBob)` : pour celui qui se connecte.
- `initBob(secret, maPaire)` : pour celui qui accepte la connexion.
- `chiffrer(texte)` : renvoie la ligne à envoyer.
- `dechiffrer(ligne)` : renvoie le texte, ou lève une exception si le message est refusé.

Il faut un objet `DoubleRatchet` par connexion.

## Ce qui a changé dans P2PChat.java

Les changements sont marqués dans le code :
- `[AJOUT]` : ajouté pour le Double Ratchet ;
- `[MODIF]` : modifié pour le Double Ratchet ;
- `[BUG]` : un port invalide affiche une erreur au lieu de faire planter le programme.

Les principaux :
- `echangerCles` : échange automatique des clés publiques à la connexion ;
- `send` : chiffre avant d'envoyer ;
- `recevoir` : déchiffre avant d'afficher ;
- `addPeer` : indique qui joue Alice (`true`) ou Bob (`false`).

## Limite actuelle

L'identité n'est **pas encore vérifiée** : un pirate placé au milieu dès la connexion ne serait pas détecté. C'est le rôle des millionnaires socialistes.