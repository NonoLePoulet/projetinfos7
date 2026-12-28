import java.security.GeneralSecurityException;

/** Démonstration du Double Ratchet, sans réseau. */
public class TestDoubleRatchet {

    private static DoubleRatchet alice;
    private static DoubleRatchet bob;
    private static DoubleRatchet eve;

    /** Prépare une nouvelle conversation entre Alice et Bob. */
    private static void nouvelleConversation() throws GeneralSecurityException {
        DiffieHellmanJCA paireAlice = new DiffieHellmanJCA();
        DiffieHellmanJCA paireBob = new DiffieHellmanJCA();
        byte[] secretAlice = paireAlice.deriverCleAES(paireBob.getClePublique()).getEncoded();
        byte[] secretBob = paireBob.deriverCleAES(paireAlice.getClePublique()).getEncoded();

        alice = DoubleRatchet.initAlice(secretAlice, paireBob.getClePubliqueBase64());
        bob = DoubleRatchet.initBob(secretBob, paireBob);
        eve = DoubleRatchet.initBob(secretBob, paireBob);   // Eve a volé les clés de Bob
    }

    /** Essaie de lire un message et affiche le résultat. */
    private static void lire(String nom, DoubleRatchet personne, String ligne) {
        try {
            System.out.println(nom + " lit : " + personne.dechiffrer(ligne));
        } catch (GeneralSecurityException e) {
            System.out.println(nom + " ne peut pas lire -> " + e.getMessage());
        }
    }

    /** Affiche le début de la clé publique et les numéros du message. */
    private static void afficherEntete(String nom, String ligne) {
        String[] parts = ligne.split(":");
        System.out.println(nom + " envoie : clé " + parts[0].substring(16, 24)
                + "...  pn=" + parts[1] + "  n=" + parts[2]);
    }

    /** Change un caractère du message, comme un pirate. */
    private static String modifier(String ligne) {
        int i = ligne.lastIndexOf(":") + 1;
        char nouveau = ligne.charAt(i) == 'A' ? 'B' : 'A';
        return ligne.substring(0, i) + nouveau + ligne.substring(i + 1);
    }

    /** Test 1 : une conversation normale. */
    private static void testConversation() throws GeneralSecurityException {
        System.out.println("=== 1. Conversation normale ===");
        nouvelleConversation();
        String m1 = alice.chiffrer("Salut Bob !");
        String m2 = alice.chiffrer("Tu vas bien ?");
        afficherEntete("Alice", m1);
        afficherEntete("Alice", m2);
        lire("Bob", bob, m1);
        lire("Bob", bob, m2);

        String m3 = bob.chiffrer("Oui, et toi ?");
        afficherEntete("Bob", m3);
        lire("Alice", alice, m3);

        String m4 = alice.chiffrer("Très bien !");
        afficherEntete("Alice", m4);
        lire("Bob", bob, m4);
    }

    /** Test 2 : les messages arrivent dans le désordre. */
    private static void testDesordre() throws GeneralSecurityException {
        System.out.println("\n=== 2. Messages reçus dans le désordre ===");
        nouvelleConversation();
        String m1 = alice.chiffrer("message 1");
        String m2 = alice.chiffrer("message 2");
        String m3 = alice.chiffrer("message 3");
        lire("Bob", bob, m3);
        lire("Bob", bob, m1);
        lire("Bob", bob, m2);
    }

    /** Test 3 : un pirate modifie un message, puis le renvoie. */
    private static void testAttaques() throws GeneralSecurityException {
        System.out.println("\n=== 3. Message modifié, puis message renvoyé ===");
        nouvelleConversation();
        String m1 = alice.chiffrer("Rendez-vous à 14h");
        System.out.println("Le pirate modifie le message :");
        lire("Bob", bob, modifier(m1));
        System.out.println("Le vrai message arrive :");
        lire("Bob", bob, m1);
        System.out.println("Le pirate renvoie le même message :");
        lire("Bob", bob, m1);
    }

    /** Test 4 : Eve a volé les clés de Bob. Elle est bloquée après un aller-retour. */
    private static void testVolDeCles() throws GeneralSecurityException {
        System.out.println("\n=== 4. Eve a volé les clés de Bob ===");
        nouvelleConversation();
        String m1 = alice.chiffrer("Message avant l'aller-retour");
        lire("Bob", bob, m1);
        lire("Eve", eve, m1);

        System.out.println("Bob répond avec une nouvelle paire de clés.");
        lire("Alice", alice, bob.chiffrer("Bien reçu"));

        String m2 = alice.chiffrer("Message après l'aller-retour");
        lire("Bob", bob, m2);
        lire("Eve", eve, m2);
    }

    public static void main(String[] args) throws GeneralSecurityException {
        testConversation();
        testDesordre();
        testAttaques();
        testVolDeCles();
    }
}