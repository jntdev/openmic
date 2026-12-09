# OpenMic

Petite app Android qui capte le **micro du téléphone** et le renvoie **en direct dans un casque Bluetooth** (ou filaire). Pensée pour un casque à conduction osseuse quand les tympans ne font plus leur travail.

## Fonctions

- Amplification réglable de 0 à +30 dB, en plus du volume du téléphone (boutons de volume).
- **Égaliseur paramétrique** (écran dédié, courbe de réponse en direct) :
  - passe-haut et passe-bas : fréquence, pente 6 / 12 / 24 / 36 / 48 dB/oct, Q à 12 dB/oct
    (au-delà : Butterworth) ;
  - 5 bandes : cloche, plateau grave, plateau aigu ou coupe-bande, avec fréquence (20 Hz – 20 kHz),
    gain (±18 dB) et Q (0,1 – 16) ;
  - bypass global, saisie des valeurs au clavier (« 2.5k », « -4,5 »…), biquads RBJ en double précision.
- **Deux trajets Bluetooth** :
  - normal (A2DP) : son plein, ~150–250 ms de retard ;
  - **mode appel** (HFP/SCO, 16 kHz) : son type téléphone, souvent moins de retard ; permet aussi
    d'utiliser le **micro du casque**.
- **Réduction du bruit** : filtre matériel du téléphone s'il existe + expandeur 1:2 sous −52 dBFS.
- Limiteur de sécurité à −3 dBFS (attaque instantanée).
- Continue écran éteint (service au premier plan), arrêt depuis la notification.
- Refuse de démarrer sans casque et s'arrête si le casque se déconnecte (pas de larsen).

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

- Le Bluetooth ajoute du retard (A2DP ~150–250 ms ; le mode appel est souvent plus court, selon le casque).
  Aucun réglage d'app ne peut le supprimer : seul un casque qui renvoie son micro dans ses propres
  transducteurs (mode transparence) ou une liaison filaire l'évite.
- Un casque à conduction osseuse laisse fuir un peu de son : garder le téléphone à distance de la tête
  pour éviter l'effet d'écho / larsen à forte amplification.
- Android 8.0 minimum (API 26).
