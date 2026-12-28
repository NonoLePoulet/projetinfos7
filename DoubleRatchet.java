import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Double Ratchet : une clé différente pour chaque message.
 * Cliquet n°1 : la clé change à chaque message.
 * Cliquet n°2 : on refait un Diffie-Hellman quand l'autre a une nouvelle clé publique.
 * Un message envoyé a la forme  clePublique:pn:n:iv:chiffre
 */
public class DoubleRatchet {

    private static final int MAX_SAUTES = 1000;
    private static final byte[] INFO = "P2PChat-DoubleRatchet".getBytes(StandardCharsets.UTF_8);

    private byte[] racine;            // sert à créer les chaînes
    private byte[] chaineEnvoi;       // sert à créer les clés des messages envoyés
    private byte[] chaineReception;   // sert à créer les clés des messages reçus

    private DiffieHellmanJCA maPaire;   // ma clé privée et ma clé publique
    private String cleAutre;            // la clé publique de l'autre

    private int nEnvoi;       // numéro du prochain message à envoyer
    private int nReception;   // numéro du prochain message attendu
    private int nPrecedent;   // taille de ma chaîne d'envoi précédente

    // clés des messages en retard : "clePublique:n" -> clé du message
    private Map<String, byte[]> clesSautees = new HashMap<>();

    private DoubleRatchet() { }

    // ----- Initialisation -----

    /** Démarre pour Alice, celle qui se connecte. Elle peut écrire tout de suite. */
    public static DoubleRatchet initAlice(byte[] secretInitial, String clePubliqueBob)
            throws GeneralSecurityException {
        DoubleRatchet r = new DoubleRatchet();
        r.racine = secretInitial.clone();
        r.cleAutre = clePubliqueBob;
        r.maPaire = new DiffieHellmanJCA();
        r.chaineEnvoi = r.avancerRacine();
        return r;
    }

    /** Démarre pour Bob, celui qui accepte. Il doit recevoir un message avant d'écrire. */
    public static DoubleRatchet initBob(byte[] secretInitial, DiffieHellmanJCA paireBob) {
        DoubleRatchet r = new DoubleRatchet();
        r.racine = secretInitial.clone();
        r.maPaire = paireBob;
        return r;
    }

    // ----- Envoi et réception -----

    /** Chiffre un message avant de l'envoyer. */
    public synchronized String chiffrer(String texte) throws GeneralSecurityException {
        if (chaineEnvoi == null) {
            throw new IllegalStateException("Il faut d'abord recevoir un message de l'autre");
        }
        byte[] cleMessage = hmac(chaineEnvoi, new byte[] {1});
        chaineEnvoi = hmac(chaineEnvoi, new byte[] {2});

        String entete = maPaire.getClePubliqueBase64() + ":" + nPrecedent + ":" + nEnvoi;
        nEnvoi++;
        return entete + ":" + chiffrerAES(cleMessage, texte, entete);
    }

    /** Déchiffre un message reçu. S'il est faux, il est refusé et rien ne change. */
    public synchronized String dechiffrer(String ligne) throws GeneralSecurityException {
        DoubleRatchet sauvegarde = new DoubleRatchet();
        sauvegarde.copierDepuis(this);
        try {
            String[] parts = ligne.split(":");
            if (parts.length != 5) throw new GeneralSecurityException("format incorrect");
            String cleRecue = parts[0];
            int pn = Integer.parseInt(parts[1]);
            int n = Integer.parseInt(parts[2]);
            String entete = cleRecue + ":" + pn + ":" + n;

            // on regarde si c'est un message en retard
            byte[] cleMessage = clesSautees.remove(cleRecue + ":" + n);
            if (cleMessage == null) {
                // l'autre a une nouvelle clé publique
                if (!cleRecue.equals(cleAutre)) {
                    garderClesJusqua(pn);
                    tournerCliquetDH(cleRecue);
                }
                if (n < nReception) throw new GeneralSecurityException("message déjà reçu");
                garderClesJusqua(n);
                cleMessage = avancerReception();
            }
            return dechiffrerAES(cleMessage, parts[3], parts[4], entete);
        } catch (Exception e) {
            copierDepuis(sauvegarde);
            throw new GeneralSecurityException("Message refusé : " + e.getMessage(), e);
        }
    }

    // ----- Cliquet n°1 : une clé par message -----

    /** Donne la clé du prochain message reçu. */
    private byte[] avancerReception() throws GeneralSecurityException {
        byte[] cleMessage = hmac(chaineReception, new byte[] {1});
        chaineReception = hmac(chaineReception, new byte[] {2});
        nReception++;
        return cleMessage;
    }

