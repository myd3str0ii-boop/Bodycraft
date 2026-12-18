# TACZ Body Feel 0.1 (prototype)

Forge 1.20.1 + TACZ 1.2.0 hotfix. En multijoueur, à installer aussi sur le serveur (suppression de la dispersion).

## Compiler sur GitHub
1. Créez un dépôt et envoyez-y tout le contenu de ce dossier, `.github` compris.
2. Onglet Actions, « Compiler le mod » (se lance à chaque envoi).
3. Une fois terminé, téléchargez l'artefact `tacz-bodyfeel` et décompressez-le.
4. Mettez le jar dans `mods`, à côté de TACZ.

## Lampe d'arme
Touche **N** (modifiable dans Contrôles). Il faut un accessoire laser sur l'arme (réglable).
Deux rendus, choisis dans la section `flashlight` de la config (`mode`) :
- **AUTO** (défaut) : éclairage par pixel sans shaderpack ; bascule seule sur VOXEL dès qu'un shaderpack (Oculus/Iris) est actif.
- **VOXEL** : compatible shaders. Le shader lance, pour chaque pixel, un rayon dans les blocs réels du monde (copie de la grille 48x48x48 autour du joueur) : surface et normale exactes, cône, ombres portées exactes et faisceau borné à la surface touchée. Rien n'est lu de la profondeur ni des tampons du shaderpack, et le dessin a lieu après sa chaîne de rendu. Portée utile : 22 blocs. Seuls les blocs pleins sont pris en compte (dalles, plantes, entités ne projettent pas d'ombre).
- **PIXEL** : toujours par profondeur (invisible sous shaderpack).
Réglages : `range`, `innerAngle`, `outerAngle`, `intensity`, `beamVisibility`, `beamSteps`, `shadows`, `dust`, `spotStrength`.

## Régler
`config/tacz_bodyfeel-v2-client.toml` : zone de visée libre, inertie, mouvement de caméra, coup de tir.

## À tester en premier
- Tirez sur un mur, arme décentrée : les impacts suivent-ils le canon ?
- Visée à la lunette : le réticule reste-t-il aligné ?
- Avec et sans shaders (Oculus).

## Limites connues
- Casser ou utiliser un bloc suit le canon, pas le centre de l'écran.
- Le hitmarker est masqué avec le viseur.
- Pas de distorsion grand-angle, ni de nouvelles animations de mains ou de rechargement.
