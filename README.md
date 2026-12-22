# Flashboard : composer un bloc sur la photo d'un spray wall

L'utilisateur photographie un mur, touche les prises une à une, et l'application trace le contour de chaque prise touchée. Il compose ainsi un bloc comme sur une planche Kilter : départ en vert, prises en bleu, pieds en jaune, fin en rouge.

Ce dépôt contient l'application Android (`android/`) et le banc d'essai Python qui a servi à choisir le segmenteur (`bench/`, `pwall/`).

## L'application Android

Tout tourne sur le téléphone, sans réseau. Le modèle est MobileSAM en ONNX (19 Mo quantifié). À chaque toucher, l'application encode une fenêtre zoomée autour du point (40 % du petit côté de la photo), puis décode le masque à cet endroit. Une fenêtre déjà encodée est réutilisée.

- **Toucher le mur** : ajoute une prise de la couleur choisie.
- **Toucher une prise** : la sélectionne, pour changer sa couleur, essayer un autre contour, la retirer ou la fusionner avec une autre.
- **Retoucher la prise sélectionnée** : cherche une prise posée dessus (une prise vissée sur un macro), sinon désélectionne.
- **Toucher le titre** (ou le bouton Retour) : revient à l'accueil.
- **Bouton ⋮**, en version debug seulement : temps d'encodage et de décodage, choix du modèle, NNAPI.

### Design system

Les jetons sont en tête de `android/app/src/main/java/fr/pwall/Ui.kt` : `Palette` (couleurs et opacités), `Type` (tailles et graisses), `Dim` (mesures, rayons), `Motion` (durées) et `StickerSpec` (autocollants). Une interface neuve les emploie, plutôt que des valeurs écrites sur place. Les icônes sont les Material Symbols Rounded pleines, sauf le chausson d'escalade, propre à Flashboard.

### Construire l'APK

La compilation passe par Docker, sans rien installer sur l'hôte. Les modèles quantifiés, les seuls que le release embarque, sont dans le dépôt : un clone suffit pour construire l'application. Les modèles complets ne servent qu'au panneau de mesures du debug : pour les y ajouter, téléchargez-les (voir « Lancer le banc d'essai ») et copiez-les dans les ressources du debug. Sans les clés de signature (voir plus bas), le release sort non signé.

```sh
mkdir -p android/app/src/debug/assets
cp $(ls models/mobilesam-onnx/onnx/*.onnx | grep -v _quantized) android/app/src/debug/assets/
cd android
docker run --rm -v "$PWD":/w -w /w -e GRADLE_USER_HOME=/w/.gradle-home ghcr.io/cirruslabs/android-sdk:35 ./gradlew assembleRelease assembleDebug testDebugUnitTest -q --no-daemon
```

Deux APK sortent dans `android/app/build/outputs/apk/`. Ce sont deux applications distinctes, qui s'installent côte à côte :

- `release/app-release.apk` : **Flashboard** (`fr.syziel.flashboard`), la version à distribuer.
- `debug/app-debug.apk` : **Flashboard Debug** (`fr.syziel.flashboard.debug`), avec en plus le bouton ⋮ qui ouvre le panneau de mesures.

### Clés de signature

Chaque application a sa clé, dans `android/keystore/` : `flashboard-release.jks` et `flashboard-debug.jks`. Elles ne sont pas dans le dépôt. Android refuse de mettre à jour une application dont la signature change : il faut garder ces fichiers, ou désinstaller l'application avant d'installer un APK signé par une autre clé. Leur mot de passe se lit dans `android/keystore/keystore.properties`, lui aussi hors du dépôt, sur une ligne `password=…`. Sans ces fichiers, le release sort non signé. Pour en créer une (ici celle du debug) :

```sh
keytool -genkeypair -keystore android/keystore/flashboard-debug.jks -storepass "$MDP" -keypass "$MDP" -alias flashboard -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Flashboard Debug"
```

### Le fichier `.fb`

« Partager » propose une image ou un fichier Flashboard. Un `.fb` est un zip de deux entrées (les autres sont ignorées) :

