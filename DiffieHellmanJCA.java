import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Même échange de clés que DiffieHellman.java, mais avec la bibliothèque
 * cryptographique fournie par Java (JCA : java.security / javax.crypto).
 *
 * On utilise X25519 : Diffie-Hellman sur la courbe elliptique Curve25519.
 * Le principe est identique (chacun garde un secret, publie une clé publique,
 * et les deux calculent le même secret commun), mais :
 *   - les clés font 32 octets au lieu de 256 ;
 *   - c'est plus rapide ;
 *   - les vérifications des clés reçues sont faites par la bibliothèque.
 *
 * Disponible dans le JDK standard depuis Java 11, sans dépendance externe.
 */
public class DiffieHellmanJCA {

    private static final String ALGO = "X25519";

    private final KeyPair paire;

    /** Génère une nouvelle paire de clés (privée + publique). */
    public DiffieHellmanJCA() throws GeneralSecurityException {
        this.paire = KeyPairGenerator.getInstance(ALGO).generateKeyPair();
    }

    public PublicKey getClePublique() {
        return paire.getPublic();
    }

    /** Clé publique encodée en Base64 (format standard X.509), pour l'envoyer en texte. */
    public String getClePubliqueBase64() {
        return Base64.getEncoder().encodeToString(paire.getPublic().getEncoded());
    }

    /** Relit une clé publique reçue en Base64. */
    public static PublicKey clePubliqueDepuisBase64(String texte) throws GeneralSecurityException {
        byte[] octets = Base64.getDecoder().decode(texte.trim());
        return KeyFactory.getInstance(ALGO).generatePublic(new X509EncodedKeySpec(octets));
    }

    /** Calcule le secret commun à partir de la clé publique de l'autre pair. */
    public byte[] calculerSecret(PublicKey clePubliqueAutre) throws GeneralSecurityException {
        KeyAgreement accord = KeyAgreement.getInstance(ALGO);
        accord.init(paire.getPrivate());
        accord.doPhase(clePubliqueAutre, true);
        return accord.generateSecret();   // lève une exception si la clé reçue est piégée
    }

    /** Dérive une clé AES-256 du secret commun (SHA-256 du secret). */
    public SecretKey deriverCleAES(PublicKey clePubliqueAutre) throws GeneralSecurityException {
        byte[] secret = calculerSecret(clePubliqueAutre);
        try {
            byte[] cle = MessageDigest.getInstance("SHA-256").digest(secret);
            return new SecretKeySpec(cle, "AES");
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    // ------------------------------------------------------------------
    // Petite démonstration (même scénario que DiffieHellman.java)
    // ------------------------------------------------------------------
    public static void main(String[] args) throws Exception {
        HexFormat hex = HexFormat.of();

        System.out.println("=== 1. Chacun génère sa paire de clés (X25519) ===");
        DiffieHellmanJCA alice = new DiffieHellmanJCA();
        DiffieHellmanJCA bob = new DiffieHellmanJCA();
        String publiqueAlice = alice.getClePubliqueBase64();
        String publiqueBob = bob.getClePubliqueBase64();
        System.out.println("Alice envoie : " + publiqueAlice);
        System.out.println("Bob envoie   : " + publiqueBob);

        System.out.println("\n=== 2. Chacun calcule la clé avec la clé publique de l'autre ===");
        SecretKey cleAlice = alice.deriverCleAES(clePubliqueDepuisBase64(publiqueBob));
        SecretKey cleBob = bob.deriverCleAES(clePubliqueDepuisBase64(publiqueAlice));
        System.out.println("Clé d'Alice : " + hex.formatHex(cleAlice.getEncoded()));
        System.out.println("Clé de Bob  : " + hex.formatHex(cleBob.getEncoded()));
        boolean identiques = Arrays.equals(cleAlice.getEncoded(), cleBob.getEncoded());
        System.out.println("Identiques ? " + identiques);

        System.out.println("\n=== 3. Eve, qui a vu passer les clés publiques, tente sa chance ===");
        DiffieHellmanJCA eve = new DiffieHellmanJCA();
        SecretKey cleEve = eve.deriverCleAES(clePubliqueDepuisBase64(publiqueAlice));
        System.out.println("Eve a la bonne clé ? " + Arrays.equals(cleEve.getEncoded(), cleAlice.getEncoded()));

        System.out.println("\n=== 4. Bonus : Alice chiffre un message, Bob le déchiffre (AES-GCM) ===");
        String message = "Salut Bob, personne d'autre ne peut lire ça !";
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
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
