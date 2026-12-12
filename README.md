# Compiler l'APK sans installer Android Studio

Ce dossier est un projet Android complet. GitHub le compile pour toi, sur ses
propres serveurs, et te donne un fichier `.apk` à télécharger.

## Étapes

1. Crée un compte sur **github.com** (gratuit) si tu n'en as pas.
2. Clique sur **New repository**. Donne-lui un nom (ex. `geny-client`), laisse-le
   en **Private** ou **Public**, ne coche aucune case (pas de README), puis
   **Create repository**.
3. Sur la page du dépôt vide, clique sur **uploading an existing file**.
4. Glisse **tout le contenu de ce dossier** (le dossier `app`, le dossier
   `.github`, et les fichiers `build.gradle.kts`, `settings.gradle.kts`,
   `gradle.properties`, `.gitignore`) — pas le dossier `geny-apk` lui-même,
   seulement ce qu'il contient. La plupart des navigateurs (Chrome, Edge)
   acceptent de glisser des dossiers entiers.
5. Clique sur **Commit changes**.
6. Va dans l'onglet **Actions** en haut de la page. Une construction nommée
   « Construire l'APK » démarre toute seule. Attends qu'elle affiche une
   coche verte (quelques minutes).
7. Clique sur cette construction terminée, descends jusqu'à **Artifacts**,
   et télécharge **geny-client-apk** (un .zip).
8. Dézippe-le sur ton téléphone ou ton PC : tu obtiens `app-debug.apk`.
9. Transfère-le sur ton téléphone et installe-le (Android demandera
   d'autoriser l'installation depuis cette source la première fois).

## Si la construction échoue

Clique sur l'étape qui a un X rouge pour voir le message d'erreur, et
envoie-le à Claude. La cause la plus probable est la version exacte de la
bibliothèque WireGuard (`com.wireguard.android:tunnel`) dans
`app/build.gradle.kts` : je n'ai pas pu la vérifier en ligne.

Cet APK est une version "debug" : parfaite pour tester toi-même, mais pas
destinée au Play Store.
