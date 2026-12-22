# Ultron Android : assistant hybride

L'APK conserve le HUD, Gemma et la liaison existante au PC. L'écoute permanente est **facultative** : Paramètres → Écoute permanente hors ligne, mot personnalisable, notification avec arrêt. Android 12+ et un service de reconnaissance **sur l'appareil** avec la langue installée sont nécessaires. Aucun démarrage au boot, ni microphone caché. Le service utilise une succession de sessions de reconnaissance Android, pas un modèle acoustique dédié : autonomie et disponibilité varient selon le constructeur. Un mot seul ouvre une fenêtre de 30 secondes ; heure, batterie, volume et pause média sont disponibles écran verrouillé avec voix locale si installée ; les autres demandes attendent que le HUD soit visible. Le service n'exécute pas de commandes sensibles ni d'IA sur écran verrouillé. La parole est suspendue pendant la réponse pour éviter l'écho ; l'interruption se fait via l'orbe.

## Outils locaux

Exemples : « règle le volume à 50 % », « pause la musique », « appelle 047… », « prépare un SMS à 047… », « alarme à 7 h 30 », « ouvre Gmail », « ouvre Contacts », « ouvre mes fichiers », « prépare un rendez-vous », « autorise les notifications », « lis mes notifications ». Appels, SMS, événements et alarmes s'ouvrent dans l'application Android : l'utilisateur valide. La consultation des notifications exige l'autorisation spéciale dans Android et n'envoie pas les résultats à l'historique PC. Le sélecteur système permet de lire au plus 4 000 caractères d'un document texte/JSON choisi sur l'appareil, sans l'envoyer au serveur. Les appels par nom exigent la permission Contacts et un contact exact ayant un seul numéro. Les clés et souvenirs locaux sont chiffrés via Android Keystore lors de la migration réussie.

## Connexions

Sur le PC, ouvrir Data Sources et connecter Google avec le flux OAuth déjà fourni par le projet. Gmail, Calendar et Drive utilisent les identifiants OAuth existants, conservés côté PC ; Gmail conserve l'ancien IMAP/SMTP comme solution de compatibilité lorsque OAuth n'est pas configuré. Le flux d'envoi existant exige une confirmation et ne doit pas être contourné. Le calendrier lit l'agenda principal ; la création existante ouvre un formulaire. Drive recherche les noms de fichiers.

Relier l'Android au PC par Paramètres, scanner le QR du serveur ; utiliser un réseau privé et HTTPS. Le PC doit fonctionner pour utiliser ces outils. Éviter les comptes Google ou les données professionnelles sans consentement approprié.

Pour Home Assistant, définir côté serveur ULTRON_HOME_ASSISTANT_URL (HTTPS) et ULTRON_HOME_ASSISTANT_TOKEN (token privé) ; lecture d'état ; ULTRON_HOME_ASSISTANT_CONTROL=1 active uniquement les commandes marche/arrêt des lumières et interrupteurs avec confirmation. Pour MCP/Albert, configurer ULTRON_VOICE_MCP_SERVERS (chemin JSON ou liste inline au format du chargeur MCP existant) et ULTRON_VOICE_MCP_READ_ONLY (noms exacts, séparés par des virgules). N'autoriser dans READ_ONLY que des outils réellement en lecture seule et des serveurs de confiance. Ajouter ULTRON_VOICE_MCP_WRITE pour autoriser des noms d'outils d'écriture spécifiques avec confirmation indépendante. Aucun compte ni secret n'est préconfiguré dans l'APK. Ne pas placer les tokens dans Git.

## Coûts et réseau

Gemma et outils Android locaux n'utilisent pas d'API IA externe. Les fournisseurs payants explicites requièrent l'option existante et ont un plafond local d'appels/jour (10 par défaut, 0 interdit). Ce n'est pas un budget monétaire et ne couvre pas la facturation des fournisseurs dits gratuits, ni le serveur PC. Configurer les limites de facturation chez ces fournisseurs. Les échanges hors ligne sont mis en file, les entrées sont retirées uniquement après confirmation de la synchronisation, les requêtes ont des délais d'attente. Pas de relance automatique d'une action distante dont l'état est incertain.

## Validation appareil

Tester le français installé hors ligne, démarrer et arrêter le service depuis les paramètres et la notification, verrouiller l'écran, prononcer le mot puis une commande, déverrouiller, vérifier une seule exécution. Tester refus micro/notifications, passage Wi-Fi/4G et coupure serveur. Tester Gmail avec un compte dédié et une adresse de test. L'APK de CI est ARM64 debug ; la compilation ne prouve pas l'autonomie réelle ou le comportement sur tous les téléphones. 
