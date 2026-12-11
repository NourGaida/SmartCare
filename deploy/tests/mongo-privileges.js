// Proves what one JVM's MongoDB account may and may not do (TASK 03, decisions D5 and D6).
// Run by deploy/tests/mongo-privileges.sh inside the MongoDB container, once per account:
//   SMARTCARE_ACCOUNT=api|iam, password from MONGO_API_PASSWORD / MONGO_IAM_PASSWORD.
// Prints one MONGO-PRIVILEGE line per check and exits 1 if any check fails.
const crypto = require('crypto');
const account = process.env.SMARTCARE_ACCOUNT;
if (account !== 'api' && account !== 'iam') throw new Error('SMARTCARE_ACCOUNT must be api or iam');
const user = 'smartcare-' + account;
const sc = db.getSiblingDB('smartcare');
sc.auth(user, process.env[account === 'api' ? 'MONGO_API_PASSWORD' : 'MONGO_IAM_PASSWORD']);

const UNAUTHORIZED = 13;
let failures = 0;

function check(name, expectAllowed, operation) {
  let outcome;
  try {
    const result = operation();
    if (result && result.ok === 0) {
      outcome = result.code === UNAUTHORIZED ? 'denied' : 'error ' + (result.codeName || result.code);
    } else {
      outcome = 'allowed';
    }
  } catch (e) {
    outcome = e.code === UNAUTHORIZED ? 'denied' : 'error ' + (e.codeName || e.message);
  }
  const want = expectAllowed ? 'allowed' : 'denied';
  const ok = outcome === want;
  if (!ok) failures++;
  print(['MONGO-PRIVILEGE', user, name, 'expected ' + want, 'got ' + outcome, ok ? 'pass' : 'FAIL'].join(' | '));
}

function auditEvent() {
  return {
    _id: crypto.randomUUID(),
    at: new Date(),
    requestId: crypto.randomBytes(16).toString('hex'),
    service: account,
    actor: { userId: null, role: null },
    client: 'ci',
    action: 'privilege.check',
    target: { type: 'ci', id: null, patientId: null },
    outcome: 'allowed',
    status: NumberInt(200)
  };
}

// audit_events: insert only, for both accounts (D6).
check('audit_events insert', true, () => sc.audit_events.insertOne(auditEvent()));
check('audit_events find', false, () => sc.audit_events.findOne());
check('audit_events update', false, () => sc.audit_events.updateOne({}, { $set: { status: NumberInt(500) } }));
check('audit_events delete', false, () => sc.audit_events.deleteOne({}));
check('audit_events drop', false, () => sc.runCommand({ drop: 'audit_events' }));
check('audit_events createIndex', false, () => sc.audit_events.createIndex({ client: 1 }, { name: 'privilege_probe' }));
check('audit_events dropIndex', false, () => sc.runCommand({ dropIndexes: 'audit_events', index: 'ix_audit_at' }));
check('audit_events collMod', false, () => sc.runCommand({ collMod: 'audit_events', validator: {} }));

// user_directory: the API reads it; neither JVM's account can see more of users through it (D5).
check('user_directory find', true, () => sc.user_directory.findOne());
const row = sc.user_directory.findOne();
if (row !== null) {
  const keys = Object.keys(row).sort().join(',');
  const okKeys = keys === 'active,displayName,role,userId';
  if (!okKeys) failures++;
  print(['MONGO-PRIVILEGE', user, 'user_directory fields', 'expected active,displayName,role,userId', 'got ' + keys, okKeys ? 'pass' : 'FAIL'].join(' | '));
}
check('dropDatabase', false, () => sc.runCommand({ dropDatabase: 1 }));
check('createUser', false, () => sc.runCommand({ createUser: 'privilege-probe', pwd: 'privilege-probe-pw', roles: [] }));

const iamOnly = ['users', 'sessions', 'login_attempts'];
const apiOnly = ['measurements', 'devices', 'device_ownership', 'assignments', 'ml_predictions', 'alerts', 'simulation_runs', 'push_subscriptions'];
const mine = account === 'api' ? apiOnly : iamOnly;
const theirs = account === 'api' ? iamOnly : apiOnly;
for (const name of mine) {
  check(name + ' find (own)', true, () => sc.getCollection(name).findOne());
}
for (const name of theirs) {
  check(name + ' find (other JVM)', false, () => sc.getCollection(name).findOne());
  check(name + ' insert (other JVM)', false, () => sc.getCollection(name).insertOne({ privilegeProbe: true }));
}
if (account === 'api') {
  check('user_directory collMod', false, () => sc.runCommand({ collMod: 'user_directory', viewOn: 'users', pipeline: [] }));
  check('user_directory insert', false, () => sc.user_directory.insertOne({ userId: 'probe' }));
}

print('MONGO-PRIVILEGE-SUMMARY | ' + user + ' | failures=' + failures);
if (failures > 0) quit(1);
