# Installer Clone Fast malgré le blocage Play Protect

## Le message « Appli bloquée pour protéger votre appareil »

Sur beaucoup de téléphones, l'installation de Clone Fast depuis le téléphone lui-même (navigateur, WhatsApp, gestionnaire de fichiers) se termine par ce message de **Google Play Protect** :

> Appli bloquée pour protéger votre appareil. Cette appli peut demander l'accès à des données sensibles.

Ce n'est pas un défaut de l'application. Google bloque d'office les applications installées hors du Play Store qui demandent l'accès aux **SMS**, car ce sont ces autorisations que les fausses applications utilisent pour voler les codes bancaires reçus par SMS. Clone Fast en a besoin pour copier vos SMS sur le nouveau téléphone, d'où le blocage. Le contenu de l'application n'y change rien, et le message ne propose aucun bouton pour passer outre.

Une installation faite **depuis un ordinateur, par câble USB** (outil ADB de Google), n'est pas concernée par ce blocage. C'est ce que fait le script de ce dossier.

## Installation par câble (recommandée)

Il vous faut un PC Windows, un câble USB et Internet pour le premier lancement.

### 1. Activer le débogage USB sur le téléphone

1. **Paramètres › À propos du téléphone** : touchez 7 fois **Numéro de build** (chez Xiaomi : « Version MIUI » ou « Version de HyperOS »). Le message « Vous êtes développeur » s'affiche.
2. **Paramètres › Système › Options pour les développeurs** : activez **Débogage USB**. Chez Xiaomi, activez aussi **Installer via USB**.
3. Branchez le téléphone au PC. Quand le téléphone demande « Autoriser le débogage USB ? », touchez **Autoriser**.

### 2. Lancer le script

Décompressez `Installer-Clone-Fast.zip`, puis double-cliquez sur **Installer-Clone-Fast.bat**. Le script :

- télécharge l'outil ADB officiel de Google s'il n'est pas installé, après vous l'avoir demandé ;
- utilise le fichier `CloneFast.apk` du dossier, ou télécharge la dernière version depuis GitHub ;
- vous laisse choisir le téléphone si plusieurs sont branchés (`T` pour tous) ;
- installe Clone Fast en accordant d'avance les autorisations nécessaires (contacts, SMS, appels, agenda, accès aux fichiers), puis l'ouvre.

Faites-le pour **les deux téléphones**, l'ancien et le nouveau. Ensuite, débranchez le câble : le transfert se fait par le Wi-Fi.

Une fois le transfert terminé, pensez à désactiver le débogage USB.

### Options pour les utilisateurs avancés

Dans PowerShell, depuis ce dossier :

```powershell
.\Installer-Clone-Fast.ps1 -Serial ABC123          # un téléphone précis (numéro donné par « adb devices »)
.\Installer-Clone-Fast.ps1 -Apk C:\CloneFast.apk   # un APK déjà téléchargé ailleurs
.\Installer-Clone-Fast.ps1 -SansAutorisations      # laisser l'application demander les autorisations elle-même
```

## En cas de problème

| Message | Que faire |
|---|---|
| « Aucun téléphone prêt » | Vérifiez le débogage USB et le câble (certains câbles ne font que charger). Essayez un autre port USB. |
| « Autoriser le débogage USB ? » n'apparaît pas | Débranchez et rebranchez le câble, ou choisissez le mode USB « Transfert de fichiers ». |
| `INSTALL_FAILED_USER_RESTRICTED` (Xiaomi) | Activez **Installer via USB** dans les Options pour les développeurs, puis relancez. |
| « Une autre version de Clone Fast est déjà installée » | Répondez O : l'ancienne version est désinstallée, puis la nouvelle est installée. |
| Windows bloque le script | Clic droit sur le fichier .zip › Propriétés › cochez **Débloquer**, puis décompressez à nouveau. |

## Autres solutions, sans ordinateur

- **Désactiver temporairement Play Protect** : Play Store › photo de profil › Play Protect › ⚙ › désactivez **Analyser les applis avec Play Protect**, installez Clone Fast, puis **réactivez-le aussitôt**. C'est une protection utile : ne la laissez pas désactivée.
- **Paramètre restreint** : si Android accepte l'installation mais que l'autorisation SMS reste grisée, ouvrez Paramètres › Applications › Clone Fast › ⋮ › **Autoriser les paramètres restreints**.
