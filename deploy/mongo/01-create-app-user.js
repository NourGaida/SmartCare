// Runs once, when the MongoDB volume is initialised. Creates smartcare-app, the account the
// one-JVM stack uses (readWrite on the smartcare database only). The two-JVM stack uses one
// account per JVM instead (02-smartcare-accounts.js, ADR-0017); smartcare-app is created only
// when MONGO_APP_PASSWORD is set, so a two-JVM server can still be rolled back to one JVM.
// Removing it is the tracked "finalise" step (deploy/README.md).
const appPassword = process.env.MONGO_APP_PASSWORD;
if (!appPassword) {
  print('MONGO_APP_PASSWORD is not set: smartcare-app (one-JVM stack) is not created.');
} else {
  if (appPassword.length < 16) {
    throw new Error('MONGO_APP_PASSWORD must have 16+ characters');
  }
  db.getSiblingDB('smartcare').createUser({
    user: 'smartcare-app',
    pwd: appPassword,
    roles: [{ role: 'readWrite', db: 'smartcare' }]
  });
}
