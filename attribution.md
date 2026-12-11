# 📜 Déclaration d'Attribution et d'Intégrité Académique

### Module : Cloud of Things (COT) · Année 2026/2027 · SUP'COM

L'équipe n'a pas conservé tous les prompts historiques ni les identifiants exacts des modèles utilisés.

Ce document est un livrable obligatoire, mis à jour à chaque sprint. Il présente l'origine du code, les outils d'assistance utilisés et les contributions de l'équipe.

## Récupération et corrections du 11 décembre 2026

Nour Gaïda a autorisé l'utilisation d'OpenAI Codex pour récupérer et transposer
les commits locaux du 7 décembre, résoudre les conflits avec `main`, corriger la
persistance des prédictions, le renouvellement TLS et la procédure de livraison,
exécuter les tests et rédiger les preuves. Les 18 commits d'origine conservent
leur auteur et leur date. Les ajouts du 11 décembre résultent de cette séance
assistée et sont identifiés dans les commits et le rapport de validation.
L'approbation par l'équipe et l'enseignant reste à documenter.

Les travaux initiaux de novembre, la récupération du 7 décembre et la référence
Git imbriquée du 8 décembre sont distingués dans le
[rapport individuel](docs/contributions/NOUR_GAIDA_SMARTCARE.md). Les
déclarations d'utilisation des outils des phases précédentes restent dans
l'historique du projet.

---

## 👥 1. Identification de l'Équipe

- **Projet :** SmartCare (IoT-Based Patient Monitoring & Early Warning System)
- **Dépôt :** https://github.com/NourGaida/SmartCare
- **Équipe :** 9
- **Membres :**
  - Nour Gaïda
  - Hadil Karous
  - Nour Shili

---

## 🧠 2. Usage des Assistants de Génération (IA)

