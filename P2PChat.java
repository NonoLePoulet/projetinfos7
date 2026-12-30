import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.GeneralSecurityException;   // [AJOUT]
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Chat P2P simple, avec une zone de saisie fixe en bas du terminal.
 * Chaque pair est à la fois serveur (il écoute sur un port)
 * et client (il peut se connecter à d'autres pairs).
 * [AJOUT] Les messages sont chiffrés avec le Double Ratchet.
 *
 * Utilisation :
 *   java P2PChat <pseudo> <port> [hote:port ...]
 *
 * Commandes dans le chat :
 *   /connect <hote> <port>   se connecter à un autre pair
 *   /peers                   lister les pairs connectés
 *   /quit                    quitter
 *   /auth <secret>           pour réaliser l'authentification SMP
 *
 * [AJOUT] = ajouté pour le Double Ratchet
 * [MODIF] = modifié pour le Double Ratchet
 * [BUG]   = correction du port invalide
 */
public class P2PChat {

    // ------------------------------------------------------------------
    // Gestion de l'écran avec les séquences ANSI :
    // les lignes 1 à (hauteur-3) forment une zone qui défile (les messages),
    // la ligne (hauteur-2) est un séparateur, la ligne (hauteur-1) sert à écrire.
    // La toute dernière ligne reste vide : quand on appuie sur Entrée, la console
    // y descend le curseur. Si la saisie était sur la dernière ligne, ce retour
    // à la ligne ferait défiler tout l'écran (et dupliquerait la ligne "> ").
    // ------------------------------------------------------------------
    static class Ecran {
        private static final String CSI = "\u001b[";
        private static final String SAUVER_CURSEUR = "\u001b7";
        private static final String RESTAURER_CURSEUR = "\u001b8";
        private static final String INVITE = "> ";

        private final PrintStream out = System.out;
        private int lignes = 24, colonnes = 80;

        private int finZone()      { return lignes - 3; }
        private int ligneSep()     { return lignes - 2; }
        private int ligneSaisie()  { return lignes - 1; }

        void ouvrir() {
            detecterTaille();
            synchronized (this) {
                out.print(CSI + "2J");                          // efface l'écran
                out.print(CSI + "1;" + finZone() + "r");        // zone de défilement
                out.print(CSI + ligneSep() + ";1H" + CSI + "2K" + "─".repeat(colonnes));
                viderSaisie();
            }
        }

        /** Affiche un message dans la zone du haut sans toucher à ce que l'utilisateur tape. */
        synchronized void afficher(String msg) {
            out.print(SAUVER_CURSEUR);
            out.print(CSI + finZone() + ";1H");      // dernière ligne de la zone de messages
            out.print("\n" + msg);                    // fait défiler la zone d'une ligne
            out.print(RESTAURER_CURSEUR);
            out.flush();
        }

        /** Efface la ligne de saisie (et la ligne vide dessous) puis replace le curseur. */
        synchronized void viderSaisie() {
            out.print(CSI + lignes + ";1H" + CSI + "2K");
            out.print(CSI + ligneSaisie() + ";1H" + CSI + "2K" + INVITE);
            out.flush();
        }

        void fermer() {
            synchronized (this) {
                out.print(CSI + "r");      // annule la zone de défilement
                out.print(CSI + "2J" + CSI + "H");
                out.flush();
            }
        }

        /** Récupère la taille du terminal (variables LINES/COLUMNS, sinon via le système). */
        private void detecterTaille() {
            try {
                String l = System.getenv("LINES"), c = System.getenv("COLUMNS");
                if (l != null && c != null) {
                    lignes = Integer.parseInt(l.trim());
                    colonnes = Integer.parseInt(c.trim());
                    return;
                }
                // On écrit le résultat dans un fichier temporaire pour que la commande
                // garde le vrai terminal comme sortie (sinon elle ne peut pas le mesurer).
                Path tmp = Files.createTempFile("taille", ".txt");
                ProcessBuilder pb;
                if (System.getProperty("os.name").toLowerCase().contains("win")) {
                    pb = new ProcessBuilder("powershell", "-NoProfile", "-Command",
                            "([Console]::WindowHeight.ToString() + ' ' + [Console]::WindowWidth)"
                            + " | Out-File -Encoding ascii -FilePath '" + tmp + "'");
                } else {
                    pb = new ProcessBuilder("sh", "-c", "stty size < /dev/tty > '" + tmp + "'");
                }
                pb.inheritIO().start().waitFor();
                String[] t = Files.readString(tmp).trim().split("\\s+");
                Files.deleteIfExists(tmp);
                lignes = Integer.parseInt(t[0]);
                colonnes = Integer.parseInt(t[1]);
            } catch (Exception e) {
                // on garde 24 x 80 par défaut
            }
            if (lignes < 5) lignes = 24;
            if (colonnes < 10) colonnes = 80;
        }
    }

    // ------------------------------------------------------------------

    private final String pseudo;
    private final int port;
    private final CopyOnWriteArrayList<Peer> peers = new CopyOnWriteArrayList<>();
    private final Ecran ecran = new Ecran();

    public P2PChat(String pseudo, int port) {
        this.pseudo = pseudo;
        this.port = port;
    }

    /** Représente une connexion vers un autre pair. */
    private class Peer implements Runnable {
        private final Socket socket;
        private final PrintWriter out;
        private final BufferedReader in;
        private final boolean jeSuisAlice;      // [AJOUT] vrai si c'est moi qui me connecte
        private DoubleRatchet ratchet;          // [AJOUT]
        private volatile boolean pret = false;  // [AJOUT] vrai quand on peut écrire

        private DiffieHellmanJCA maPaire;   // mes clés pour cette connexion
        private String cleAutre;            // la clé publique de l'autre
        private SMP smp;                    // la vérification en cours
        private String smp1EnAttente;       // demande reçue, en attente de mon secret

        Peer(Socket socket, boolean jeSuisAlice) throws IOException {   // [MODIF]
            this.socket = socket;
            this.jeSuisAlice = jeSuisAlice;   // [AJOUT]
            this.out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
            this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        }

        /** [MODIF] Chiffre le message puis l'envoie. */
        void send(String msg) {
            if (!pret) {
                ecran.afficher("[info] Connexion pas encore prête, message non envoyé à " + address());
                return;
            }
            try {
                out.println(ratchet.chiffrer(msg));
            } catch (GeneralSecurityException e) {
                ecran.afficher("[erreur] Chiffrement impossible : " + e.getMessage());
            }
        }
        
        /** Appelée par /auth : je lance la vérification, ou j'accepte celle de l'autre. */
        synchronized void authentifier(String motSecret) {
            if (!pret) {
                ecran.afficher("[auth] Connexion pas encore prête");
                return;
            }
            try {
                smp = new SMP(motSecret, maPaire, cleAutre); // le secret est lié à cette connexion
                if (smp1EnAttente == null) {        // personne ne m'a rien demandé : je commence
                    send(smp.initier());
                    ecran.afficher("[auth] Demande envoyée à " + address());
                } else {                            // l'autre a commencé : je lui réponds
                    send(smp.traiterEtape(smp1EnAttente));
                    ecran.afficher("[auth] Vérification en cours...");
                }
            } catch (GeneralSecurityException e) {
                ecran.afficher("[auth] Échec : " + e.getMessage());
            }
            smp1EnAttente = null;  // la demande est traitée, on l'oublie
        }

        /** Reçoit une trame SMP de l'autre et répond si nécessaire. */
        private synchronized void traiterSMP(String trame) {
            if (trame.startsWith("SMP1:")) {        // l'autre me demande de m'authentifier
                smp1EnAttente = trame;
                ecran.afficher("[auth] " + address() + " veut vérifier votre identité : tapez /auth <secret>");
                return;
            }
            if (smp == null) return;                // aucune vérification en cours
            try {
                String reponse = smp.traiterEtape(trame);  // vérifie ce qu'il envoie et prépare la suite
                if (reponse != null) send(reponse);
                if (smp.estTermine()) {  // dernière étape : on connaît le résultat
                    ecran.afficher(smp.estAuthentifie() ? "[auth] Identité vérifiée : " + address()
                                                        : "[auth] ÉCHEC : secrets différents");
                    smp = null;
                }
            } catch (GeneralSecurityException | IllegalStateException e) {  // trame trafiquée ou inattendue
                ecran.afficher("[auth] Échec : " + e.getMessage());
                smp = null;
            }
        }
        
        /** [AJOUT] Échange les clés publiques et démarre le Double Ratchet. */
        private void echangerCles() throws IOException, GeneralSecurityException {
            DiffieHellmanJCA maPaire = new DiffieHellmanJCA();
            out.println(maPaire.getClePubliqueBase64());
            String cleAutre = in.readLine();
            if (cleAutre == null) throw new IOException("connexion coupée");

            this.maPaire = maPaire;     // on les garde pour la commande /auth
            this.cleAutre = cleAutre;
            
            byte[] secret = maPaire.deriverCleAES(
                    DiffieHellmanJCA.clePubliqueDepuisBase64(cleAutre)).getEncoded();

            if (jeSuisAlice) {
                ratchet = DoubleRatchet.initAlice(secret, cleAutre);
                out.println(ratchet.chiffrer(""));  // message vide pour que Bob puisse écrire
                devenirPret();
            } else {
                ratchet = DoubleRatchet.initBob(secret, maPaire);
            }
        }

        /** [AJOUT] Indique qu'on peut écrire. */
        private void devenirPret() {
            pret = true;
            ecran.afficher("[info] Connexion chiffrée avec " + address());
        }

        /** [AJOUT] Déchiffre un message reçu et l'affiche. */
        private void recevoir(String ligne) {
            try {
                String texte = ratchet.dechiffrer(ligne);
                if (!pret) devenirPret();
                //if (!texte.isEmpty()) ecran.afficher(texte);
                if (SMP.estTrameSMP(texte)) traiterSMP(texte);             // trame SMP
                else if (!texte.isEmpty()) ecran.afficher(texte);          // message normal
            } catch (GeneralSecurityException e) {
                ecran.afficher("[alerte] " + e.getMessage());
            }
        }

        String address() {
            return socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
        }

        @Override
        public void run() {
            try {
                echangerCles();   // [AJOUT]
                String line;
                while ((line = in.readLine()) != null) {
                    recevoir(line);   // [MODIF]
                }
            } catch (IOException ignored) {
                // connexion coupée
            } catch (GeneralSecurityException | IllegalArgumentException e) {   // [AJOUT]
                ecran.afficher("[erreur] Échange de clés impossible avec " + address());
            } finally {
                if (peers.contains(this)) {
                    close();
                    ecran.afficher("[info] Pair déconnecté : " + address());
                }
            }
        }

        void close() {
            peers.remove(this);
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    /** Ajoute une connexion et démarre un thread pour lire ses messages. */
    private void addPeer(Socket socket, boolean jeSuisAlice) throws IOException {   // [MODIF]
        Peer p = new Peer(socket, jeSuisAlice);   // [MODIF]
        peers.add(p);
        Thread t = new Thread(p);
        t.setDaemon(true);
        t.start();
        ecran.afficher("[info] Connecté à " + p.address());
    }

    /** Thread serveur : accepte les connexions entrantes. */
    private void startServer() {
        Thread t = new Thread(() -> {
            try (ServerSocket server = new ServerSocket(port)) {
                ecran.afficher("[info] En écoute sur le port " + port);
                while (true) {
                    addPeer(server.accept(), false);   // [MODIF] je joue Bob
                }
            } catch (IOException e) {
                ecran.fermer();
                System.err.println("[erreur] Serveur : " + e.getMessage());
                System.exit(1);
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** Se connecte à un autre pair. */
    private void connect(String host, String peerPort) {   // [BUG]
        try {
            addPeer(new Socket(host, Integer.parseInt(peerPort)), true);   // [MODIF] je joue Alice
        } catch (IOException e) {
            ecran.afficher("[erreur] Impossible de se connecter à " + host + ":" + peerPort
                    + " (" + e.getMessage() + ")");
        } catch (IllegalArgumentException e) {   // [BUG]
            ecran.afficher("[erreur] Port invalide : " + peerPort);
        }
    }

    /** Envoie un message à tous les pairs connectés. */
    private void broadcast(String msg) {
        for (Peer p : peers) {
            p.send(msg);
        }
    }

    /** Boucle principale : lit le clavier et envoie les messages. */
    private void run(String[] initialPeers) throws IOException {
        ecran.ouvrir();
        startServer();

        for (String hp : initialPeers) {
            String[] parts = hp.split(":");
            if (parts.length == 2) {
                connect(parts[0], parts[1]);   // [BUG]
            } else {
                ecran.afficher("[erreur] Format attendu hote:port -> " + hp);
            }
        }

        ecran.afficher("Bienvenue " + pseudo + " ! Commandes : /connect hote port, /peers, /quit");

        // Console.reader() utilise l'encodage du terminal (accents corrects)
        Reader source = System.console() != null
                ? System.console().reader()
                : new InputStreamReader(System.in);
        BufferedReader clavier = new BufferedReader(source);

        String line;
        while ((line = clavier.readLine()) != null) {
            ecran.viderSaisie();
            line = line.trim();
            if (line.isEmpty()) continue;

            if (line.equals("/quit")) {
                break;
            } else if (line.startsWith("/connect")) {
                String[] parts = line.split("\\s+");
                if (parts.length == 3) {
                    connect(parts[1], parts[2]);   // [BUG]
                } else {
                    ecran.afficher("Usage : /connect <hote> <port>");
                }
            } else if (line.startsWith("/auth")) {  // SMP : lance la vérification avec chaque pair connecté
                String motSecret = line.substring(5).trim();
                if (motSecret.isEmpty()) ecran.afficher("Usage : /auth <secret>");
                else for (Peer p : peers) p.authentifier(motSecret);
            } else if (line.equals("/peers")) {
                if (peers.isEmpty()) ecran.afficher("[info] Aucun pair connecté");
                for (Peer p : peers) ecran.afficher(" - " + p.address());
            } else {
                String msg = "[" + pseudo + "] " + line;
                broadcast(msg);
                ecran.afficher(msg);   // on affiche aussi son propre message
            }
        }

        for (Peer p : peers) p.close();
        ecran.fermer();
        System.out.println("Au revoir !");
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.out.println("Usage : java P2PChat <pseudo> <port> [hote:port ...]");
            return;
        }
        String pseudo = args[0];
        int port = Integer.parseInt(args[1]);
        String[] initialPeers = new String[args.length - 2];
        System.arraycopy(args, 2, initialPeers, 0, initialPeers.length);

        new P2PChat(pseudo, port).run(initialPeers);
    }
}