    /** Garde les clés des messages pas encore arrivés. */
    private void garderClesJusqua(int fin) throws GeneralSecurityException {
        if (chaineReception == null) return;
        if (fin - nReception + clesSautees.size() > MAX_SAUTES) {
            throw new GeneralSecurityException("trop de messages sautés");
        }
        while (nReception < fin) {
            String nom = cleAutre + ":" + nReception;
            clesSautees.put(nom, avancerReception());
        }
    }

    // ----- Cliquet n°2 : nouveau Diffie-Hellman -----

    /** Crée de nouvelles chaînes avec la nouvelle clé publique de l'autre. */
    private void tournerCliquetDH(String nouvelleCle) throws GeneralSecurityException {
        nPrecedent = nEnvoi;
        nEnvoi = 0;
        nReception = 0;
        cleAutre = nouvelleCle;
        chaineReception = avancerRacine();
        maPaire = new DiffieHellmanJCA();
        chaineEnvoi = avancerRacine();
    }

    /** Fait un Diffie-Hellman, change la racine et renvoie une nouvelle chaîne. */
    private byte[] avancerRacine() throws GeneralSecurityException {
        PublicKey clePublique = DiffieHellmanJCA.clePubliqueDepuisBase64(cleAutre);
        byte[] secretDH = maPaire.calculerSecret(clePublique);

        byte[] melange = hmac(racine, secretDH);
        byte[] sortie1 = hmac(melange, INFO, new byte[] {1});
        byte[] sortie2 = hmac(melange, sortie1, INFO, new byte[] {2});
        racine = sortie1;
        return sortie2;
    }

    // ----- Outils -----

    /** Hachage avec une clé. On ne peut pas revenir en arrière. */
    private static byte[] hmac(byte[] cle, byte[]... donnees) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(cle, "HmacSHA256"));
        for (byte[] d : donnees) mac.update(d);
        return mac.doFinal();
    }

    /** Chiffre le texte avec AES. L'en-tête reste lisible, mais on ne peut pas le modifier. */
    private static String chiffrerAES(byte[] cle, String texte, String entete)
            throws GeneralSecurityException {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cle, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(entete.getBytes(StandardCharsets.UTF_8));
        byte[] chiffre = c.doFinal(texte.getBytes(StandardCharsets.UTF_8));
        Base64.Encoder b64 = Base64.getEncoder();
        return b64.encodeToString(iv) + ":" + b64.encodeToString(chiffre);
    }

    /** Déchiffre le texte avec AES. Erreur si le message a été modifié. */
    private static String dechiffrerAES(byte[] cle, String iv, String chiffre, String entete)
            throws GeneralSecurityException {
        Base64.Decoder b64 = Base64.getDecoder();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cle, "AES"),
                new GCMParameterSpec(128, b64.decode(iv)));
        c.updateAAD(entete.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(b64.decode(chiffre)), StandardCharsets.UTF_8);
    }

    /** Copie toutes les variables (pour pouvoir revenir en arrière). */
    private void copierDepuis(DoubleRatchet autre) {
        racine = autre.racine;
        chaineEnvoi = autre.chaineEnvoi;
        chaineReception = autre.chaineReception;
        maPaire = autre.maPaire;
        cleAutre = autre.cleAutre;
        nEnvoi = autre.nEnvoi;
        nReception = autre.nReception;
        nPrecedent = autre.nPrecedent;
        clesSautees = new HashMap<>(autre.clesSautees);
    }

    // ----- Petit essai -----

    public static void main(String[] args) throws Exception {
        DiffieHellmanJCA paireAlice = new DiffieHellmanJCA();
        DiffieHellmanJCA paireBob = new DiffieHellmanJCA();
        byte[] secretAlice = paireAlice.deriverCleAES(paireBob.getClePublique()).getEncoded();
        byte[] secretBob = paireBob.deriverCleAES(paireAlice.getClePublique()).getEncoded();

        DoubleRatchet alice = initAlice(secretAlice, paireBob.getClePubliqueBase64());
        DoubleRatchet bob = initBob(secretBob, paireBob);

        String m1 = alice.chiffrer("Salut Bob !");
        String m2 = alice.chiffrer("Tu vas bien ?");
        System.out.println("Sur le réseau : " + m1);
        System.out.println("Bob lit   : " + bob.dechiffrer(m1));
        System.out.println("Bob lit   : " + bob.dechiffrer(m2));

        String m3 = bob.chiffrer("Oui, et toi ?");
        System.out.println("Alice lit : " + alice.dechiffrer(m3));
    }
}