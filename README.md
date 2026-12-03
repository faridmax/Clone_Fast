# Clone Fast

**Copiez votre ancien téléphone Android sur le nouveau, en un clic.** Contacts, SMS, MMS, photos, vidéos, agenda, journal d'appels et applications passent d'un téléphone à l'autre par le Wi-Fi local, sans câble, sans compte et sans Internet.

### [⬇ Télécharger CloneFast.apk](https://github.com/faridmax/Clone_Fast/releases/latest/download/CloneFast.apk)
Version 1.0 · 1,1 Mo · Android 6 et plus · à installer sur **les deux** téléphones

Page de présentation : https://faridmax.github.io/Clone_Fast/

<p>
<img src="docs/img/01-accueil.png" width="200" alt="Accueil">
<img src="docs/img/04-code.png" width="200" alt="Code de vérification">
<img src="docs/img/05-transfert.png" width="200" alt="Transfert en cours">
<img src="docs/img/06-termine-envoi.png" width="200" alt="Transfert terminé">
</p>

## Utilisation

Les deux téléphones doivent être sur le même Wi-Fi. Sans box, activez le partage de connexion sur l'un et connectez-y l'autre.

1. **Nouveau téléphone** : touchez « Nouveau téléphone », acceptez les autorisations, puis choisissez Clone Fast comme application SMS par défaut le temps du transfert.
2. **Ancien téléphone** : touchez « Ancien téléphone » et accordez les autorisations, dont « Accès à tous les fichiers ». Le nouveau téléphone est trouvé automatiquement.
3. **Sur les deux** : vérifiez que le même code à 6 chiffres s'affiche, puis touchez « Oui, transférer ».
4. **À la fin, sur le nouveau** : touchez « Choisir l'application SMS » pour remettre votre application habituelle, puis « Tout installer » pour vos applications.

Si la connexion est coupée, relancez le transfert : ce qui a déjà été copié n'est ni renvoyé ni dupliqué.

<p>
<img src="docs/img/08-attente.png" width="200" alt="Nouveau téléphone en attente">
<img src="docs/img/02-choix.png" width="200" alt="Choix des données">
<img src="docs/img/10-applications.png" width="200" alt="Application SMS et installation des applications">
</p>

## Ce qui est copié

| Copié | Non copiable (Android le protège) |
|---|---|
| Contacts, avec leur photo | Mots de passe, comptes, réseaux Wi-Fi |
| SMS et MMS, conversations de groupe comprises | Données internes des applications (banque, jeux…) |
| Journal d'appels | Discussions RCS de Google Messages |
| Agenda enregistré sur le téléphone, avec ses rappels | Agendas Google ou Exchange (ils reviennent avec le compte) |
| Photos, vidéos, musique, documents, carte SD | |
| Applications (une confirmation par application) | |

**WhatsApp** : pour les discussions, utilisez son transfert intégré (Paramètres › Discussions › Transférer les discussions).

## Installer l'APK

Ouvrez le fichier téléchargé, autorisez l'installation d'applications inconnues si Android le demande, puis touchez **Installer**. Si l'autorisation SMS reste grisée (« paramètre restreint »), ouvrez Paramètres › Applications › Clone Fast › ⋮ › **Autoriser les paramètres restreints**.

## Sécurité

Les deux téléphones échangent une clé (ECDH P-256, avec engagement préalable de l'émetteur). Le transfert est ensuite chiffré en AES-256-GCM. Rien ne circule avant que le code à 6 chiffres ait été validé des deux côtés. Côté réception, les chemins de fichiers sont vérifiés, et aucun fichier existant n'est jamais écrasé.

## Compiler

JDK 17 et Android SDK 35 sont nécessaires.

```powershell
.\gradlew.bat :app:assembleRelease
```

Sous Windows, si Gradle affiche « Unable to establish loopback connection », définissez d'abord :

```powershell
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=C:\gtmp -Djava.io.tmpdir=C:\gtmp"
```

L'APK publié est signé avec une clé de débogage. Il faut le re-signer avec votre propre clé avant toute diffusion large. Le Play Store exigerait aussi un dossier justificatif pour les autorisations SMS, « tous les fichiers » et la liste des applications.
