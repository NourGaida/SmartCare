// One least-privilege MongoDB account per WildFly JVM (TASK 03, ADR-0017), plus the objects
// that belong to the deployment rather than to an application account:
//   - roles smartcareIam and smartcareApi, users smartcare-iam and smartcare-api
//     (deploy/mongo/smartcare-roles.json);
//   - audit_events with its validator and indexes: both accounts may only insert into it
//     (deploy/mongo/audit-events.json);
//   - the user_directory view, the only part of users the API may read
//     (deploy/mongo/user-directory.json).
// The Java code reads the same JSON files (core: MongoDefinitions), so they cannot drift apart.
//
// Idempotent: creates what is missing and brings the rest up to date. It never drops a
// collection, removes a document or touches smartcare-app.
//
// Runs (1) once, from /docker-entrypoint-initdb.d, when the volume is initialised (the image
// runs it as root); (2) on an existing server through deploy/scripts/mongo-accounts.sh, which
// sets SMARTCARE_MONGO_AUTH=1: the script then authenticates with the root account from the
// MongoDB container's own environment. Passwords come from MONGO_API_PASSWORD and
// MONGO_IAM_PASSWORD and are never printed.
const fs = require('fs');
const dir = process.env.SMARTCARE_MONGO_DEFS || '/docker-entrypoint-initdb.d';
const load = (name) => JSON.parse(fs.readFileSync(dir + '/' + name, 'utf8'));

// The one-JVM stack (deploy/rollback) mounts the same folder but passes neither password: it
// uses smartcare-app only, so there is nothing to do. The two-JVM Compose file requires both.
if (!process.env.MONGO_API_PASSWORD && !process.env.MONGO_IAM_PASSWORD && process.env.SMARTCARE_MONGO_AUTH !== '1') {
  print('MONGO_API_PASSWORD and MONGO_IAM_PASSWORD are not set (one-JVM stack): per-JVM accounts not created.');
  quit(0);
}

if (process.env.SMARTCARE_MONGO_AUTH === '1') {
  const ok = db.getSiblingDB('admin').auth(process.env.MONGO_INITDB_ROOT_USERNAME, process.env.MONGO_INITDB_ROOT_PASSWORD);
  if (!ok || ok.ok !== 1) {
    throw new Error('authentication with the MongoDB root account failed');
  }
}

const definitions = load('smartcare-roles.json');
const audit = load('audit-events.json');
const directory = load('user-directory.json');
const target = db.getSiblingDB(definitions.database);
const NAMESPACE_EXISTS = 48;

// --- roles ---------------------------------------------------------------------------------
for (const role of definitions.roles) {
  const privileges = role.privileges.map((p) => ({
    resource: { db: definitions.database, collection: p.collection },
    actions: p.actions
  }));
  if (target.getRole(role.role) === null) {
    target.createRole({ role: role.role, privileges: privileges, roles: [] });
    print('created role ' + role.role);
  } else {
    target.updateRole(role.role, { privileges: privileges, roles: [] });
    print('updated role ' + role.role);
  }
}

// --- accounts --------------------------------------------------------------------------------
for (const user of definitions.users) {
  const password = process.env[user.passwordEnv];
  if (!password || password.length < 16 || !/^[A-Za-z0-9]+$/.test(password)) {
    throw new Error(user.passwordEnv + ' must be set: 16+ letters or digits (it is used in a connection URI)');
  }
  const roles = [{ role: user.role, db: definitions.database }];
  if (target.getUser(user.user) === null) {
    target.createUser({ user: user.user, pwd: password, roles: roles });
    print('created user ' + user.user);
  } else {
    target.updateUser(user.user, { pwd: password, roles: roles });
    print('updated user ' + user.user);
  }
}

// --- audit_events: created by the deployment, insert-only for both JVMs ----------------------
const validation = {
  validator: audit.validator,
  validationLevel: audit.validationLevel,
  validationAction: audit.validationAction
};
try {
  target.createCollection(audit.collection, validation);
  print('created ' + audit.collection);
} catch (e) {
  if (e.code !== NAMESPACE_EXISTS) throw e;
  target.runCommand(Object.assign({ collMod: audit.collection }, validation));
  print('updated the validator of ' + audit.collection);
}
for (const index of audit.indexes) {
  target.getCollection(audit.collection).createIndex(index.key, { name: index.name });
}

// --- user_directory: the API's only view of users ----------------------------------------------
try {
  target.createView(directory.view, directory.viewOn, directory.pipeline);
  print('created view ' + directory.view);
} catch (e) {
  if (e.code !== NAMESPACE_EXISTS) throw e;
  target.runCommand({ collMod: directory.view, viewOn: directory.viewOn, pipeline: directory.pipeline });
  print('updated view ' + directory.view);
}
