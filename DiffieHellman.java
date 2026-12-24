import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Échange de clés Diffie-Hellman, implémenté à la main avec BigInteger.
 *
 * Principe :
 *   - p (grand nombre premier) et g (générateur) sont publics et connus de tous.
 *   - Chacun tire un secret a (resp. b) et publie A = g^a mod p (resp. B = g^b mod p).
 *   - Alice calcule B^a mod p, Bob calcule A^b mod p : les deux valent g^(ab) mod p.
 *   - Un espion qui voit passer A et B ne peut pas retrouver g^(ab) sans résoudre
 *     le problème du logarithme discret.
 *
 * Le secret commun est ensuite passé dans SHA-256 pour obtenir une clé AES de 256 bits.
 *
 * Attention : Diffie-Hellman seul ne vérifie pas QUI est en face. Un attaquant placé
 * entre les deux pairs (attaque "man-in-the-middle") peut faire un échange avec chacun.
 * Pour un vrai chat chiffré, il faudra authentifier les clés publiques
 * (signature, empreinte comparée à la main, etc.).
 */
public class DiffieHellman {

    /**
     * Groupe MODP 2048 bits de la RFC 3526 (groupe 14).
     * p est un "nombre premier sûr" : q = (p-1)/2 est aussi premier.
     */
    public static final BigInteger P = new BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1"
          + "29024E088A67CC74020BBEA63B139B22514A08798E3404DD"
          + "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245"
          + "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
          + "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D"
          + "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F"
          + "83655D23DCA3AD961C62F356208552BB9ED529077096966D"
          + "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
          + "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9"
          + "DE2BCBF6955817183995497CEA956AE515D2261898FA0510"
          + "15728E5A8AACAA68FFFFFFFFFFFFFFFF", 16);

    /** Générateur du groupe. */
    public static final BigInteger G = BigInteger.TWO;

    /** q = (p-1)/2, l'ordre du sous-groupe dans lequel on travaille. */
    private static final BigInteger Q = P.subtract(BigInteger.ONE).shiftRight(1);

    /** Taille en octets de p (256 octets pour 2048 bits). */
    private static final int TAILLE_P = (P.bitLength() + 7) / 8;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BigInteger clePrivee;   // a : ne doit JAMAIS être envoyé
    private final BigInteger clePublique; // A = g^a mod p : peut être envoyé à tout le monde

    /** Génère une nouvelle paire de clés (privée + publique). */
    public DiffieHellman() {
        BigInteger a;
        do {
            a = new BigInteger(P.bitLength(), RANDOM);
        } while (a.compareTo(BigInteger.TWO) < 0 || a.compareTo(P.subtract(BigInteger.TWO)) > 0);
        this.clePrivee = a;
        this.clePublique = G.modPow(a, P);
    }

    public BigInteger getClePublique() {
        return clePublique;
    }

    /** Clé publique encodée en Base64, pratique pour l'envoyer sur une ligne de texte. */
    public String getClePubliqueBase64() {
        return Base64.getEncoder().encodeToString(versOctets(clePublique));
    }

    /** Relit une clé publique reçue en Base64. */
    public static BigInteger clePubliqueDepuisBase64(String texte) {
        return new BigInteger(1, Base64.getDecoder().decode(texte.trim()));
    }

    /**
     * Calcule le secret commun g^(ab) mod p à partir de la clé publique de l'autre pair.
     * @throws IllegalArgumentException si la clé reçue est invalide
     */
    public byte[] calculerSecret(BigInteger clePubliqueAutre) {
        verifierClePublique(clePubliqueAutre);
        BigInteger secret = clePubliqueAutre.modPow(clePrivee, P);
        return versOctets(secret);
    }

    /** Dérive une clé AES-256 du secret commun (SHA-256 du secret). */
    public SecretKey deriverCleAES(BigInteger clePubliqueAutre) {
        byte[] secret = calculerSecret(clePubliqueAutre);
        try {
            byte[] cle = MessageDigest.getInstance("SHA-256").digest(secret);
            return new SecretKeySpec(cle, "AES");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponible", e);
        } finally {
            Arrays.fill(secret, (byte) 0);  // on efface le secret brut de la mémoire
        }
    }

    /**
     * Refuse les clés publiques dangereuses : 0, 1, p-1 ou hors de [2, p-2]
     * (elles forceraient un secret prévisible), et celles hors du sous-groupe d'ordre q.
     */
    private static void verifierClePublique(BigInteger y) {
        if (y == null || y.compareTo(BigInteger.TWO) < 0 || y.compareTo(P.subtract(BigInteger.TWO)) > 0) {
            throw new IllegalArgumentException("Clé publique hors de l'intervalle [2, p-2]");
        }
        if (!y.modPow(Q, P).equals(BigInteger.ONE)) {
            throw new IllegalArgumentException("Clé publique hors du sous-groupe attendu");
        }
    }

    /** Encode un nombre sur exactement TAILLE_P octets (big-endian), pour un résultat stable. */
    private static byte[] versOctets(BigInteger n) {
        byte[] brut = n.toByteArray();              // peut avoir un octet 0 en trop ou en moins
        byte[] res = new byte[TAILLE_P];
        int len = Math.min(brut.length, TAILLE_P);
        System.arraycopy(brut, brut.length - len, res, TAILLE_P - len, len);
        return res;
    }

    // ------------------------------------------------------------------
    // Petite démonstration
    // ------------------------------------------------------------------
    public static void main(String[] args) throws Exception {
        HexFormat hex = HexFormat.of();

        System.out.println("=== 0. Vérification des paramètres publics ===");
        System.out.println("p : " + P.bitLength() + " bits, g = " + G);
        System.out.println("p premier ?        " + P.isProbablePrime(64));
        System.out.println("(p-1)/2 premier ?  " + Q.isProbablePrime(64));

        System.out.println("\n=== 1. Chacun génère sa paire de clés ===");
        DiffieHellman alice = new DiffieHellman();
        DiffieHellman bob = new DiffieHellman();
        String publiqueAlice = alice.getClePubliqueBase64();
        String publiqueBob = bob.getClePubliqueBase64();
        System.out.println("Alice envoie : " + publiqueAlice.substring(0, 40) + "...");
        System.out.println("Bob envoie   : " + publiqueBob.substring(0, 40) + "...");

        System.out.println("\n=== 2. Chacun calcule la clé avec la clé publique de l'autre ===");
        SecretKey cleAlice = alice.deriverCleAES(clePubliqueDepuisBase64(publiqueBob));
        SecretKey cleBob = bob.deriverCleAES(clePubliqueDepuisBase64(publiqueAlice));
        System.out.println("Clé d'Alice : " + hex.formatHex(cleAlice.getEncoded()));
        System.out.println("Clé de Bob  : " + hex.formatHex(cleBob.getEncoded()));
        boolean identiques = Arrays.equals(cleAlice.getEncoded(), cleBob.getEncoded());
        System.out.println("Identiques ? " + identiques);

        System.out.println("\n=== 3. Eve, qui a vu passer les clés publiques, tente sa chance ===");
        DiffieHellman eve = new DiffieHellman();
        SecretKey cleEve = eve.deriverCleAES(clePubliqueDepuisBase64(publiqueAlice));
        System.out.println("Clé d'Eve   : " + hex.formatHex(cleEve.getEncoded()));
        System.out.println("Eve a la bonne clé ? " + Arrays.equals(cleEve.getEncoded(), cleAlice.getEncoded()));

        System.out.println("\n=== 4. Une clé publique piégée est refusée ===");
        try {
            alice.deriverCleAES(BigInteger.ONE);
            System.out.println("ERREUR : la clé 1 a été acceptée");
        } catch (IllegalArgumentException e) {
            System.out.println("Clé publique = 1 refusée : " + e.getMessage());
        }

        System.out.println("\n=== 5. Bonus : Alice chiffre un message, Bob le déchiffre (AES-GCM) ===");
        String message = "Salut Bob, personne d'autre ne peut lire ça !";
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);                 // un IV différent à chaque message
        Cipher chiffreur = Cipher.getInstance("AES/GCM/NoPadding");
        chiffreur.init(Cipher.ENCRYPT_MODE, cleAlice, new GCMParameterSpec(128, iv));
        byte[] chiffre = chiffreur.doFinal(message.getBytes(StandardCharsets.UTF_8));
        System.out.println("Chiffré : " + Base64.getEncoder().encodeToString(chiffre));

        Cipher dechiffreur = Cipher.getInstance("AES/GCM/NoPadding");
        dechiffreur.init(Cipher.DECRYPT_MODE, cleBob, new GCMParameterSpec(128, iv));
        String clair = new String(dechiffreur.doFinal(chiffre), StandardCharsets.UTF_8);
        System.out.println("Bob lit : " + clair);

        System.out.println();
        System.out.println(identiques && clair.equals(message) ? "==> Tout fonctionne." : "==> PROBLÈME !");
    }
}
