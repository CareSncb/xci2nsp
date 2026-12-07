# XCI → NSP (Android)

Convertit tes propres dumps Switch XCI en NSP, directement sur Android (AYN Odin 3, etc.).
Aucune clé incluse : importe le `prod.keys` de ta console (Lockpick_RCM).

## Compiler l'APK
1. Pousse ce dossier dans un dépôt GitHub.
2. Onglet **Actions** → workflow **Build APK** → télécharge l'artefact `xci2nsp-apk`.

Ou dans Android Studio : *Open* → ce dossier → *Build > Build APK(s)*.

## Utilisation
1. **Choisir prod.keys** (mémorisé ensuite).
2. **Choisir le XCI**.
3. **Convertir** → choisis où enregistrer le `.nsp`.

Ce que fait l'appli : extraction de la partition `secure` du XCI, ré-emballage en PFS0 (NSP),
et passage du type de distribution des NCA de *gamecard* à *download* (comme 4NXCI/SAK).
L'installation sur Switch nécessite des sigpatches (en-têtes NCA modifiés).
