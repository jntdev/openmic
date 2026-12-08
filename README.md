# OpenMic

Petite app Android qui capte le **micro du téléphone** et le renvoie **en direct dans un casque Bluetooth** (ou filaire). Pensée pour un casque à conduction osseuse quand les tympans ne font plus leur travail.

## Fonctions

- Micro intégré du téléphone forcé (jamais celui du casque, pour garder le Bluetooth en qualité « musique »).
- Amplification réglable de 0 à +30 dB, en plus du volume du téléphone (boutons de volume).
- **Mode voix** : coupe les graves, renforce la zone de la parole (2–3 kHz), adoucit les aigus.
- **Réduction du bruit** : filtre matériel du téléphone s'il existe + atténuation logicielle du souffle entre les phrases.
- Limiteur de sécurité : un bruit soudain (porte qui claque) ne dépasse jamais −3 dBFS.
- Continue écran éteint (service au premier plan), arrêt depuis la notification.
- Refuse de démarrer sans casque, et s'arrête tout seul si le casque se déconnecte (pas de larsen dans le haut-parleur).
- Vumètre pour voir que le micro capte bien.

## Compiler

### Android Studio
`File > Open` sur ce dossier, puis ▶ Run avec le téléphone branché (débogage USB activé).

### En ligne de commande
```
./gradlew assembleRelease
# APK : app/build/outputs/apk/release/app-release.apk
```

### GitHub Actions
Pousser ce dossier sur un dépôt GitHub : le workflow `.github/workflows/build.yml` compile l'APK
et le publie dans la release `latest` (téléchargeable depuis le téléphone).

## Signature

La clé de signature `app/openmic.keystore` n'est pas dans le dépôt (il est public).
- En local : poser le fichier dans `app/` (mot de passe `openmic`).
- Sur GitHub : secret `KEYSTORE_B64` = le fichier encodé en base64.

Sans clé, l'APK est signé avec une clé de debug jetable : il faudra alors désinstaller
l'ancienne version avant d'installer la nouvelle.

## Notes

- Le Bluetooth (A2DP) ajoute ~150–250 ms de retard : on entend la voix un peu après le mouvement des lèvres.
- Un casque à conduction osseuse laisse fuir un peu de son : garder le téléphone à distance de la tête
  pour éviter l'effet d'écho / larsen à forte amplification.
- Android 8.0 minimum (API 26).