- `photo.jpg` : la photo sans dessin, à la résolution de travail de l'application ;
- `bloc.json` : `{"format": 1, "width": 2048, "height": 1536, "holds": [{"role": "START", "points": [x0, y0, x1, y1, …]}]}`.
- L'application écrit toujours une photo d'au plus 2048 px de côté. À l'ouverture, une photo plus grande (jusqu'à 16 384 px) est réduite à cette taille, et les contours avec elle.

Les rôles sont `START`, `HAND`, `FOOT` et `FINISH` ; les points sont les sommets du contour en pixels de la photo (une décimale), au moins trois par prise. Les clés inconnues sont ignorées ; un `format` plus récent que celui que l'application connaît est refusé avec un message. Les prises rouvertes n'ont plus leurs masques : « Autre contour » n'est pas proposé pour elles.

Le bloc peut aussi porter, tous facultatifs et ignorés par un lecteur plus ancien :

```json
{
  "name": "Banane flambée",
  "grade": {"system": "COLOR", "value": "bleu-3"},
  "rules": ["SIT_START", "NO_MATCH"],
  "note": "Volumes interdits",
  "stickerStyle": 1,
  "stickers": [
    {"kind": "name",  "x": 0.261, "y": 0.067, "scale": 1, "rotation": 0},
    {"kind": "grade", "x": 0.178, "y": 0.170, "scale": 1.2, "rotation": -8},
    {"kind": "rule", "rule": "SIT_START", "x": 0.800, "y": 0.949, "scale": 1, "rotation": 0},
    {"kind": "rule", "rule": "NO_MATCH", "x": 0.787, "y": 0.866, "scale": 1, "rotation": 0, "compact": true},
    {"kind": "note", "x": 0.700, "y": 0.783, "scale": 1, "rotation": 0}
  ]
}
```

