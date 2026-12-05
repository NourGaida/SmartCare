# Backoffice — portail professionnel et administrateur

Le parcours connecté s'ouvre sur http://localhost:8085/smartcare/frontends/backoffice/.
**Assigned patients** affiche les affectations du professionnel. **View details**
ouvre les courbes et les alertes de règle. **Simulation des capteurs** permet de
lancer le simulateur sur les appareils de test affectés. Le compte administrateur
ouvre une session administrative et l'API réserve les dossiers au rôle professionnel
affecté. Voir le [guide du parcours connecté](../../docs/connected-care.md).

Depuis TASK 04, **View details** affiche les mesures des dernières 24 heures par
pages de 60, de la plus récente à la plus ancienne (**Older readings** /
**Newer readings**, avec `nextCursor`). **Export CSV** télécharge les dernières
24 heures ou les 7 derniers jours depuis `GET /patients/{id}/measurements/export`.
**Open rule alerts** liste toutes les alertes non acquittées ou non résolues, quelle
que soit leur date (`status=open`), puis **Alert history** les épisodes clos. Le
compteur « Rule alerts to acknowledge » utilise la même condition. Contrat :
[`docs/api/contract.md`](../../docs/api/contract.md).

Les notes suivantes décrivent l'ancien prototype statique et ses données fictives.

PWA statique pour le suivi des patients et l'administration. Le professionnel
consulte ses patients affectés, les alertes, l'historique et les graphiques ;
l'administrateur gère les comptes, les affectations et les appareils. Aucune
compilation ni installation npm n'est nécessaire.

## Lancer

Depuis la racine du dépôt :

```powershell
py -3 -m http.server 8080 --bind 127.0.0.1
```

Puis ouvrir `http://127.0.0.1:8080/frontends/backoffice/`.

## Comptes de démonstration

| Rôle | Email | Mot de passe public |
| --- | --- | --- |
| Professionnel Dr Morgan Ellis | `professional@smartcare.demo` | `demo-professional` |
| Administrateur Robin Lee | `admin@smartcare.demo` | `demo-admin` |

Les comptes, affectations et appareils sont des données fictives en mémoire. Les
mutations administratives ne modifient pas les comptes publics de connexion. La
connexion n'est pas sécurisée et rien n'est persisté dans le navigateur.

## Contenu

- `index.html`, `styles.css`, `app.mjs`, `views.mjs`, `adapter.mjs` : page, styles,
  session, navigation et rendu.
- `manifest.webmanifest`, `sw.js`, icônes : installation et cache hors ligne.
- `fixtures/administrative.mjs` : registre, comptes et affectations, sans données
  physiologiques.
- `fixtures/clinical.mjs` : séries et épisodes fictifs, chargés après les contrôles
  professionnels.
- `../shared/` : authentification de démo et règles communes.
- `../docs/` : proposition d'API et scénarios de vérification d'accès.

## Tests

Depuis la racine du dépôt :

```powershell
node --test frontends/tests/frontend.test.mjs frontends/tests/access-demo.test.mjs
```

Voir [`../README.md`](../README.md) pour les rôles, les écrans et les états de
démonstration.
