// Runs once, when the MongoDB volume is initialised. Creates the least-privilege
// account used by both WARs (readWrite on the smartcare database only).
const appPassword = process.env.MONGO_APP_PASSWORD;
if (!appPassword || appPassword.length < 16) {
  throw new Error('MONGO_APP_PASSWORD must be set (16+ characters)');
}
db.getSiblingDB('smartcare').createUser({
  user: 'smartcare-app',
  pwd: appPassword,
  roles: [{ role: 'readWrite', db: 'smartcare' }]
});
