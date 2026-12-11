# SmartCare — Contributions de Nour Gaïda

## Travaux intégrés en novembre 2026

- Le commit `9b12ccf` introduit le simulateur MQTT Python et sa configuration initiale. `98b0b6f`, `a2de4ba` et `7123598` ajoutent le flux Node-RED, son environnement Compose et un correctif de CI du simulateur. Le simulateur a ensuite été enrichi par l'équipe.
- Le commit `387be7c` implémente le détecteur à règles, le suivi des épisodes et les tests de détection et de défaillances MQTT. Le détecteur reste indépendant de l'inférence expérimentale.
- Le commit `dae8d2b` introduit la génération des données simulées, le prétraitement, les caractéristiques, l'entraînement Isolation Forest et l'évaluation. Le [rapport du 16 novembre](../iot/Rapport_Avancement_SmartCare_MLOps_Illustre.pdf) documente ce premier état.
- Le commit `866f462` intègre la préparation des données BIDMC par enregistrement, la fenêtre de caractéristiques, le service FastAPI et le consommateur MQTT. J'ai ouvert et fusionné la PR #10 par `f411c59`. GitHub affiche **12 vérifications réussies**. [PR #10](https://github.com/NourGaida/SmartCare/pull/10) · [Commit](https://github.com/NourGaida/SmartCare/commit/866f462) · [CI](https://github.com/NourGaida/SmartCare/actions/runs/45281762189)
- Le commit `b2d39b4` introduit le premier workflow de déploiement avec sélection du SHA, vérification SSH, sauvegarde du WAR et contrôle de santé. La CI a réussi. Le premier CD a échoué à l'étape de configuration SSH. Ce workflow a ensuite évolué pour gérer les deux WARs. [Commit](https://github.com/NourGaida/SmartCare/commit/b2d39b4) · [CD](https://github.com/NourGaida/SmartCare/actions/runs/45360323634)

J'ai fusionné les PR #13 à #16. Ce rôle s'ajoute aux changements que j'ai écrits directement. Les auteurs des commits de migration et les contributions de Hadil Karous et de Nour Shili sont conservés dans l'historique. Le cahier des charges utilise les codes R1 à R3. Leur correspondance nominative n'était pas documentée dans le cahier disponible.

## Travaux du 7 décembre et récupération du 11 décembre

La branche locale d'origine se termine à `56f3f30be416fca3e439a83f4452092abb379d70`. Elle contient 18 de mes commits au-dessus de `026de74`, un socle hérité de huit commits de Nour Shili. Le 8 décembre, `01330ea` a enregistré un Gitlink vers ce dépôt imbriqué. Le code du dépôt imbriqué n'était pas accessible dans la PR #17. Les objets d'origine, auteurs et dates sont préservés sur `recovery/nour-gaida-mlops-20261207` et dans une archive vérifiée. [PR #17](https://github.com/NourGaida/SmartCare/pull/17) · [Gitlink du 8 décembre](https://github.com/NourGaida/SmartCare/commit/01330ea)

| Commit d'origine | Reprise sur la branche d'intégration | Objet |
|---|---|---|
| `8e2a7d5` | `df89c1a` | État initial et écarts |
| `3787bfc` | `c7defac` | Hook Certbot et restauration |
| `7ae839b` | `e0e54ce` | Données vérifiées et séparation par enregistrement |
| `4592768` | `333eaa8` | Comparaison, suivi et promotion MLflow |
| `6e30b45` | `cdcc52f` | Inférence épinglée et consommateur borné |
| `d55834d` | `b13c4ed` | Rejeu des séquences pour la comparaison |
| `13a85da` | `cc7fd0e` | Réconciliation MongoDB vers MQTT et reprises |
| `3a6817d` | `611fd69` | Historique des prédictions et état du modèle |
| `08105c8` | `6707fe3` | Exclusions de build et scripts Linux |
| `f6a9263` | `babdbf5` | Métriques et supervision privée |
| `d56980e` | `4e3562a` | Horodatage des mesures et prédictions |
| `4529218` | `8d67f7f` | Contrôle du modèle de référence et des alias |
| `e80bd76` | `e75d082` | Mesures HTTP reproductibles |
| `9ed0244` | `a0c1031` | Test de reprise après un échec transitoire |
| `b63c265` | `fdbe790` | CI de reproductibilité et intégration native |
| `c7ae1d6` | `97550e3` | Donnée de test de sécurité synthétique |
| `3792e65` | `6f9e022` | Image Python épinglée |
| `56f3f30` | `f20b328` | Rapport daté, runbook et preuve historique |

## Correctifs et validation du 11 décembre

Les correctifs de cette phase ont été réalisés avec l'assistance de Codex. La reprise conserve les deux WARs et Web Push sur la topologie de `main`. Elle ajoute une session MQTT persistante pour les prédictions, l'acquittement après écriture journalisée, la vérification de la chaîne TLS avant activation, des contrôles de provenance et le retour aux WARs précédents si les vérifications échouent.

Les contrôles locaux ont couvert 210 tests Java, 157 tests Python sous Linux avec les versions épinglées et 147 tests frontend. En environnement WildFly isolé, un épisode à règles a été persisté avec le ML désactivé. Après activation expérimentale, 14 prédictions distinctes ont été lues avec contrôle d'affectation. Un test HTTPS a vérifié l'historique patient et la déconnexion. Une version WAR volontairement invalide a déclenché le retour à la version précédente. Les 15 scénarios exigeant un pilote serveur dédié et les vérifications de capacité et de sauvegarde de l'hôte restent ouverts. [Détail des validations](../release/validation.md)

Les images Python reconstruites sur Debian 13 ont éliminé les deux alertes critiques du socle précédent. Le contrôle d'images reste bloquant avec 47 alertes système de sévérité haute par image Python. CI vérifie les images identifiées lors du test d'intégration avant de pouvoir les publier. [Résultats de sécurité](../release/validation.md#test-results)

Ces résultats décrivent une récupération et une validation postérieures à la phase évaluée. Le contrôle public du 11 décembre a constaté une redirection HTTPS, un certificat de confiance et un endpoint d'ingestion disponible. Le SHA actif, la présence de l'inférence en production et l'environnement utilisé par l'évaluateur n'ont pas été établis.