- [ ] **Option A :** Aucun outil de génération de code par IA.
- [ ] **Option B :** Utilisation modérée (débogage, fonctions isolées, documentation).
- [x] **Option C :** Utilisation intensive (génération de modules, scripts, structures et assistance à l'implémentation).

### Usages confirmés pour cette session

Task 07B backend (2026-12-07): Codex implemented the API-WAR push package, integration,
tests and documentation from the [saved request](docs/prompts/2026-12-07-web-push-backend.md).
The [evidence](docs/evidence/2026-12-web-push-backend/README.md) distinguishes local passing
checks from CI-only database/runtime checks. Human review remains pending. RFC test vectors
come from the cited standards; no production credentials or team contact were invented.

Task 07B delivery investigation (2026-12-07): Codex inspected safe alert/subscription
metadata and protected counters using a user-approved temporary demo ADMIN account,
then disabled that account. One controlled fresh alert reached the provider's 201 success
path; real notification display remains UNVERIFIED. [Request](docs/prompts/2026-12-07-web-push-delivery-trace.md),
[evidence](docs/evidence/2026-12-07-web-push/delivery-investigation.md). No sender code changed.

Task 07B notification controls (2026-12-07): Codex diagnosed the shared labels/error states,
added explicit enable/unblock/retry controls and regression tests from the
[notification-control request](docs/prompts/2026-12-07-web-push-notification-controls.md).
[Evidence](docs/evidence/2026-12-07-web-push/notification-controls.md) records the reproduced
UI defects, 33/138 local passing tests and unchanged demo configuration. Actual Edge-profile
permission and real notification delivery remain UNVERIFIED; team review remains pending.

Task 07B completion (2026-12-07): Codex added owner-only OpenSSL key tooling, isolated CI
HTTPS smoke fixtures, configuration and deployment/user documentation from the
[completion request](docs/prompts/2026-12-07-web-push-completion.md).
[Completion evidence](docs/evidence/2026-12-07-web-push/README.md) distinguishes local tests
from unrun hosted/full-stack and physical-device checks. Team review remains pending;
Web Push is UNVERIFIED and production operations remain with the deployment owner.

Task 07B frontend follow-up (2026-12-07): Codex implemented shared push controls, API-helper
integration, worker notification/click behavior, an assigned-patient staff alerts route and Node
tests from the [frontend request](docs/prompts/2026-12-07-web-push-frontend.md).
[Frontend evidence](docs/evidence/2026-12-web-push-frontend/README.md) separates mocked local
verification from unverified real-browser delivery. Existing backend edits were preserved;
human review remains pending.

| Tâche | Outil / modèle | Prompt ou résumé | Contribution de l’IA | Vérification humaine |
| --- | --- | --- | --- | --- |
| Formulation de la demande documentaire | ChatGPT · version exacte non conservée | À partir du schéma d'architecture fourni par l'équipe, formuler la demande de mise à jour du README et de la déclaration d'attribution. | Aide à la formulation de la demande de cette session, déclarée par l'équipe. | à confirmer par l’équipe |
| Mise à jour de la documentation | Codex · version exacte non conservée | **résumé du prompt de cette session**. Confronter l'architecture cible aux sources du dépôt, mettre à jour le README et ses deux schémas Mermaid, compléter l'attribution à partir des traces disponibles et vérifier le résultat. | Mise à jour de [README.md](README.md) et de `attribution.md`. Consultation des sources, de l'historique accessible et des workflows de `main`. Relecture du diff, vérification des chemins et liens relatifs, analyse syntaxique des deux diagrammes Mermaid et exécution de `git diff --check`. | à confirmer par l’équipe |

### Usages déclarés en décembre 2026

| Tâche | Outil / modèle | Prompt ou résumé | Contribution de l’IA | Vérification humaine |
| --- | --- | --- | --- | --- |
| Audit du dépôt et rédaction des prompts TASK 00 à TASK 04 | Claude (claude.ai) · Opus 5.5 | **résumé**. Auditer l'état de `main`, des branches et de la CI/CD, puis rédiger les prompts des tâches TASK 00 à TASK 04. | Audit du dépôt et rédaction des prompts de tâches. | à confirmer par l’équipe |
| Exécution de TASK 00 et TASK 01 | Claude Code · Opus 5.5 | [Prompt TASK 00](docs/prompts/2026-12-claude-code-rules.md) · prompt TASK 01 archivé dans `docs/prompts/2026-12-integrate-production-mlops.md` | Ajout de `CLAUDE.md` ; intégration de `feat/production-mlops-integration` dans `main` avec résolution des conflits ; remplacement de l'octet NUL de `AssignmentId.java` ; job CI `python` ; mise à jour du README pour l'architecture à deux WAR ; passage à WildFly 42.0.1.Final. | à confirmer par l’équipe |
| Migration WildFly deux WAR (PR #13 à #16) et branche `feat/production-mlops-integration` | outil IA à préciser par Nour Gaïda et Nour Shili | à préciser | à préciser | à confirmer par l’équipe |

---

## 📚 3. Emprunts, Squelettes de Cours & Plagiat

**Code de départ enseignant / squelette du cours :**

- [ ] Oui
- [x] Non

**Réutilisation d'anciens projets ou de dépôts GitHub externes :**

- [ ] Oui
- [x] Non

**Bibliothèques et outils tiers :**

Jakarta EE 11, WildFly 42, MongoDB, Eclipse Paho MQTT, Mosquitto, Node-RED, Python, NumPy, Pandas, scikit-learn, Joblib, MLflow, Pytest et SQLite. L'expérimentation sur données réelles utilise BIDMC. [Provenance du jeu de données](docs/iot/data-collection.md)

---

## 🛠️ 4. Répartition Réelle de l'Écriture du Code

Le tableau reprend les estimations déjà déclarées dans la version consultable par `git show 9b3f860:attribution.md`. Leur vérification et leur actualisation pour ce sprint sont à confirmer par l’équipe.

| Module / Composant | % Écrit à la main | % Généré par IA | % Emprunté / Réutilisé |
| :--- | ---: | ---: | ---: |
| Passerelle IoT / Node-RED / Edge (`iot/`) | 22 % | 78 % | 0 % |
| Backend / API REST / Middleware (`middleware/`) | 18 % | 82 % | 0 % |
| Sécurité (`middleware/iam/`) | 15 % | 85 % | 0 % |
| Frontend / PWA (`frontends/`) | 8 % | 92 % | 0 % |
| Scripts d'infrastructure / CI (`.github/workflows/`) | 13 % | 87 % | 0 % |
| MLOps (`iot/mlops/`) | 32 % | 68 % | 0 % |

Ces estimations portent sur la provenance du code du projet, hors bibliothèques installées comme dépendances.

---

## 📦 5. Bibliothèques et Dépendances

| Bibliothèque / outil | Version | Licence | Fichier source |
| :--- | :--- | :--- | :--- |
| Jakarta EE API | 11.0.0 | EPL-2.0 ou GPL-2.0 avec exception Classpath | [POM parent](middleware/pom.xml) |
| MongoDB Java Sync Driver | 5.5.1 | Apache-2.0 | [POM parent](middleware/pom.xml) |
| Eclipse Paho MQTT Java | 1.2.5 | EPL-2.0 ou EDL-1.0 | [POM parent](middleware/pom.xml) |
| Eclipse Parsson | 1.1.7 | EPL-2.0 | [POM parent](middleware/pom.xml) |
| JUnit Jupiter | 5.11.4 | EPL-2.0 | [POM parent](middleware/pom.xml) |
| Maven Compiler Plugin | 3.14.1 | Apache-2.0 | [POM parent](middleware/pom.xml) |
| Maven WAR Plugin | 3.4.0 | Apache-2.0 | [POM parent](middleware/pom.xml) |
| Maven Surefire Plugin | 3.5.2 | Apache-2.0 | [POM parent](middleware/pom.xml) |
| Eclipse Paho MQTT Python | 2.1.0 | EPL-2.0 ou EDL-1.0 | [Simulateur](iot/simulator/requirements.txt) |
| scikit-learn | 1.9.1 | BSD-3-Clause | [Tests MLOps](iot/mlops/requirements-test.txt) |
| MLflow | 3.18.0 dans la déclaration antérieure | Apache-2.0 | [Journalisation BIDMC](iot/mlops/src/log_real_mlflow.py) |
| Pandas | 3.1.1 | BSD-3-Clause | [Tests MLOps](iot/mlops/requirements-test.txt) |
| NumPy | 2.5.5 | BSD-3-Clause | [Tests MLOps](iot/mlops/requirements-test.txt) |
| Pytest | 9.2.0 | MIT | [Tests MLOps](iot/mlops/requirements-test.txt) |
| mkcert | 1.4.4 | BSD-3-Clause | [Certificats HTTPS locaux](docs/https-pwa/README.md) |
| Lighthouse CLI | 12.8.2 | Apache-2.0 | [Audit PWA](docs/https-pwa/07-https-verification.md) |
| Docker Compose | v5.1.1 | Apache-2.0 | [Profil HTTPS local](docker/compose.https.yml) |
| DM Sans (variable, latin + latin-ext) | 17 | SIL Open Font License 1.1 | [Police DM Sans](https://fonts.google.com/specimen/DM+Sans) |
| Manrope (variable, latin + latin-ext) | 23 | SIL Open Font License 1.1 | [Police Manrope](https://fonts.google.com/specimen/Manrope) |

Le fichier de dépendances des tests MLOps fixe les versions de l'inférence et des tests Python. La version d'entraînement de MLflow reste à figer. Le frontend utilise HTML, CSS et des modules JavaScript, avec le lanceur de tests intégré à Node.js 22.

---

## 🤖 6. Usages historiques documentés

Les entrées OpenCode reposent sur les prompts archivés. Les entrées ChatGPT reprennent les usages déclarés dans l'historique du fichier (`git show 9b3f860:attribution.md`).

| Tâche | Outil / modèle | Prompt ou résumé | Contribution de l’IA | Vérification humaine |
| --- | --- | --- | --- | --- |
| Intégration MongoDB | OpenCode / Big Pickle | [Prompt archivé](docs/prompts/2026-11-14-close-mongo-pr.md) | Assistance sur la configuration des délais, les tests, la récupération et la CI associée. | à confirmer par l’équipe |
| Restructuration du dépôt | OpenCode / Big Pickle | [Prompt archivé](docs/prompts/2026-11-14-repo-restructure.md) | Assistance à la séparation des frontends, au découpage Maven et à l'adaptation de la CI. | à confirmer par l’équipe |
| Réception MQTT | OpenCode / Big Pickle | [Prompt archivé](docs/prompts/2026-11-14-mqtt-receiver.md) | Assistance sur la réception des mesures validées, la route de santé et les tests d'intégration. | à confirmer par l’équipe |
| HTTPS et PWA | OpenCode / Big Pickle | [Prompt archivé](docs/prompts/00-master-prompt.md) | Assistance sur le proxy nginx, les certificats locaux, les cookies sécurisés et l'installation PWA. | à confirmer par l’équipe |
| Simulateur MQTT | ChatGPT · version exacte non conservée | **prompt reconstitué, formulation approximative**. Concevoir des scénarios reproductibles pour les mesures normales, les pics, les anomalies durables, les pertes, les doublons, les déconnexions et les mesures invalides. | Aide à la conception et à l'amélioration du simulateur MQTT. | à confirmer par l’équipe |
| Détection temporelle | ChatGPT · version exacte non conservée | **prompt reconstitué, formulation approximative**. Définir des règles d'anomalie persistante et les événements MQTT associés, avec gestion des doublons. | Proposition d'architecture pour le détecteur à règles. | à confirmer par l’équipe |
| Jeu de données synthétique | ChatGPT · version exacte non conservée | **prompt reconstitué, formulation approximative**. Réutiliser le simulateur et une horloge virtuelle pour générer des sessions annotées hors broker. | Assistance à la génération de données de test reproductibles. | à confirmer par l’équipe |
| Prétraitement et caractéristiques | ChatGPT · version exacte non conservée | **prompt reconstitué, formulation approximative**. Construire des fenêtres et séparer les sessions d'entraînement, de validation et de test. | Assistance à l'extraction de caractéristiques statistiques et à la séparation par session. | à confirmer par l’équipe |
| Isolation Forest et MLflow | ChatGPT · version exacte non conservée | **prompt reconstitué, formulation approximative**. Entraîner Isolation Forest, choisir le seuil sur validation, calculer les métriques et suivre l'expérience avec MLflow. | Assistance à l'entraînement, à l'évaluation, à la sauvegarde et au suivi des expériences. | à confirmer par l’équipe |

---

## ✍️ 7. Engagement sur l'Honneur

En validant ce fichier sur notre dépôt GitHub, nous certifions sur l'honneur que les déclarations ci-dessus sont exactes, sincères et reflètent fidèlement notre processus de développement.

Nous sommes conscients que la falsification de ce document ou la non-maîtrise technique du code déclaré comme écrit par l'équipe lors des soutenances entraînera une pénalité immédiate et sévère sur la note globale.

- [ ] **Lu et approuvé par l'ensemble des membres de l'équipe**

**Date de dernière mise à jour :** 07/12/2026

**Équipe 9 — SmartCare**
