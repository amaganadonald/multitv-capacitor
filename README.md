# MultiVideo TV

Application Capacitor pour **Google TV / Android TV** : un navigateur privé à plusieurs encarts, avec
incrustation vidéo. Elle ne s'installe pas sur VIDAA.

1. **Page admin** : choisissez le nombre d'encarts (1 à 6) et la disposition, puis Démarrer.
2. Chaque encart s'ouvre sur **Google** : cherchez, cliquez sur un lien, la page s'affiche avec sa vidéo.
3. **Agrandir** met l'encart en plein écran. **Incrustation** (allumé quand la page contient une vidéo) sort
   la vidéo de la page : elle flotte au-dessus de tout et l'encart revient à la page précédente.

Navigation privée : cookies, cache et historique sont effacés à la fermeture ou depuis la page admin.
Seuls le nombre d'encarts et la disposition sont conservés. L'adresse IP reste visible des sites.

Sécurité : une adresse `http://` est d'abord essayée en `https://`, puis bloquée si le site ne le permet pas
(réglage sur la page admin). Les certificats invalides et les sites signalés par Google Safe Browsing sont
toujours bloqués. Aucun blocage n'est sûr à 100 %.

## Obtenir l'APK

**Sans rien installer (GitHub)**
1. Créez un dépôt sur GitHub et envoyez-y tout le contenu de ce dossier, y compris le dossier caché `.github`.
2. Onglet **Actions** > « Compiler l'APK » > attendez la fin.
3. Téléchargez **MultiVideo-TV** en bas de la page : l'archive contient `app-debug.apk`.

**Sur votre ordinateur** (Node 22+, Android Studio avec le SDK 36, Java 21)

    npm install
    npx cap sync android
    npx cap open android      # puis Build > Build APK(s)

## Installer sur la Google TV

1. Paramètres > Système > À propos > cliquez 7 fois sur « Build ».
2. Copiez l'APK sur l'appareil (application « Send files to TV » ou « Downloader », ou `adb install app-debug.apk`).
3. Ouvrez l'APK et autorisez l'installation depuis cette source.

## Télécommande

| Touche | Dans une page (pointeur) | Choix d'un encart |
|---|---|---|
| Flèches | bouger le pointeur, défiler en haut ou en bas | choisir un encart ou une incrustation |
| OK | cliquer | menu : naviguer, incrustation, agrandir, déplacer, taille, son... |
| OK long | menu | |
| Lecture/Pause | pause de la vidéo | pause de la vidéo |
| Retour | page précédente, puis choix d'un encart | page admin (puis deux fois pour quitter) |

La souris fonctionne aussi (émulateur, télécommande à pointeur).

**Depuis le téléphone** : ouvrez l'adresse affichée sur la page admin, saisissez une recherche ou un lien, et le code.

## Fichiers

- `www/app.js` : interface, page admin, télécommande, dispositions (`layoutsFor`)
- `www/detach.js` : repère la vidéo dans la page et l'isole
- `www/preview.js` : aperçu sur ordinateur (`npx serve www`)
- `android/.../TilesPlugin.java` : fenêtres natives, navigation privée, pointeur, son
- `android/.../PhoneServer.java` : page d'envoi depuis le téléphone
