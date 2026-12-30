package projetS7;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import net.java.otr4j.crypto.SM;

/**
 * SMP : Alice et Bob vérifient qu'ils ont le même secret sans jamais l'envoyer.
 * Les calculs sont faits par la bibliothèque otr4j (classe SM).
 *
 * Variables du protocole (calculs modulo un grand nombre premier p, dans otr4j) :
 *   G1            nombre public connu de tous
 *   x, y          secret d'Alice, secret de Bob (hachés avec les clés de la session)
 *   a2, a3        nombres tirés au hasard par Alice
 *   b2, b3        nombres tirés au hasard par Bob
 *   r, s          nombres tirés au hasard par Alice et Bob pour cacher x et y
 *   g2, g3        g2 = G1^(a2*b2), g3 = G1^(a3*b3)
 *   Pa, Qa        Pa = g3^r, Qa = G1^r * g2^x
 *   Pb, Qb        Pb = g3^s, Qb = G1^s * g2^y
 *   Ra, Rb        Ra = (Qa/Qb)^a3, Rb = (Qa/Qb)^b3
 *
 * Échanges (chaque trame contient aussi des preuves que les calculs sont honnêtes) :
 *   SMP1  Alice -> Bob : G1^a2, G1^a3
 *   SMP2  Bob -> Alice : G1^b2, G1^b3, Pb, Qb
 *   SMP3  Alice -> Bob : Pa, Qa, Ra
 *   SMP4  Bob -> Alice : Rb
 *
 * Résultat : Bob calcule Ra^b3, Alice calcule Rb^a3.
 * Si ce nombre est égal à Pa/Pb, alors x = y.
 */
public class SMP {

    private static final int LONGUEUR_MAX = 8192;   // taille maximale d'une trame reçue

    private final SM.SMState etatOtr = new SM.SMState();   // valeurs gardées par otr4j
    private final byte[] secret;       // haché du secret et des deux clés publiques
    private int attendu = 1;           // numéro de la trame attendue (0 = terminé)
    private boolean commence = false;  // vrai dès la première trame
    private boolean authentifie = false;

    /** maPaire et cleAutre : les clés échangées à la connexion (DiffieHellmanJCA). */
    public SMP(String motSecret, DiffieHellmanJCA maPaire, String cleAutre)
            throws GeneralSecurityException {
        if (motSecret == null || motSecret.isEmpty() || cleAutre == null || cleAutre.isBlank()) {
            throw new IllegalArgumentException("Secret ou clé publique vide");
        }
        this.secret = hacher(motSecret, maPaire.getClePubliqueBase64(), cleAutre.trim());
    }

    // ----- Les échanges -----

    /** Alice démarre : renvoie la trame SMP1. */
    public synchronized String initier() throws GeneralSecurityException {
        if (commence) {
            throw new IllegalStateException("Le SMP a déjà commencé");
        }
        commence = true;
        try {
            String trame = trame(1, SM.step1(etatOtr, secret));
            attendu = 2;
            return trame;
        } catch (SM.SMException e) {
            throw abandonner(e);
        }
    }

    /** Traite la trame reçue. Renvoie la réponse à envoyer, ou null s'il n'y en a pas. */
    public synchronized String traiterEtape(String recu) throws GeneralSecurityException {
        if (attendu == 0) {
            throw new IllegalStateException("Le SMP est terminé");
        }
        commence = true;
        try {
            byte[] donnees = lire(recu, attendu);
            switch (attendu) {
                case 1:                                   // Bob reçoit SMP1
                    SM.step2a(etatOtr, donnees, 0);
                    String smp2 = trame(2, SM.step2b(etatOtr, secret));
                    attendu = 3;
                    return smp2;
                case 2:                                   // Alice reçoit SMP2
                    String smp3 = trame(3, SM.step3(etatOtr, donnees));
                    attendu = 4;
                    return smp3;
                case 3:                                   // Bob reçoit SMP3
                    String smp4 = trame(4, SM.step4(etatOtr, donnees));
                    conclure();
                    return smp4;
                default:                                  // Alice reçoit SMP4
                    SM.step5(etatOtr, donnees);
                    conclure();
                    return null;
            }
        } catch (SM.SMException | RuntimeException e) {
            throw abandonner(e);
        }
    }

    // ----- Le résultat -----

    public synchronized boolean estTermine() {
        return attendu == 0;
    }

    public synchronized boolean estAuthentifie() {
        return authentifie;
    }

    /** Pour distinguer une trame SMP d'un message normal. */
    public static boolean estTrameSMP(String texte) {
        return texte.startsWith("SMP");
    }

    // ----- Outils -----

    private void conclure() {
        authentifie = etatOtr.smProgState == SM.PROG_SUCCEEDED;
        terminer();
    }

    private GeneralSecurityException abandonner(Exception cause) {
        terminer();
        return new GeneralSecurityException("Trame SMP refusée : " + cause.getMessage(), cause);
    }

    private void terminer() {
        attendu = 0;
        Arrays.fill(secret, (byte) 0);
    }

    /** Les clés sont triées pour qu'Alice et Bob obtiennent le même résultat. */
    private static byte[] hacher(String motSecret, String cle1, String cle2)
            throws GeneralSecurityException {
        String cles = cle1.compareTo(cle2) <= 0 ? cle1 + ":" + cle2 : cle2 + ":" + cle1;
        return MessageDigest.getInstance("SHA-256")
                .digest((cles + ":" + motSecret).getBytes(StandardCharsets.UTF_8));
    }

    private static String trame(int numero, byte[] donnees) {
        return "SMP" + numero + ":" + Base64.getEncoder().encodeToString(donnees);
    }

    private static byte[] lire(String recu, int numero) {
        String debut = "SMP" + numero + ":";
        if (recu == null || recu.length() > LONGUEUR_MAX || !recu.startsWith(debut)) {
            throw new IllegalArgumentException("trame inattendue");
        }
        return Base64.getDecoder().decode(recu.substring(debut.length()));
    }
}