- `grade.system` : `COLOR` (Arkose : `jaune`, `vert`, `bleu`, `rouge`, `noir`, `violet`, avec un niveau facultatif de 1 à 5, `"bleu"` ou `"bleu-3"`), `FONT` (`"3"` à `"9A"`, en majuscules ; les minuscules d'un ancien fichier sont acceptées) ou `V` (`"V0"` à `"V17"`).
- `rules` : `FEET_OPEN`, `NO_FOOT`, `NO_MATCH`, `SIT_START`, `LOOP`, `UP_DOWN`, `NO_ARETE`. Pieds libres et `NO_FOOT` s'excluent ; une clé inconnue est ignorée.
- `stickers` : où chaque information est montrée sur la photo (et sur l'image exportée). Une information sans entrée n'est pas affichée ; un autocollant dont l'information manque est ignoré. `kind` : `name`, `grade`, `rule` (avec `rule`) ou `note`, au plus un par information. `x`, `y` : le centre, en fraction de la largeur et de la hauteur de la photo (0 à 1). `scale` : 1 est la taille de référence, où 1 dp d'autocollant vaut `min(largeur, hauteur) / 380` pixels de photo ; bornée de 0,6 à 2,4. `rotation` : en degrés, de −180 à 180. `compact` : la règle est réduite à son icône. Une entrée inconnue ou mal formée est ignorée sans rendre le fichier invalide ; les valeurs hors bornes sont ramenées dedans.
- `stickerStyle` : le style commun à tous les autocollants du bloc, entier. `0` (le défaut, non écrit) : le nom sur le dégradé, les autres sur blanc ; `1` : tous sur blanc, le nom en texte dégradé ; `2` : tous sur encre translucide. Toute autre valeur vaut `0`. Dans l'application, toucher un autocollant passe au style suivant ; un appui long le modifie.

On l'ouvre depuis l'accueil (« Ouvrir un bloc (.fb) ») ou en touchant le fichier dans un gestionnaire de fichiers ou une messagerie. Le fichier est validé sur son contenu, pas sur son nom. Le code est dans `BlocFile.kt`.

## Le banc d'essai : contour d'une prise au toucher

### Résultat du premier banc d'essai

Photo : un mur de 1284 × 1794 px, qui n'est pas distribué avec le dépôt (placez la vôtre dans `data/wall.jpg` pour relancer le banc). Référence : `data/fable_boxes.json`, 435 boîtes approximatives dont 90 ont un contour. Le clic simulé est le centre de la boîte, ou le point le plus intérieur du contour quand il existe. Machine : CPU de bureau à 12 fils, sans GPU.

| Segmenteur | Taille | Préparation par photo | Par clic | Boîtes retrouvées (IoU ≥ 0,5) | Petites | Moyennes | Grosses |
|---|---|---|---|---|---|---|---|
| Classique (croissance de région Lab) | 0 Mo | 0,05 s | 5 ms | 57 % | 85 % | 57 % | 9 % |
| MobileSAM | 45 Mo | 0,27 s | 18 ms | 87 % | 79 % | 91 % | 86 % |
| MobileSAM quantifié | 19 Mo | 0,20 s | 16 ms | 88 % | 78 % | 92 % | 88 % |

Sur un seul fil de CPU, MobileSAM prépare la photo en 0,5 s et répond en 24 ms par clic.

Ces chiffres sous-estiment MobileSAM : à l'œil (`out/mobilesam.png`), plusieurs contours comptés faux sont corrects, et c'est la boîte de référence qui est approximative.

### Lancer le banc d'essai

```sh
python3 -m venv .venv
.venv/bin/pip install numpy opencv-python-headless scikit-image scipy onnxruntime huggingface_hub
.venv/bin/python -c "from huggingface_hub import snapshot_download; snapshot_download('HRusby/mobilesam-onnx', local_dir='models/mobilesam-onnx')"
.venv/bin/python bench/eval_click.py classique --overlay out/classique.png
.venv/bin/python bench/eval_click.py sam --overlay out/mobilesam.png
SAM_SUFFIX=_quantized .venv/bin/python bench/eval_click.py sam
```

### Fichiers

- `pwall/click_segment.py` : segmenteur classique, et `polygon()` qui simplifie un masque en polygone de 8 à 24 points.
- `bench/sam_segment.py` : MobileSAM en ONNX. L'encodeur tourne une fois par photo, le décodeur à chaque clic.
- `bench/eval_click.py` : mesure un segmenteur contre la référence.

### Choix du masque

MobileSAM renvoie trois masques par clic, du plus fin au plus large. Le banc prend le plus fin, sauf si le masque moyen a un score supérieur de plus de 0,06. Dans l'application, le bouton « Autre contour » passe au masque suivant.

### Zoom autour du toucher

Encoder une fenêtre autour du point, au lieu de la photo entière, corrige la plupart des erreurs sur les petites prises. Sur les 435 boîtes de la référence, avec une fenêtre de 512 px : 95 % de boîtes retrouvées (contre 87 % sur la photo entière), dont 98 % des petites.

## Publier par F-Droid

`scripts/fdroid.sh` couvre les deux voies, sans rien installer sur l'hôte :

- `scripts/fdroid.sh depot` construit l'APK release et génère un dépôt F-Droid personnel dans `fdroid-depot/repo` (hors git). Servi en HTTPS, il s'ajoute dans l'application F-Droid par son adresse ; l'APK y est signé par notre clé release. Au premier lancement, donner l'adresse publique : `FDROID_URL=https://…/fdroid/repo`. `fdroid-depot/` contient la clé qui signe l'index du dépôt : à sauvegarder.
- `scripts/fdroid.sh publier` envoie ce dossier sur un serveur web par rsync (`FDROID_CIBLE=moi@serveur:/chemin/fdroid/repo/`).
- `scripts/fdroid.sh recette <url du dépôt git public>` écrit dans `dist/` la recette à proposer au dépôt officiel, par une demande de fusion sur [fdroiddata](https://gitlab.com/fdroid/fdroiddata). Le dépôt officiel recompile l'application depuis les sources et la signe avec sa propre clé ; la version à publier doit porter un tag `v<version>`.

Les textes et l'icône de la fiche sont dans `fastlane/metadata/android/`.

## Licence

Flashboard est distribué sous licence Apache 2.0 : voir `LICENSE`. L'origine et la licence des modèles et des bibliothèques embarqués sont dans `NOTICE`.
