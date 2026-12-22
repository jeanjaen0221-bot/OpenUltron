# Version Android de distribution

Les fonctions contacts, notifications, microphone et écoute en arrière-plan restent inchangées.
Le blocage Play Protect doit être traité via les canaux officiels et non en désactivant la protection.

## Signature propre et durable

Créer une clé de signature dédiée à OpenUltron et conserver une sauvegarde privée. Exemple local :
```sh
keytool -genkeypair -v -keystore ultron-release.jks -keyalg RSA -keysize 3072 -validity 10000 -alias ultron-release -storetype JKS
```
Ne jamais publier le fichier ni les mots de passe dans le dépôt. Dans Settings > Secrets and variables > Actions, créer :
- ULTRON_KEYSTORE_B64 : fichier de clé encodé en base64
- ULTRON_SIGNING_STORE_PASSWORD
- ULTRON_SIGNING_KEY_ALIAS
- ULTRON_SIGNING_KEY_PASSWORD

Lancer manuellement le workflow **Android Release (signed)**. Il vérifie la signature de l'APK et produit un APK, un AAB et leurs SHA-256. Un compte Google Play Console permet la distribution de test officielle et la gestion du certificat. Ne pas modifier l'identifiant de package pour contourner un contrôle.

Si Play Protect refuse encore l'installation, utiliser le recours officiel Google. La signature release seule ne garantit pas l'acceptation. Le client et les autorisations sont destinés à un usage personnel transparent, avec consentement de l'utilisateur.
